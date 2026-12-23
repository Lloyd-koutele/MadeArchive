package made.archive.signature.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.service.AuditLogService;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.document.entite.Document;
import made.archive.document.entite.ModeSignature;
import made.archive.document.entite.TypeAccess;
import made.archive.document.entite.TypeDocument;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.document.service.CircuitSignature;
import made.archive.document.service.DocumentService;
import made.archive.document.service.DocumentUploadeService;
import made.archive.notification.entite.NotificationType;
import made.archive.notification.service.NotificationService;
import made.archive.ocr.service.OcrSessionCache;
import made.archive.ocr.service.OcrSessionCache.OcrSessionData;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.organisation.repository.MembreUORepository;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.signature.dto.SignatureDtos.Compteurs;
import made.archive.signature.dto.SignatureDtos.Demande;
import made.archive.signature.dto.SignatureDtos.Detail;
import made.archive.signature.dto.SignatureDtos.Evenement;
import made.archive.signature.dto.SignatureDtos.PageDemandes;
import made.archive.signature.dto.SignatureDtos.Placement;
import made.archive.signature.entite.DemandeSignature;
import made.archive.signature.entite.EvenementSignature;
import made.archive.signature.entite.GenreEvenement;
import made.archive.signature.entite.StatutDemande;
import made.archive.signature.repository.DemandeSignatureRepository;
import made.archive.signature.repository.EvenementSignatureRepository;
import made.archive.signature.service.PerimetreSignatureService.Perimetre;
import made.archive.signature.service.PerimetreSignatureService.Signataire;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.utilisateur.repository.UserRepository;

/**
 * Vie d'une demande de signature, hors signature elle-même (voir SignatureResponsableService) : dépôt en attente, listes,
 * refus motivé, correction, abandon, reprise par un collègue.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DemandeSignatureService implements CircuitSignature
{
    /** Au-delà, un document obligatoire est « en retard », et un document refusé peut être repris par un collègue. */
    public static final int JOURS_RETARD = 5;

    static final int MOTIF_MIN = 10;
    private static final int MOTIF_MAX = 1000;
    private static final int TAILLE_PAGE_MAX = 200;
    private static final Set<StatutDemande> OUVERTES =
        Set.of(StatutDemande.EN_ATTENTE, StatutDemande.EN_COURS, StatutDemande.A_CORRIGER);

    /** Emplacement proposé quand le type n'en a pas : bas droit de la dernière page. */
    static final Placement PLACEMENT_PAR_DEFAUT = new Placement(0, 0.58, 0.82, 0.34, 0.1);

    public enum Vue { OBLIGATOIRES, FACULTATIVES, MES_DEPOTS, SUPERVISION }

    /** Ce qui est gardé de la saisie jusqu'à l'archivage. */
    record Contenu(FinalizeUploadRequestDto requete, Map<String, String> suggestions) {}

    private final DemandeSignatureRepository demandes;
    private final EvenementSignatureRepository evenements;
    private final PerimetreSignatureService perimetres;
    private final ZoneAttenteService zoneAttente;
    private final SignatureManuscriteService images;
    private final DocumentEncryptionService chiffrement;
    private final DocumentUploadeService archivage;
    private final DocumentService documentService;
    private final DocumentRepository documents;
    private final TypeDocumentRepository types;
    private final UserRepository utilisateurs;
    private final MembreUORepository membres;
    private final UniteOrganisationnelleService unites;
    private final OcrSessionCache sessions;
    private final NotificationService notifications;
    private final AuditLogService audit;
    private final ObjectMapper json;
    private final EntityManager em;
    private final TransactionTemplate transaction;

    // ── Ouverture d'une demande (appelée par l'archivage) ───────────────────────────────────

    @Override
    public UUID deposer(FinalizeUploadRequestDto requete, OcrSessionData session, UUID deposantId)
    {
        String cle = zoneAttente.deposer(session.pdfABytes);
        DemandeSignature creee;
        try
        {
            creee = transaction.execute(tx ->
            {
                User deposant = utilisateur(deposantId);
                DemandeSignature d = nouvelle(true, deposant, unites.getUOActuelleEntite(deposantId),
                    types.findById(session.typeDocumentId).orElseThrow(() -> new BusinessException("Type de document introuvable")));
                remplir(d, requete, session, cle);
                demandes.saveAndFlush(d);
                tracer(d, GenreEvenement.SOUMISSION, deposant, null, d.getPdfaSha256());
                return d;
            });
        }
        catch (RuntimeException e)
        {
            zoneAttente.supprimer(cle);
            throw enClair(e);
        }
        annoncerASigner(creee, "Document \"" + creee.getTitre() + "\" déposé, en attente de signature obligatoire");
        return creee.getId();
    }

    @Override
    public UUID proposer(UUID documentId, UUID deposantId, String texteExtrait)
    {
        return transaction.execute(tx ->
        {
            Document document = documents.findById(documentId).orElseThrow(() -> new BusinessException("Document introuvable"));
            User deposant = utilisateur(deposantId);
            DemandeSignature d = nouvelle(false, deposant, document.getUniteOrganisationnelle(), document.getTypeDocument());
            d.setDocument(document);
            d.setTitre(document.getTitre());
            d.setPrive(document.getAccess() == TypeAccess.PRIVE);
            d.setPdfaSha256(document.getPdfaSha256());
            d.setTexteChiffre(chiffrer(texteExtrait));
            demandes.save(d);
            tracer(d, GenreEvenement.SOUMISSION, deposant, null, d.getPdfaSha256());
            return d.getId();
        });
    }

    private static DemandeSignature nouvelle(boolean obligatoire, User deposant, UniteOrganisationnelle uo, TypeDocument type)
    {
        DemandeSignature d = new DemandeSignature();
        d.setId(UUID.randomUUID());
        d.setObligatoire(obligatoire);
        d.setStatut(StatutDemande.EN_ATTENTE);
        d.setDeposant(deposant);
        d.setUniteOrganisationnelle(uo);
        d.setTypeDocument(type);
        d.setCreeLe(Instant.now());
        d.setSoumiseLe(d.getCreeLe());
        return d;
    }

    private void remplir(DemandeSignature d, FinalizeUploadRequestDto requete, OcrSessionData session, String cle)
    {
        d.setNomFichier(session.originalFilename);
        d.setOriginalSha256(session.originalSha256);
        d.setPdfaSha256(session.pdfaSha256);
        d.setTexteNormaliseSha256(session.texteNormaliseSha256);
        d.setTexteChiffre(chiffrer(session.extractedText));
        d.setCleStockage(cle);
        saisir(d, requete, session.suggestions);
    }

    private void saisir(DemandeSignature d, FinalizeUploadRequestDto requete, Map<String, String> suggestions)
    {
        d.setTitre(requete.getDocumentUploadDto().getTitre());
        d.setPrive(requete.getDocumentUploadDto().getAccess() == TypeAccess.PRIVE);
        try
        {
            d.setRequeteJson(json.writeValueAsString(new Contenu(requete, suggestions)));
        }
        catch (JsonProcessingException e)
        {
            throw new BusinessException("Saisie impossible à enregistrer", e);
        }
    }

    // ── Listes ──────────────────────────────────────────────────────────────────────────────

    public Compteurs compteurs(User utilisateur)
    {
        return transaction.execute(tx ->
        {
            Perimetre perimetre = perimetres.charger();
            Set<Long> unitesPossibles = perimetre.unitesPossibles(utilisateur.getId());
            List<DemandeSignature> aSigner = aSigner(utilisateur, perimetre, unitesPossibles);
            long obligatoires = aSigner.stream().filter(DemandeSignature::isObligatoire).count();
            List<DemandeSignature> depots = mesDepots(utilisateur);
            long aCorriger = depots.stream().filter(d -> d.getStatut() == StatutDemande.A_CORRIGER).count();
            return new Compteurs(!unitesPossibles.isEmpty(), obligatoires,
                aSigner.stream().filter(d -> d.isObligatoire() && enRetard(d)).count(),
                aSigner.size() - obligatoires, aCorriger, depots.size() - aCorriger,
                images.existe(utilisateur.getId()), JOURS_RETARD);
        });
    }

    public PageDemandes lister(User utilisateur, Vue vue, String recherche, Long typeId, int page, int taille)
    {
        return transaction.execute(tx ->
        {
            List<DemandeSignature> toutes = switch (vue)
            {
                case OBLIGATOIRES -> aSigner(utilisateur, null, null).stream().filter(DemandeSignature::isObligatoire).toList();
                case FACULTATIVES -> aSigner(utilisateur, null, null).stream().filter(d -> !d.isObligatoire()).toList();
                case MES_DEPOTS -> mesDepots(utilisateur);
                case SUPERVISION -> supervision(utilisateur);
            };
            boolean masquer = vue == Vue.SUPERVISION;
            String cherche = recherche == null ? "" : recherche.trim().toLowerCase();
            List<Demande> filtrees = toutes.stream()
                .filter(d -> typeId == null || d.getTypeDocument().getId().equals(typeId))
                .map(d -> versDto(d, utilisateur, masquer))
                .filter(d -> cherche.isEmpty() || d.titre().toLowerCase().contains(cherche)
                    || d.typeDocumentNom().toLowerCase().contains(cherche) || d.deposant().toLowerCase().contains(cherche))
                .toList();
            int n = Math.max(1, Math.min(taille, TAILLE_PAGE_MAX));
            int p = Math.max(0, page);
            return new PageDemandes(filtrees.stream().skip((long) p * n).limit(n).toList(), p, n, filtrees.size(),
                (filtrees.size() + n - 1) / n);
        });
    }

    /** Ce que cette personne peut signer aujourd'hui, du plus ancien au plus récent. */
    private List<DemandeSignature> aSigner(User utilisateur, Perimetre connu, Set<Long> unitesConnues)
    {
        Perimetre perimetre = connu != null ? connu : perimetres.charger();
        Set<Long> uoIds = unitesConnues != null ? unitesConnues : perimetre.unitesPossibles(utilisateur.getId());
        if (uoIds.isEmpty())
        {
            return List.of();
        }
        return demandes.findASigner(uoIds).stream()
            .filter(d -> signataire(perimetre, d, utilisateur.getId()) != null)
            .toList();
    }

    /** Dépôts de l'archiviste encore masqués, et ceux d'un collègue absent qu'il peut reprendre. */
    private List<DemandeSignature> mesDepots(User utilisateur)
    {
        Map<UUID, Long> archivistes = archivistes();
        Long uoId = archivistes.get(utilisateur.getId());
        if (uoId == null)
        {
            return List.of();
        }
        return demandes.findObligatoires(Set.of(uoId), OUVERTES).stream()
            .filter(d -> d.getDeposant().getId().equals(utilisateur.getId()) || reprisePossible(d, archivistes))
            // Les documents à corriger d'abord : c'est la seule action attendue de l'archiviste.
            .sorted(Comparator.comparing((DemandeSignature d) -> d.getStatut() != StatutDemande.A_CORRIGER))
            .toList();
    }

    /** Vue de suivi des administrateurs d'unité : ils savent ce qui attend, sans pouvoir l'ouvrir. */
    private List<DemandeSignature> supervision(User utilisateur)
    {
        Set<Long> uoIds = unites.getUoIdsSousAutorite(utilisateur);
        if (uoIds == null)
        {
            uoIds = Set.copyOf(toutesLesUnites());
        }
        return uoIds.isEmpty() ? List.of() : demandes.findObligatoires(uoIds, OUVERTES);
    }

    private Collection<Long> toutesLesUnites()
    {
        return em.createQuery("SELECT u.id FROM UniteOrganisationnelle u", Long.class).getResultList();
    }

    private Map<UUID, Long> archivistes()
    {
        return membres.findActifsParRole(Role_Name.ARCHIVISTE).stream()
            .collect(Collectors.toMap(m -> m.getUser().getId(), m -> m.getUniteOrganisationnelle().getId(), (a, b) -> a));
    }

    /** Un document refusé ne reste pas bloqué parce que son archiviste est parti, a changé d'unité ou ne réagit pas. */
    private static boolean reprisePossible(DemandeSignature d, Map<UUID, Long> archivistes)
    {
        return d.getStatut() == StatutDemande.A_CORRIGER
            && (!d.getUniteOrganisationnelle().getId().equals(archivistes.get(d.getDeposant().getId()))
                || jours(d.getRefuseeLe()) >= JOURS_RETARD);
    }

    // ── Détail et lecture du document ───────────────────────────────────────────────────────

    public Detail detail(UUID id, User utilisateur)
    {
        return transaction.execute(tx ->
        {
            DemandeSignature d = accessible(id, utilisateur);
            boolean deposant = d.getDeposant().getId().equals(utilisateur.getId());
            boolean aCorriger = d.getStatut() == StatutDemande.A_CORRIGER;
            Contenu contenu = d.getRequeteJson() == null ? null : contenu(d);
            List<FinalizeUploadRequestDto.MetaDataValueDto> metaData = contenu != null
                ? contenu.requete().getMetaDataValidated()
                : d.getDocument() == null ? List.of() : metaData(d.getDocument());
            return new Detail(versDto(d, utilisateur, false), placementDe(d.getTypeDocument()),
                evenements.findByDemandeIdOrderById(id).stream().map(DemandeSignatureService::versDto).toList(),
                metaData, deposant && aCorriger && contenu != null ? contenu.requete() : null,
                d.getStatut() == StatutDemande.EN_ATTENTE && signataire(perimetres.charger(), d, utilisateur.getId()) != null,
                deposant && aCorriger, !deposant && reprisePossible(d, archivistes()));
        });
    }

    public byte[] lirePdf(UUID id, User utilisateur)
    {
        DemandeSignature d = transaction.execute(tx -> accessible(id, utilisateur));
        byte[] pdf = octets(d);
        audit.log(utilisateur, AuditAction.DOCUMENT_CONSULTE,
            d.isObligatoire() ? AuditCible.DEMANDE_SIGNATURE : AuditCible.DOCUMENT,
            (d.isObligatoire() ? d.getId() : d.getDocument().getId()).toString(), d.getUniteOrganisationnelle().getId(),
            "Consultation, avant signature, du document \"" + d.getTitre() + "\" par " + utilisateur.getEmail(), true);
        return pdf;
    }

    /** Fichier à signer, contrôlé : ce que le responsable lit est bien ce qui sera signé. */
    byte[] octets(DemandeSignature d)
    {
        if (d.isObligatoire())
        {
            return zoneAttente.lire(d.getCleStockage(), d.getPdfaSha256());
        }
        return documentService.lireBytesPdfAViaAttestation(d.getDocument());
    }

    /** Ouverte aux seules personnes concernées : son signataire, son déposant, ou le collègue qui peut la reprendre. */
    private DemandeSignature accessible(UUID id, User utilisateur)
    {
        DemandeSignature d = demandes.findCompleteById(id).orElseThrow(() -> new BusinessException("Demande de signature introuvable"));
        boolean ouverte = OUVERTES.contains(d.getStatut());
        boolean signataire = ouverte && d.getStatut() != StatutDemande.A_CORRIGER
            && signataire(perimetres.charger(), d, utilisateur.getId()) != null;
        boolean deposant = ouverte && d.getDeposant().getId().equals(utilisateur.getId());
        boolean collegue = !deposant && reprisePossible(d, archivistes())
            && unites.estArchivisteDeUO(d.getUniteOrganisationnelle().getId(), utilisateur);
        if (!signataire && !deposant && !collegue)
        {
            throw new AccessDeniedException("Cette demande de signature n'est plus ouverte, ou ne vous concerne pas");
        }
        return d;
    }

    static Signataire signataire(Perimetre perimetre, DemandeSignature d, UUID utilisateurId)
    {
        return perimetre.signataire(d.getUniteOrganisationnelle().getId(), d.getDeposant().getId(), utilisateurId).orElse(null);
    }

    // ── Refus, correction, abandon, reprise ─────────────────────────────────────────────────

    /** Signature obligatoire refusée : le document retourne à son archiviste, toujours masqué, avec le motif saisi. */
    public void refuser(UUID id, User utilisateur, String motifSaisi)
    {
        String motif = motif(motifSaisi);
        DemandeSignature d = transaction.execute(tx ->
        {
            DemandeSignature x = verrouiller(id);
            exigerSignataire(x, utilisateur);
            exiger(x, StatutDemande.EN_ATTENTE);
            if (!x.isObligatoire())
            {
                throw new BusinessException("Signature facultative : ce document n'a pas à être refusé, vous pouvez l'écarter de votre liste");
            }
            User acteur = utilisateur(utilisateur.getId());
            x.setStatut(StatutDemande.A_CORRIGER);
            x.setMotifRefus(motif);
            x.setRefuseeLe(Instant.now());
            x.setRefuseePar(acteur);
            tracer(x, GenreEvenement.REFUS, acteur, motif, x.getPdfaSha256());
            return charger(x);
        });
        audit.log(utilisateur, AuditAction.DOCUMENT_SIGNATURE_REFUSEE, AuditCible.DEMANDE_SIGNATURE, id.toString(),
            d.getUniteOrganisationnelle().getId(), "Signature du document \"" + d.getTitre() + "\" refusée par "
                + utilisateur.getEmail() + " — motif : " + motif, true);
        notifier(List.of(d.getDeposant()), NotificationType.SIGNATURE_REFUSEE,
            "Signature refusée pour \"" + d.getTitre() + "\". Motif : " + motif + " — à corriger dans « Dépôts en attente ».");
    }

    /** Signature facultative dont le responsable ne veut pas : elle quitte sa liste, le document reste archivé et « Non signé ». */
    public void ecarter(UUID id, User utilisateur)
    {
        transaction.executeWithoutResult(tx ->
        {
            DemandeSignature d = verrouiller(id);
            exigerSignataire(d, utilisateur);
            exiger(d, StatutDemande.EN_ATTENTE);
            if (d.isObligatoire())
            {
                throw new BusinessException("Signature obligatoire : signez ce document ou refusez-le avec un motif");
            }
            clore(d, StatutDemande.ECARTEE);
            tracer(d, GenreEvenement.ECART, utilisateur(utilisateur.getId()), null, d.getPdfaSha256());
        });
    }

    /**
     * Correction d'un document refusé puis nouvelle soumission. Avec un identifiant de session, le fichier est remplacé ;
     * sans, seules les informations changent. Mêmes contrôles qu'à un premier dépôt.
     */
    public void corriger(UUID id, User utilisateur, FinalizeUploadRequestDto requete)
    {
        if (requete.getDocumentUploadDto() == null || requete.getMetaDataValidated() == null)
        {
            throw new BusinessException("Données du document manquantes");
        }
        requete.getDocumentUploadDto().setUploadedById(utilisateur.getId());
        DemandeSignature actuelle = transaction.execute(tx ->
        {
            DemandeSignature d = demandes.findCompleteById(id).orElseThrow(() -> new BusinessException("Demande de signature introuvable"));
            exigerDeposant(d, utilisateur);
            exiger(d, StatutDemande.A_CORRIGER);
            return d;
        });

        OcrSessionData nouvelle = nouvelleSession(requete, actuelle, utilisateur);
        OcrSessionData aControler = nouvelle != null ? nouvelle : sessionDe(actuelle, null);
        archivage.archiver(requete, aControler, utilisateur.getId(), DocumentUploadeService.OptionsArchivage.CONTROLE);

        String ancienneCle = actuelle.getCleStockage();
        String nouvelleCle = nouvelle == null ? null : zoneAttente.deposer(nouvelle.pdfABytes);
        DemandeSignature d;
        try
        {
            d = transaction.execute(tx ->
            {
                DemandeSignature x = verrouiller(id);
                exigerDeposant(x, utilisateur);
                exiger(x, StatutDemande.A_CORRIGER);
                if (nouvelle != null)
                {
                    remplir(x, requete, nouvelle, nouvelleCle);
                }
                else
                {
                    saisir(x, requete, contenu(x).suggestions());
                }
                x.setStatut(StatutDemande.EN_ATTENTE);
                x.setSoumiseLe(Instant.now());
                x.setDerniereRelanceLe(null);
                x.setDerniereErreur(null);
                demandes.saveAndFlush(x);
                tracer(x, GenreEvenement.CORRECTION, utilisateur(utilisateur.getId()),
                    nouvelle != null ? "Fichier remplacé" : "Informations corrigées", x.getPdfaSha256());
                return charger(x);
            });
        }
        catch (RuntimeException e)
        {
            zoneAttente.supprimer(nouvelleCle);
            throw enClair(e);
        }
        if (nouvelle != null)
        {
            zoneAttente.supprimer(ancienneCle);
            sessions.deleteSession(nouvelle.sessionId);
        }
        annoncerASigner(d, "Document \"" + d.getTitre() + "\" corrigé et soumis à nouveau à la signature");
    }

    private OcrSessionData nouvelleSession(FinalizeUploadRequestDto requete, DemandeSignature d, User utilisateur)
    {
        if (requete.getSessionId() == null || requete.getSessionId().isBlank())
        {
            return null;
        }
        OcrSessionData session;
        try
        {
            session = sessions.getSession(UUID.fromString(requete.getSessionId()));
        }
        catch (IllegalArgumentException e)
        {
            throw new BusinessException("Session de dépôt invalide");
        }
        if (session == null || (session.proprietaireId != null && !session.proprietaireId.equals(utilisateur.getId())))
        {
            throw new BusinessException("Session expirée ou inexistante. Veuillez re-déposer le fichier.");
        }
        if (!session.typeDocumentId.equals(d.getTypeDocument().getId()))
        {
            throw new BusinessException("Le fichier corrigé doit être du même type que le document refusé");
        }
        return session;
    }

    /** L'archiviste renonce : le document n'entrera pas dans les archives, sa trace (motif, empreinte) reste. */
    public void abandonner(UUID id, User utilisateur, String motifSaisi)
    {
        String motif = motif(motifSaisi);
        String[] cle = new String[1];
        DemandeSignature d = transaction.execute(tx ->
        {
            DemandeSignature x = verrouiller(id);
            exigerDeposant(x, utilisateur);
            if (!x.isObligatoire() || (x.getStatut() != StatutDemande.A_CORRIGER && x.getStatut() != StatutDemande.EN_ATTENTE))
            {
                throw new BusinessException("Ce document ne peut plus être abandonné");
            }
            cle[0] = x.getCleStockage();
            tracer(x, GenreEvenement.ABANDON, utilisateur(utilisateur.getId()), motif, x.getPdfaSha256());
            clore(x, StatutDemande.ABANDONNEE);
            return charger(x);
        });
        zoneAttente.supprimer(cle[0]);
        audit.log(utilisateur, AuditAction.DOCUMENT_SIGNATURE_ABANDONNEE, AuditCible.DEMANDE_SIGNATURE, id.toString(),
            d.getUniteOrganisationnelle().getId(), "Dépôt \"" + d.getTitre() + "\" abandonné par " + utilisateur.getEmail()
                + " — motif : " + motif + " — SHA-256 PDF/A : " + d.getPdfaSha256(), true);
    }

    /** Un autre archiviste de l'unité prend en charge la correction d'un collègue absent. */
    public void reprendre(UUID id, User utilisateur)
    {
        DemandeSignature d = transaction.execute(tx ->
        {
            DemandeSignature x = verrouiller(id);
            if (!unites.estArchivisteDeUO(x.getUniteOrganisationnelle().getId(), utilisateur) || !reprisePossible(x, archivistes()))
            {
                throw new AccessDeniedException("Ce document est encore entre les mains de l'archiviste qui l'a déposé");
            }
            User repreneur = utilisateur(utilisateur.getId());
            x.setDeposant(repreneur);
            tracer(x, GenreEvenement.CORRECTION, repreneur, "Correction reprise par un autre archiviste", x.getPdfaSha256());
            return charger(x);
        });
        audit.log(utilisateur, AuditAction.DOCUMENT_SOUMIS_SIGNATURE, AuditCible.DEMANDE_SIGNATURE, id.toString(),
            d.getUniteOrganisationnelle().getId(), "Correction du document \"" + d.getTitre() + "\" reprise par " + utilisateur.getEmail(), true);
    }

    // ── Outils partagés avec la signature ───────────────────────────────────────────────────

    /**
     * Demande relue en base ET verrouillée jusqu'à la fin de la transaction : deux actions simultanées (signer et refuser,
     * deux signataires…) passent l'une après l'autre, la seconde voyant le résultat de la première.
     */
    DemandeSignature verrouiller(UUID id)
    {
        DemandeSignature d = demandes.findById(id).orElseThrow(() -> new BusinessException("Demande de signature introuvable"));
        em.refresh(d, LockModeType.PESSIMISTIC_WRITE);
        return d;
    }

    void exigerSignataire(DemandeSignature d, User utilisateur)
    {
        if (signataire(perimetres.charger(), d, utilisateur.getId()) == null)
        {
            throw new AccessDeniedException(d.getDeposant().getId().equals(utilisateur.getId())
                ? "Vous avez déposé ce document : il doit être signé par quelqu'un d'autre"
                : "Vous n'êtes pas le responsable chargé de signer ce document");
        }
    }

    private static void exigerDeposant(DemandeSignature d, User utilisateur)
    {
        if (!d.getDeposant().getId().equals(utilisateur.getId()))
        {
            throw new AccessDeniedException("Seul l'archiviste qui a déposé ce document peut le faire");
        }
    }

    static void exiger(DemandeSignature d, StatutDemande attendu)
    {
        if (d.getStatut() != attendu)
        {
            throw new BusinessException(switch (d.getStatut())
            {
                case SIGNEE -> "Ce document a déjà été signé";
                case EN_COURS -> "La signature de ce document est déjà en cours";
                case A_CORRIGER -> "Ce document a été refusé : il est chez l'archiviste pour correction";
                case ABANDONNEE -> "Ce dépôt a été abandonné par l'archiviste";
                case ECARTEE -> "Ce document a été écarté de la liste des signatures";
                case EN_ATTENTE -> "Ce document attend la signature du responsable : il ne peut pas être corrigé maintenant";
            });
        }
    }

    /** Fin de la demande : ce qui n'a plus d'utilité (saisie, texte) n'est pas conservé. */
    void clore(DemandeSignature d, StatutDemande statut)
    {
        d.setStatut(statut);
        d.setTermineeLe(Instant.now());
        d.setJeton(null);
        d.setEnCoursDepuis(null);
        d.setDerniereErreur(null);
        d.setRequeteJson(null);
        d.setTexteChiffre(null);
        d.setCleStockage(null);
    }

    void tracer(DemandeSignature d, GenreEvenement genre, User acteur, String motif, String empreinte)
    {
        EvenementSignature e = new EvenementSignature();
        e.setDemande(d);
        e.setGenre(genre);
        e.setActeur(acteur);
        e.setActeurNom(nomDe(acteur));
        e.setMotif(motif);
        e.setEmpreinte(empreinte);
        e.setSurvenuLe(Instant.now());
        evenements.save(e);
    }

    /** Session de dépôt reconstituée à partir de la demande, pour rejouer l'archivage. */
    OcrSessionData sessionDe(DemandeSignature d, byte[] pdf)
    {
        OcrSessionData s = new OcrSessionData();
        s.typeDocumentId = d.getTypeDocument().getId();
        s.originalFilename = d.getNomFichier() == null ? "document.pdf" : d.getNomFichier();
        s.originalSha256 = d.getOriginalSha256();
        s.pdfaSha256 = d.getPdfaSha256();
        s.texteNormaliseSha256 = d.getTexteNormaliseSha256();
        s.extractedText = d.getTexteChiffre() == null ? null
            : new String(chiffrement.decrypt(d.getTexteChiffre()), StandardCharsets.UTF_8);
        s.pdfABytes = pdf;
        s.suggestions = d.getRequeteJson() == null ? null : contenu(d).suggestions();
        return s;
    }

    Contenu contenu(DemandeSignature d)
    {
        try
        {
            return json.readValue(d.getRequeteJson(), Contenu.class);
        }
        catch (JsonProcessingException e)
        {
            throw new BusinessException("La saisie de ce document est illisible", e);
        }
    }

    static List<FinalizeUploadRequestDto.MetaDataValueDto> metaData(Document document)
    {
        return document.getData().stream()
            .filter(v -> v.getMetaData() != null)
            .map(v -> new FinalizeUploadRequestDto.MetaDataValueDto(v.getMetaData().getNom(), v.getValeur(), null))
            .toList();
    }

    static Placement placementDe(TypeDocument type)
    {
        return type.getSignatureX() == null ? PLACEMENT_PAR_DEFAUT
            : new Placement(type.getSignaturePage() == null ? 0 : type.getSignaturePage(), type.getSignatureX(),
                type.getSignatureY(), type.getSignatureLargeur(), type.getSignatureHauteur());
    }

    /** Une notification manquée ne doit jamais défaire une action réussie. */
    void notifier(Collection<User> destinataires, NotificationType type, String message)
    {
        try
        {
            notifications.notifier(destinataires, type, message);
        }
        catch (RuntimeException e)
        {
            log.warn("[Signature] Notification {} non envoyée : {}", type, e.getMessage());
        }
    }

    private void annoncerASigner(DemandeSignature d, String description)
    {
        Long uoId = d.getUniteOrganisationnelle().getId();
        audit.log(d.getDeposant(), AuditAction.DOCUMENT_SOUMIS_SIGNATURE, AuditCible.DEMANDE_SIGNATURE, d.getId().toString(), uoId,
            description + " — SHA-256 PDF/A : " + d.getPdfaSha256(), true);
        try
        {
            List<User> signataires = perimetres.charger().signataires(uoId, d.getDeposant().getId()).stream()
                .map(Signataire::personne).toList();
            if (!signataires.isEmpty())
            {
                notifications.notifierSiRienEnAttente(signataires, NotificationType.SIGNATURE_A_FAIRE,
                    "Des documents attendent votre signature. Ils restent masqués tant qu'ils ne sont pas signés.");
                return;
            }
            // Le dépôt est accepté, mais personne ne pourra le signer : à l'administrateur de nommer quelqu'un.
            List<User> administrateurs = unites.getAdminUOAvecAutoriteSur(uoId);
            notifications.notifierSiRienEnAttente(
                administrateurs.isEmpty() ? utilisateurs.findByRoleName(Role_Name.ADMIN) : administrateurs,
                NotificationType.SIGNATURE_RELANCE, "Aucun responsable ne peut signer les documents de l'unité \""
                    + d.getUniteOrganisationnelle().getNom() + "\" : ils restent masqués. Attribuez le rôle Responsable d'unité.");
        }
        catch (RuntimeException e)
        {
            log.warn("[Signature] Notification du signataire impossible pour {} : {}", d.getId(), e.getMessage());
        }
    }

    static String motif(String saisi)
    {
        String motif = saisi == null ? "" : saisi.trim();
        if (motif.length() < MOTIF_MIN)
        {
            throw new BusinessException("Le motif est obligatoire : au moins " + MOTIF_MIN + " caractères");
        }
        if (motif.length() > MOTIF_MAX)
        {
            throw new BusinessException("Motif trop long : " + MOTIF_MAX + " caractères au maximum");
        }
        return motif;
    }

    static String nomDe(User u)
    {
        return u.getPrenom() + " " + u.getNom();
    }

    static boolean enRetard(DemandeSignature d)
    {
        return jours(d.getSoumiseLe()) >= JOURS_RETARD;
    }

    private static long jours(Instant depuis)
    {
        return depuis == null ? 0 : Duration.between(depuis, Instant.now()).toDays();
    }

    User utilisateur(UUID id)
    {
        return utilisateurs.findById(id).orElseThrow(() -> new BusinessException("Utilisateur introuvable"));
    }

    /** Charge ce qui sera lu après la transaction. */
    private static DemandeSignature charger(DemandeSignature d)
    {
        d.getUniteOrganisationnelle().getNom();
        d.getTypeDocument().getNom();
        d.getDeposant().getEmail();
        return d;
    }

    private byte[] chiffrer(String texte)
    {
        return texte == null || texte.isBlank() ? null : chiffrement.encrypt(texte.getBytes(StandardCharsets.UTF_8));
    }

    private static RuntimeException enClair(RuntimeException e)
    {
        return e instanceof DataIntegrityViolationException && String.valueOf(e.getMessage()).contains("uk_demandes_signature_fichier")
            ? new BusinessException(DocumentUploadeService.DEPOT_DEJA_EN_ATTENTE) : e;
    }

    private Demande versDto(DemandeSignature d, User lecteur, boolean masquer)
    {
        boolean obligatoireOuverte = d.isObligatoire() && OUVERTES.contains(d.getStatut());
        TypeDocument type = d.getTypeDocument();
        return new Demande(d.getId(), d.isObligatoire(), d.getStatut().name(),
            masquer && d.isPrive() ? "Document privé" : d.getTitre(), type.getId(), type.getNom(),
            d.getUniteOrganisationnelle().getId(), d.getUniteOrganisationnelle().getNom(), nomDe(d.getDeposant()), d.isPrive(),
            d.getSoumiseLe(), jours(d.getSoumiseLe()), obligatoireOuverte && enRetard(d),
            masquer ? null : d.getMotifRefus(), d.getRefuseeLe(), type.isSignatureLotAutorise(),
            type.getSignatureMode() == ModeSignature.NUMERIQUE_IMAGE ? "NUMERIQUE_IMAGE" : "NUMERIQUE",
            d.getDocument() == null ? null : d.getDocument().getId(), masquer ? null : d.getDerniereErreur(),
            d.getStatut() == StatutDemande.A_CORRIGER && !d.getDeposant().getId().equals(lecteur.getId()));
    }

    static Evenement versDto(EvenementSignature e)
    {
        return new Evenement(e.getGenre().name(), e.getActeurNom(), e.getMotif(), e.getEmpreinte(), e.getSurvenuLe());
    }
}
