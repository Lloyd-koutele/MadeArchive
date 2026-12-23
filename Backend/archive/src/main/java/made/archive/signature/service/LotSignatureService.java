package made.archive.signature.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.service.AuditLogService;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.notification.entite.NotificationType;
import made.archive.signature.dto.SignatureDtos.EchecLot;
import made.archive.signature.dto.SignatureDtos.Lot;
import made.archive.signature.entite.DemandeSignature;
import made.archive.signature.entite.ElementLotSignature;
import made.archive.signature.entite.LotSignature;
import made.archive.signature.entite.StatutDemande;
import made.archive.signature.entite.StatutElement;
import made.archive.signature.repository.DemandeSignatureRepository;
import made.archive.signature.repository.ElementLotSignatureRepository;
import made.archive.signature.repository.LotSignatureRepository;
import made.archive.utilisateur.entite.User;

/**
 * Signature de plusieurs centaines de documents en une confirmation.
 *
 * La file est en base : le responsable peut quitter la page, et un redémarrage la reprend là où elle en était. Un seul fil
 * d'exécution traite les documents l'un après l'autre, chacun séparément : un échec n'arrête pas les suivants, et l'archivage
 * courant garde ses ressources.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LotSignatureService
{
    public static final int TAILLE_MAX = 1000;

    private final LotSignatureRepository lots;
    private final ElementLotSignatureRepository elements;
    private final DemandeSignatureRepository demandes;
    private final DemandeSignatureService demandeService;
    private final SignatureResponsableService signature;
    private final AuditLogService audit;
    private final TransactionTemplate transaction;
    private final EntityManager em;
    private final EntityManagerFactory emf;

    private final ExecutorService fil = Executors.newSingleThreadExecutor(r ->
    {
        Thread t = new Thread(r, "signature-lot");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean demande = new AtomicBoolean();

    /** L'identité du signataire doit avoir été confirmée avant : une seule fois pour tout le lot. */
    public Lot lancer(User signataire, List<UUID> choisies)
    {
        List<UUID> ids = choisies == null ? List.of() : List.copyOf(new LinkedHashSet<>(choisies));
        if (ids.isEmpty())
        {
            throw new BusinessException("Aucun document sélectionné");
        }
        if (ids.size() > TAILLE_MAX)
        {
            throw new BusinessException("Un lot ne peut pas dépasser " + TAILLE_MAX + " documents");
        }
        LotSignature lot = transaction.execute(tx ->
        {
            // Contrôlé avant de commencer : un document qui ne concerne pas ce responsable annule tout le lot.
            List<DemandeSignature> trouvees = demandes.findAllById(ids);
            if (trouvees.size() != ids.size())
            {
                throw new BusinessException("Un des documents sélectionnés n'existe plus : actualisez la liste");
            }
            for (DemandeSignature d : trouvees)
            {
                DemandeSignatureService.exiger(d, StatutDemande.EN_ATTENTE);
                demandeService.exigerSignataire(d, signataire);
                if (!d.getTypeDocument().isSignatureLotAutorise())
                {
                    throw new BusinessException("Les documents de type \"" + d.getTypeDocument().getNom() + "\" se signent un par un");
                }
            }
            LotSignature l = new LotSignature();
            l.setId(UUID.randomUUID());
            l.setSignataire(demandeService.utilisateur(signataire.getId()));
            l.setTotal(ids.size());
            l.setCreeLe(Instant.now());
            lots.saveAndFlush(l);
            List<ElementLotSignature> lignes = new ArrayList<>();
            for (UUID id : ids)
            {
                ElementLotSignature e = new ElementLotSignature();
                e.setLotId(l.getId());
                e.setDemandeId(id);
                e.setStatut(StatutElement.EN_FILE);
                e.setMajLe(Instant.now());
                lignes.add(e);
            }
            elements.saveAll(lignes);
            return l;
        });
        audit.log(signataire, AuditAction.SIGNATURE_LOT_LANCE, AuditCible.UTILISATEUR, signataire.getId().toString(), null,
            "Signature par lot de " + ids.size() + " document(s) lancée par " + signataire.getEmail() + " (lot " + lot.getId() + ")", true);
        reveiller();
        return avancement(lot);
    }

    public Lot lot(UUID id, User utilisateur)
    {
        LotSignature lot = lots.findById(id).orElseThrow(() -> new BusinessException("Lot introuvable"));
        if (!lot.getSignataire().getId().equals(utilisateur.getId()))
        {
            throw new AccessDeniedException("Ce lot appartient à un autre signataire");
        }
        return avancement(lot);
    }

    /** Dernier lot lancé, pour retrouver son avancement en revenant sur la page. */
    public Optional<Lot> dernier(User utilisateur)
    {
        return lots.findFirstBySignataireIdOrderByCreeLeDesc(utilisateur.getId()).map(this::avancement);
    }

    private Lot avancement(LotSignature lot)
    {
        List<ElementLotSignature> lignes = elements.findByLotIdOrderById(lot.getId());
        List<ElementLotSignature> echecs = lignes.stream().filter(e -> e.getStatut() == StatutElement.ECHEC).toList();
        Map<UUID, String> titres = demandes.findAllById(echecs.stream().map(ElementLotSignature::getDemandeId).toList()).stream()
            .collect(Collectors.toMap(DemandeSignature::getId, DemandeSignature::getTitre));
        return new Lot(lot.getId(), lot.getTotal(), lignes.stream().filter(e -> e.getStatut() == StatutElement.SIGNE).count(),
            echecs.size(), lot.getTermineLe() != null, lot.getCreeLe(),
            echecs.stream().map(e -> new EchecLot(e.getDemandeId(), titres.getOrDefault(e.getDemandeId(), ""), e.getErreur())).toList());
    }

    // ── Traitement en tâche de fond ─────────────────────────────────────────────────────────

    /** Après un arrêt brutal, rien n'est en cours : on remet en file ce qui l'était. */
    @EventListener(ApplicationReadyEvent.class)
    public void reprendreApresDemarrage()
    {
        int liberees = libererAvant(Instant.now());
        if (liberees > 0)
        {
            log.info("[Signature] {} signature(s) interrompue(s) par l'arrêt : reprises", liberees);
        }
        reveiller();
    }

    /** Filet de sécurité : une signature réservée depuis trop longtemps (traitement mort) redevient disponible. */
    @Scheduled(fixedDelay = 5, initialDelay = 5, timeUnit = TimeUnit.MINUTES)
    public void surveiller()
    {
        libererAvant(Instant.now().minusSeconds(15 * 60));
        reveiller();
    }

    private int libererAvant(Instant limite)
    {
        return transaction.execute(tx ->
        {
            em.createQuery("UPDATE ElementLotSignature e SET e.statut = :file WHERE e.statut = :cours AND e.majLe < :limite")
                .setParameter("file", StatutElement.EN_FILE).setParameter("cours", StatutElement.EN_COURS)
                .setParameter("limite", limite).executeUpdate();
            return em.createQuery("UPDATE DemandeSignature d SET d.statut = :attente, d.jeton = null, d.enCoursDepuis = null "
                    + "WHERE d.statut = :cours AND d.enCoursDepuis < :limite")
                .setParameter("attente", StatutDemande.EN_ATTENTE).setParameter("cours", StatutDemande.EN_COURS)
                .setParameter("limite", limite).executeUpdate();
        });
    }

    private void reveiller()
    {
        // Un seul passage en attente suffit : il videra toute la file.
        if (demande.compareAndSet(false, true))
        {
            fil.execute(() ->
            {
                demande.set(false);
                try
                {
                    while (!Thread.currentThread().isInterrupted() && traiterSuivant())
                    {
                        // Chaque tour traite un document.
                    }
                }
                catch (RuntimeException e)
                {
                    log.error("[Signature] Traitement des lots interrompu, repris au prochain passage : {}", e.getMessage(), e);
                }
            });
        }
    }

    private boolean traiterSuivant()
    {
        // Même contexte qu'une requête web (session de persistance ouverte) : l'archivage lit des relations à la demande.
        EntityManager session = emf.createEntityManager();
        TransactionSynchronizationManager.bindResource(emf, new EntityManagerHolder(session));
        try
        {
            ElementLotSignature element = transaction.execute(tx -> reserverSuivant());
            if (element == null)
            {
                return false;
            }
            traiter(element);
            return true;
        }
        finally
        {
            TransactionSynchronizationManager.unbindResource(emf);
            session.close();
        }
    }

    private ElementLotSignature reserverSuivant()
    {
        @SuppressWarnings("unchecked")
        List<ElementLotSignature> suivants = em.createNativeQuery(
            "SELECT * FROM lots_signature_elements WHERE statut = 'EN_FILE' ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED",
            ElementLotSignature.class).getResultList();
        if (suivants.isEmpty())
        {
            return null;
        }
        ElementLotSignature e = suivants.get(0);
        e.setStatut(StatutElement.EN_COURS);
        e.setMajLe(Instant.now());
        return e;
    }

    private void traiter(ElementLotSignature element)
    {
        LotSignature lot = lots.findById(element.getLotId()).orElseThrow();
        User signataire = demandeService.utilisateur(lot.getSignataire().getId());
        String erreur = null;
        try
        {
            if (!Boolean.TRUE.equals(signataire.getActif()))
            {
                throw new BusinessException("Le compte du signataire a été désactivé");
            }
            if (!dejaSigneeDansCeLot(element, signataire))
            {
                signature.signer(element.getDemandeId(), signataire, null, true);
            }
        }
        catch (RuntimeException e)
        {
            erreur = e instanceof BusinessException || e instanceof AccessDeniedException ? e.getMessage() : "Erreur technique";
            log.warn("[Signature] Lot {}, demande {} : {}", lot.getId(), element.getDemandeId(), e.getMessage());
        }
        conclure(element.getId(), lot.getId(), erreur);
    }

    /** Arrêt survenu juste après l'archivage : le document est signé, il ne reste qu'à le constater. */
    private boolean dejaSigneeDansCeLot(ElementLotSignature element, User signataire)
    {
        return transaction.execute(tx -> em.createQuery("SELECT COUNT(s) FROM SignatureDocument s, LotSignature l "
                + "WHERE s.demandeId = :demande AND s.signataireId = :signataire AND s.parLot = true "
                + "AND l.id = :lot AND s.signeeLe >= l.creeLe", Long.class)
            .setParameter("demande", element.getDemandeId()).setParameter("signataire", signataire.getId())
            .setParameter("lot", element.getLotId()).getSingleResult()) > 0;
    }

    private void conclure(Long elementId, UUID lotId, String erreur)
    {
        LotSignature termine = transaction.execute(tx ->
        {
            ElementLotSignature e = elements.findById(elementId).orElseThrow();
            e.setStatut(erreur == null ? StatutElement.SIGNE : StatutElement.ECHEC);
            e.setErreur(erreur);
            e.setMajLe(Instant.now());
            elements.saveAndFlush(e);
            boolean reste = elements.findByLotIdOrderById(lotId).stream()
                .anyMatch(x -> x.getStatut() == StatutElement.EN_FILE || x.getStatut() == StatutElement.EN_COURS);
            if (reste)
            {
                return null;
            }
            LotSignature lot = lots.findById(lotId).orElseThrow();
            lot.setTermineLe(Instant.now());
            return lots.save(lot);
        });
        if (termine != null)
        {
            annoncerFin(termine);
        }
    }

    private void annoncerFin(LotSignature lot)
    {
        Lot bilan = avancement(lot);
        demandeService.notifier(List.of(lot.getSignataire()), NotificationType.SIGNATURE_EFFECTUEE,
            "Signature par lot terminée : " + bilan.signes() + " document(s) signé(s) sur " + bilan.total()
                + (bilan.echecs() > 0 ? ", " + bilan.echecs() + " échec(s) à revoir." : "."));

        // Un message par archiviste, pas un par document.
        List<UUID> signees = elements.findByLotIdOrderById(lot.getId()).stream()
            .filter(e -> e.getStatut() == StatutElement.SIGNE).map(ElementLotSignature::getDemandeId).toList();
        transaction.executeWithoutResult(tx -> demandes.findAllById(signees).stream()
            .collect(Collectors.groupingBy(d -> d.getDeposant().getId()))
            .forEach((id, liste) -> demandeService.notifier(List.of(demandeService.utilisateur(id)), NotificationType.SIGNATURE_EFFECTUEE,
                liste.size() + " document(s) que vous avez déposé(s) ont été signés par "
                    + DemandeSignatureService.nomDe(lot.getSignataire()) + ".")));
    }

    @PreDestroy
    void arreter()
    {
        fil.shutdownNow();
    }
}
