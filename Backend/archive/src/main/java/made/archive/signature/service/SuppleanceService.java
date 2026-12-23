package made.archive.signature.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.service.AuditLogService;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.notification.entite.NotificationType;
import made.archive.organisation.entite.MembreUniteOrganisationnelle;
import made.archive.organisation.repository.MembreUORepository;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.signature.dto.SignatureDtos.DemandeSuppleance;
import made.archive.signature.dto.SignatureDtos.Personne;
import made.archive.signature.dto.SignatureDtos.Suppleance;
import made.archive.signature.entite.SuppleanceSignature;
import made.archive.signature.repository.SuppleanceSignatureRepository;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.utilisateur.repository.UserRepository;

/**
 * Remplacement d'un responsable absent, entre deux dates. Décidé par le responsable lui-même ou par l'administrateur de son
 * unité ; s'arrête seul à la date de fin. Le suppléant signe en son nom, sa qualité de suppléant figure dans la signature.
 */
@Service
@RequiredArgsConstructor
public class SuppleanceService
{
    private static final int DUREE_MAX_JOURS = 366;
    private static final DateTimeFormatter JOUR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final SuppleanceSignatureRepository suppleances;
    private final MembreUORepository membres;
    private final UniteOrganisationnelleService unites;
    private final UserRepository utilisateurs;
    private final DemandeSignatureService demandes;
    private final AuditLogService audit;

    @Transactional(readOnly = true)
    public List<Suppleance> lister(User utilisateur)
    {
        return suppleances.findAVenirOuEnVigueur(LocalDate.now()).stream()
            .filter(s -> s.getSuppleant().getId().equals(utilisateur.getId()) || peutGerer(s.getTitulaire(), utilisateur))
            .map(this::versDto)
            .toList();
    }

    /** Responsables pour lesquels cette personne peut désigner un suppléant : elle-même, ou ceux de son périmètre. */
    @Transactional(readOnly = true)
    public List<Personne> titulaires(User utilisateur)
    {
        return membres.findActifsParRole(Role_Name.RESPONSABLE_UO).stream()
            .filter(m -> peutGerer(m.getUser(), utilisateur))
            .map(SuppleanceService::personne)
            .toList();
    }

    /** Suppléants possibles : comptes actifs de l'unité du titulaire, ou d'une unité dont elle dépend. */
    @Transactional(readOnly = true)
    public List<Personne> candidats(UUID titulaireId, User utilisateur)
    {
        User titulaire = titulaire(titulaireId);
        exigerGestion(titulaire, utilisateur);
        return candidats(titulaire).stream().map(SuppleanceService::personne).toList();
    }

    private List<MembreUniteOrganisationnelle> candidats(User titulaire)
    {
        List<Long> chemin = new ArrayList<>();
        var unite = unites.getUOActuelleEntite(titulaire.getId());
        for (int i = 0; unite != null && i < 100; i++)
        {
            chemin.add(unite.getId());
            unite = unite.getParent();
        }
        return membres.findByUniteOrganisationnelleIdInAndActifTrue(chemin).stream()
            .filter(m -> Boolean.TRUE.equals(m.getUser().getActif()) && !m.getUser().getId().equals(titulaire.getId()))
            .toList();
    }

    @Transactional
    public Suppleance creer(DemandeSuppleance demande, User utilisateur)
    {
        if (demande.titulaireId() == null || demande.suppleantId() == null || demande.debut() == null || demande.fin() == null)
        {
            throw new BusinessException("Choisissez le suppléant et les deux dates");
        }
        User titulaire = titulaire(demande.titulaireId());
        exigerGestion(titulaire, utilisateur);
        if (demande.fin().isBefore(demande.debut()) || demande.fin().isBefore(LocalDate.now()))
        {
            throw new BusinessException("La date de fin doit être postérieure au début et ne pas être déjà passée");
        }
        if (demande.debut().plusDays(DUREE_MAX_JOURS).isBefore(demande.fin()))
        {
            throw new BusinessException("Une suppléance dure un an au maximum");
        }
        User suppleant = candidats(titulaire).stream().map(MembreUniteOrganisationnelle::getUser)
            .filter(u -> u.getId().equals(demande.suppleantId())).findFirst()
            .orElseThrow(() -> new BusinessException("Le suppléant doit avoir un compte actif dans la même unité ou une unité dont elle dépend"));
        boolean chevauche = suppleances.findAVenirOuEnVigueur(LocalDate.now()).stream()
            .anyMatch(s -> s.getTitulaire().getId().equals(titulaire.getId()) && s.getSuppleant().getId().equals(suppleant.getId())
                && !s.getFin().isBefore(demande.debut()) && !s.getDebut().isAfter(demande.fin()));
        if (chevauche)
        {
            throw new BusinessException("Cette personne est déjà suppléante sur une partie de cette période");
        }

        SuppleanceSignature s = new SuppleanceSignature();
        s.setTitulaire(titulaire);
        s.setSuppleant(suppleant);
        s.setDebut(demande.debut());
        s.setFin(demande.fin());
        s.setCreePar(utilisateurs.findById(utilisateur.getId()).orElseThrow());
        s.setCreeLe(Instant.now());
        suppleances.save(s);

        String periode = "du " + JOUR.format(s.getDebut()) + " au " + JOUR.format(s.getFin());
        audit.log(utilisateur, AuditAction.SUPPLEANCE_CREEE, AuditCible.UTILISATEUR, titulaire.getId().toString(), uoDe(titulaire),
            DemandeSignatureService.nomDe(suppleant) + " désigné suppléant de " + DemandeSignatureService.nomDe(titulaire) + " " + periode, true);
        demandes.notifier(List.of(suppleant, titulaire), NotificationType.SUPPLEANCE_SIGNATURE,
            DemandeSignatureService.nomDe(suppleant) + " signe à la place de " + DemandeSignatureService.nomDe(titulaire) + " " + periode + ".");
        return versDto(s);
    }

    @Transactional
    public void annuler(Long id, User utilisateur)
    {
        SuppleanceSignature s = suppleances.findById(id).orElseThrow(() -> new BusinessException("Suppléance introuvable"));
        exigerGestion(s.getTitulaire(), utilisateur);
        if (s.getAnnuleeLe() != null)
        {
            return;
        }
        s.setAnnuleeLe(Instant.now());
        suppleances.save(s);
        audit.log(utilisateur, AuditAction.SUPPLEANCE_ANNULEE, AuditCible.UTILISATEUR, s.getTitulaire().getId().toString(),
            uoDe(s.getTitulaire()), "Fin de la suppléance de " + DemandeSignatureService.nomDe(s.getTitulaire()) + " par "
                + DemandeSignatureService.nomDe(s.getSuppleant()), true);
        demandes.notifier(List.of(s.getSuppleant()), NotificationType.SUPPLEANCE_SIGNATURE,
            "Vous ne remplacez plus " + DemandeSignatureService.nomDe(s.getTitulaire()) + " pour la signature des documents.");
    }

    private User titulaire(UUID id)
    {
        User u = utilisateurs.findById(id).orElseThrow(() -> new BusinessException("Responsable introuvable"));
        if (u.getRoles().stream().noneMatch(r -> r.getName() == Role_Name.RESPONSABLE_UO))
        {
            throw new BusinessException("Cette personne n'est pas responsable d'unité");
        }
        return u;
    }

    private boolean peutGerer(User titulaire, User utilisateur)
    {
        return titulaire.getId().equals(utilisateur.getId()) || unites.aAutoriteSurUtilisateur(titulaire.getId(), utilisateur);
    }

    private void exigerGestion(User titulaire, User utilisateur)
    {
        if (!peutGerer(titulaire, utilisateur))
        {
            throw new AccessDeniedException("Seuls le responsable lui-même ou son administrateur d'unité gèrent ses suppléants");
        }
    }

    private Long uoDe(User u)
    {
        return membres.findByUserIdAndActifTrue(u.getId()).map(m -> m.getUniteOrganisationnelle().getId()).orElse(null);
    }

    private static Personne personne(MembreUniteOrganisationnelle m)
    {
        return new Personne(m.getUser().getId(), m.getUser().getNom(), m.getUser().getPrenom(), m.getUniteOrganisationnelle().getNom());
    }

    private static Personne personne(User u)
    {
        return new Personne(u.getId(), u.getNom(), u.getPrenom(), null);
    }

    private Suppleance versDto(SuppleanceSignature s)
    {
        LocalDate jour = LocalDate.now();
        return new Suppleance(s.getId(), personne(s.getTitulaire()), personne(s.getSuppleant()), s.getDebut(), s.getFin(),
            !s.getDebut().isAfter(jour) && !s.getFin().isBefore(jour), DemandeSignatureService.nomDe(s.getCreePar()));
    }
}
