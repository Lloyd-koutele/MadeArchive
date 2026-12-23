package made.archive.organisation.service;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import jakarta.transaction.Transactional;
import made.archive.organisation.dto.MembreUODto;
import made.archive.organisation.dto.UOCheminProjection;
import made.archive.organisation.dto.UniteOrganisationnelleDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.organisation.entite.MembreUniteOrganisationnelle;
import made.archive.notification.entite.NotificationType;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.organisation.exception.UONomDejeExistantException;
import made.archive.organisation.exception.UONonVideException;
import made.archive.organisation.exception.UONotFoundException;
import made.archive.utilisateur.exception.UserNotFoundException;
import made.archive.organisation.repository.MembreUORepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.organisation.repository.UniteOrganisationnelleRepository;
import made.archive.organisation.repository.UniteOrganisationnelleRepository.UOParentProjection;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;
import made.archive.commun.util.NormalisationNoms;
import made.archive.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class UniteOrganisationnelleService
{
    private static final Logger log = LoggerFactory.getLogger(UniteOrganisationnelleService.class);

    private final UniteOrganisationnelleRepository uoRepository;
    private final UserRepository userRepository;
    private final TypeDocumentRepository typeDocumentRepository;
    private final MembreUORepository membreUORepository;
    // Pas de dépendance circulaire ici : AuditLogService, côté lecture, ne dépend PAS de ce
    // service (voir AuditLogController, qui résout lui-même le scoping ADMIN_UO) — seul ce
    // sens d'appel (écriture des logs) existe.
    private final AuditLogService auditLogService;
    private final UOTreeCacheService uoTreeCacheService;
    // Idem : NotificationService (écriture seule ici) ne dépend pas de ce service.
    private final NotificationService notificationService;
    // Idem : ni SessionInvalidationService ni ses propres dépendances (AuthCacheService,
    // UserActiveTokenRepository) ne dépendent de ce service — voir sa Javadoc.
    private final made.archive.utilisateur.security.SessionInvalidationService sessionInvalidationService;

    public UniteOrganisationnelleService(UniteOrganisationnelleRepository uoRepository, UserRepository userRepository, TypeDocumentRepository typeDocumentRepository, MembreUORepository membreUORepository, AuditLogService auditLogService, UOTreeCacheService uoTreeCacheService, NotificationService notificationService, made.archive.utilisateur.security.SessionInvalidationService sessionInvalidationService)
    {
        this.uoRepository = uoRepository;
        this.userRepository = userRepository;
        this.typeDocumentRepository = typeDocumentRepository;
        this.membreUORepository = membreUORepository;
        this.auditLogService = auditLogService;
        this.uoTreeCacheService = uoTreeCacheService;
        this.notificationService = notificationService;
        this.sessionInvalidationService = sessionInvalidationService;
    }

    @Transactional
    public UniteOrganisationnelleDto creatUO(UniteOrganisationnelleDto dto, User createBy)
    {
        UniteOrganisationnelle parent = null;

        if (dto.getParentId() == null)
        {
            if (!isAdmin(createBy))
                throw new AccessDeniedException("Seul un ADMIN peut créer une UO racine");
        }
        else
        {
            parent = uoRepository.findById(dto.getParentId())
                .orElseThrow(() -> new UONotFoundException(dto.getParentId()));

            if (!aAutoriteSur(dto.getParentId(), createBy))
                throw new AccessDeniedException(
                    "Vous devez être ADMIN, ou ADMIN_UO ayant autorité sur l'UO parente, pour créer une UO enfant");
        }

        verifierNomUnique(dto.getNom(), dto.getParentId());

        UniteOrganisationnelle nouvelleUO = new UniteOrganisationnelle();
        nouvelleUO.setNom(dto.getNom());
        nouvelleUO.setParent(parent);

        UniteOrganisationnelle saved = uoRepository.save(nouvelleUO);
        uoTreeCacheService.evictArbre();

        auditLogService.log(createBy, AuditAction.UO_CREEE, AuditCible.UNITE_ORGANISATIONNELLE,
            saved.getId().toString(), saved.getId(),
            "Création de l'UO " + saved.getNom()
                + (parent != null ? " (sous " + parent.getNom() + ")" : " (racine)"), true);

        notifierCreationUO(saved, parent, createBy);

        return toDTOAvecChemin(saved, createBy);
    }

    /**
     * Notifie la création d'une UO — best-effort, ne doit jamais faire
     * échouer la création elle-même. UO racine : uniquement les ADMIN
     * globaux. UO enfant : les ADMIN globaux + les ADMIN_UO ayant autorité
     * sur l'UO parente (elle-même ou un ancêtre — voir getAdminUOAvecAutoriteSur).
     */
    private void notifierCreationUO(UniteOrganisationnelle nouvelleUO, UniteOrganisationnelle parent, User createur)
    {
        try
        {
            List<User> destinataires = new ArrayList<>(userRepository.findByRoleName(Role_Name.ADMIN));
            String message;

            if (parent == null)
            {
                message = "Une nouvelle unité organisationnelle racine \"" + nouvelleUO.getNom()
                    + "\" a été créée par " + createur.getPrenom() + " " + createur.getNom() + ".";
            }
            else
            {
                destinataires.addAll(getAdminUOAvecAutoriteSur(parent.getId()));
                message = "Une nouvelle unité organisationnelle \"" + nouvelleUO.getNom()
                    + "\" a été créée sous \"" + parent.getNom() + "\" par "
                    + createur.getPrenom() + " " + createur.getNom() + ".";
            }

            notificationService.notifier(destinataires, NotificationType.UO_CREEE, message);
        }
        catch (Exception e)
        {
            log.warn("[UO] Notification (best-effort) échouée pour l'UO {} : {}",
                nouvelleUO.getId(), e.getMessage());
        }
    }

    @Transactional
    public UniteOrganisationnelleDto renommerUO(Long id, String nouveauNom, User currentUser)
    {
        if (nouveauNom == null || nouveauNom.isBlank())
        {
            throw new BusinessException("Le nom est obligatoire");
        }

        if (!aAutoriteSur(id, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        UniteOrganisationnelle uo = uoRepository.findById(id)
            .orElseThrow(() -> new UONotFoundException(id));

        if (!uo.getNom().equals(nouveauNom))
        {
            Long parentId = uo.getParent() != null ? uo.getParent().getId() : null;
            verifierNomUniqueExclut(nouveauNom, parentId, id);
            uo.setNom(nouveauNom);
            uoRepository.save(uo);
        }

        return toDTOAvecChemin(uo, currentUser);
    }

    @Transactional
    public UniteOrganisationnelleDto getUOById(Long id, User currentUser)
    {
        if (!aAutoriteSur(id, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        UniteOrganisationnelle uo = uoRepository.findById(id)
            .orElseThrow(() -> new UONotFoundException(id));

        return toDTOAvecChemin(uo, currentUser);
    }

    @Transactional
    public UniteOrganisationnelleDto getMonUO(User currentUser)
    {
        if (currentUser == null)
        {
            throw new BusinessException("Utilisateur non authentifié");
        }

        Long uoId = getUOActuelleId(currentUser.getId())
            .orElseThrow(() -> new BusinessException("Aucune unité organisationnelle rattachée à ce compte"));

        UniteOrganisationnelle uo = uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));

        return toDTOAvecChemin(uo, currentUser);
    }

    @Transactional
    public List<UniteOrganisationnelleDto> getAllUOs()
    {
        List<UniteOrganisationnelle> uos = uoRepository.findAll();

        Map<Long, String> chemins = chargerCheminComplets();

        return uos.stream()
            .map(uo -> toDto(uo, chemins.get(uo.getId())))
            .toList();
    }

    @Transactional
    public List<UniteOrganisationnelleDto> getUOsFilles(Long parentId, User currentUser)
    {
        if (!aAutoriteSur(parentId, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        List<UniteOrganisationnelle> uos = uoRepository.findByParentId(parentId);

        return uos.stream()
            .map(uo -> toDTOAvecChemin(uo, currentUser))
            .toList();
    }

    @Transactional
    public List<UniteOrganisationnelleDto> getSousArbre(Long racineId, User currentUser)
    {
        if (!aAutoriteSur(racineId, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        UniteOrganisationnelle racine = uoRepository.findById(racineId)
            .orElseThrow(() -> new UONotFoundException(racineId));

        List<UniteOrganisationnelle> resultat = new ArrayList<>();
        Deque<UniteOrganisationnelle> aTraiter = new ArrayDeque<>();
        aTraiter.push(racine);

        while (!aTraiter.isEmpty())
        {
            UniteOrganisationnelle courant = aTraiter.pop();
            resultat.add(courant);
            uoRepository.findByParentId(courant.getId()).forEach(aTraiter::push);
        }

        return resultat.stream()
            .map(uo -> toDTOAvecChemin(uo, currentUser))
            .toList();
    }

    @Transactional
    public List<MembreUODto> getMembres(Long uoId, User currentUser)
    {
        if (!aAutoriteSur(uoId, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));

        return membreUORepository.findByUniteOrganisationnelleId(uoId).stream()
            .map(m -> new MembreUODto(
                m.getUser().getId(),
                m.getUser().getNom(),
                m.getUser().getPrenom(),
                m.getUser().getEmail(),
                m.getDateAjout(),
                m.getActif(),
                m.getDateRetrait(),
                m.getRetirePar() != null ? m.getRetirePar().getNom() + " " + m.getRetirePar().getPrenom() : null
            ))
            .toList();
    }

    @Transactional
    public UniteOrganisationnelleDto updateUO(Long id, UniteOrganisationnelleDto dto, User currentUser)
    {
        if (!aAutoriteSur(id, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorisation pour modifier cette UO");

        UniteOrganisationnelle uo = uoRepository.findById(id)
            .orElseThrow(() -> new UONotFoundException(id));

        if (dto.getParentId() != null && dto.getParentId().equals(id))
        {
            throw new IllegalArgumentException("Une UO ne peut pas être son propre parent");
        }

        Long parentIdEffectif = dto.getParentId() != null
            ? dto.getParentId()
            : (uo.getParent() != null ? uo.getParent().getId() : null);

        String nomEffectif = (dto.getNom() != null && !dto.getNom().isBlank())
            ? dto.getNom()
            : uo.getNom();

        boolean nomChange = !nomEffectif.equals(uo.getNom());
        boolean parentChange = dto.getParentId() != null
                && !dto.getParentId().equals(uo.getParent() != null ? uo.getParent().getId() : null);

        if (nomChange || parentChange)
        {
            verifierNomUniqueExclut(nomEffectif, parentIdEffectif, id);
        }

        // Capturés AVANT toute mutation ci-dessous — nécessaires pour un message
        // d'audit précis ("de X vers Y") au lieu du simple "Modification de l'UO
        // X" générique d'origine, qui obligeait à recouper avec l'état ACTUEL de
        // l'arbre pour savoir ce qui avait réellement changé (un déplacement,
        // vers où ? depuis où ?).
        String ancienNom = uo.getNom();
        UniteOrganisationnelle ancienParent = uo.getParent();

        if (dto.getNom() != null && !dto.getNom().isBlank())
        {
            uo.setNom(dto.getNom());
        }

        if (dto.getParentId() != null)
        {
            if (dto.getParentId().equals(id))
            {
                throw new IllegalArgumentException("Une UO ne peut pas être son propre parent");
            }

            if (!aAutoriteSur(dto.getParentId(), currentUser))
                throw new AccessDeniedException("Vous n'avez pas l'autorité sur l'UO de destination");

            UniteOrganisationnelle nouveauParent = uoRepository.findById(dto.getParentId())
                .orElseThrow(() -> new UONotFoundException(dto.getParentId()));

            verifierPasDeCycle(uo, nouveauParent);
            uo.setParent(nouveauParent);
        }

        UniteOrganisationnelle updated = uoRepository.save(uo);

        if (parentChange)
        {
            // Seul un changement de PARENT modifie la forme de l'arbre — un
            // simple renommage (nomChange) n'a pas besoin d'évincer ce cache.
            uoTreeCacheService.evictArbre();
        }

        if (nomChange || parentChange)
        {
            String message = construireMessageModificationUO(
                ancienNom, updated.getNom(), ancienParent, updated.getParent());
            auditLogService.log(currentUser, AuditAction.UO_MODIFIEE, AuditCible.UNITE_ORGANISATIONNELLE,
                updated.getId().toString(), updated.getId(), message, true);
        }

        return toDTOAvecChemin(updated, currentUser);
    }

    /**
     * Message d'audit détaillé pour la modification d'une UO — précise
     * EXACTEMENT ce qui a changé (nom, UO parente, ou les deux à la fois),
     * plutôt que le "Modification de l'UO X" générique d'origine.
     */
    private String construireMessageModificationUO(
        String ancienNom, String nouveauNom,
        UniteOrganisationnelle ancienParent, UniteOrganisationnelle nouveauParent)
    {
        List<String> details = new ArrayList<>();

        if (!ancienNom.equals(nouveauNom))
        {
            details.add("nom : \"" + ancienNom + "\" → \"" + nouveauNom + "\"");
        }

        boolean parentChange = (ancienParent == null) != (nouveauParent == null)
            || (ancienParent != null && nouveauParent != null
                && !ancienParent.getId().equals(nouveauParent.getId()));
        if (parentChange)
        {
            String depuis = ancienParent != null ? ancienParent.getNom() : "racine";
            String vers = nouveauParent != null ? nouveauParent.getNom() : "racine";
            details.add("UO parente : \"" + depuis + "\" → \"" + vers + "\"");
        }

        return "Modification de l'UO " + nouveauNom + " (" + String.join(", ", details) + ")";
    }

    @Transactional
    public UniteOrganisationnelleDto deplacerVersRacine(Long id, User currentUser)
    {
        if (!isAdmin(currentUser))
            throw new AccessDeniedException("Seul un ADMIN peut déplacer une UO vers la racine");

        UniteOrganisationnelle uo = uoRepository.findById(id)
            .orElseThrow(() -> new UONotFoundException(id));

        if (uo.getParent() == null)
        {
            return toDTOAvecChemin(uo, currentUser);
        }

        verifierNomUniqueExclut(uo.getNom(), null, id);

        uo.setParent(null);
        UniteOrganisationnelle updated = uoRepository.save(uo);
        uoTreeCacheService.evictArbre();

        auditLogService.log(currentUser, AuditAction.UO_RACINE_CHANGEE, AuditCible.UNITE_ORGANISATIONNELLE,
            updated.getId().toString(), updated.getId(),
            "L'UO " + updated.getNom() + " devient une UO racine", true);

        return toDTOAvecChemin(updated, currentUser);
    }

    @Transactional
    public void supprimer(Long id, UUID userId)
    {
        User currentUser = userRepository.findById(userId)
            .orElseThrow(() -> new UserNotFoundException(userId));

        if (!aAutoriteSur(id, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorisation pour supprimer cette UO");

        UniteOrganisationnelle uo = uoRepository.findById(id)
            .orElseThrow(() -> new UONotFoundException(id));

        boolean aDesEnfants = uoRepository.hasChildren(id);
        boolean aDesUtilisateurs = membreUORepository.countByUniteOrganisationnelleIdAndActifTrue(id) > 0;
        boolean aDesTypeDocuments = !typeDocumentRepository.findByUniteOrganisationnelleId(id).isEmpty();

        if (aDesEnfants || aDesUtilisateurs || aDesTypeDocuments)
        {
            StringBuilder erreurs = new StringBuilder("Impossible de supprimer l'UO '" + uo.getNom() + "' : ");
            if (aDesEnfants) erreurs.append("elle possède des UO enfants ; ");
            if (aDesUtilisateurs) erreurs.append("elle possède des utilisateurs ; ");
            if (aDesTypeDocuments) erreurs.append("elle possède des types de documents ; ");

            throw new UONonVideException(erreurs.toString());
        }

        String nomSupprime = uo.getNom();
        uoRepository.delete(uo);
        uoTreeCacheService.evictArbre();

        // uoId = l'UO elle-même : elle vient d'être supprimée, mais un ADMIN_UO parent
        // reste légitimement intéressé par cette trace (elle était dans son sous-arbre).
        auditLogService.log(currentUser, AuditAction.UO_SUPPRIMEE, AuditCible.UNITE_ORGANISATIONNELLE,
            id.toString(), id, "Suppression de l'UO " + nomSupprime, true);
    }

    private void ajouterMembreInterne(UniteOrganisationnelle uo, User user, User addedBy)
    {
        Optional<MembreUniteOrganisationnelle> actif = membreUORepository.findByUserIdAndActifTrue(user.getId());

        if (actif.isPresent())
        {
            if (actif.get().getUniteOrganisationnelle().getId().equals(uo.getId()))
                return;

            throw new AccessDeniedException(
                "Cet utilisateur appartient déjà à une unité organisationnelle. Utilisez le changement d'UO pour le déplacer.");
        }

        MembreUniteOrganisationnelle membre = new MembreUniteOrganisationnelle();
        membre.setUser(user);
        membre.setUniteOrganisationnelle(uo);
        membre.setAjoutePar(addedBy);
        membre.setDateAjout(LocalDateTime.now());
        membre.setActif(true);
        membreUORepository.save(membre);
    }

    @Transactional
    public void ajouterMembre(Long uoId, UUID userId, User demandePar)
    {
        if (userId.equals(demandePar.getId()))
            throw new AccessDeniedException("Vous ne pouvez pas ajouter votre propre UO");

        if (!aAutoriteSur(uoId, demandePar))
            throw new AccessDeniedException("Vous n'avez pas l'autorisation d'ajouter un membre à cette UO");

        UniteOrganisationnelle uo = uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new UserNotFoundException(userId));

        ajouterMembreInterne(uo, user, demandePar);

        auditLogService.log(demandePar, AuditAction.UO_MEMBRE_AJOUTE, AuditCible.UNITE_ORGANISATIONNELLE,
            uoId.toString(), uoId, user.getEmail() + " ajouté à l'UO " + uo.getNom(), true);
    }

    @Transactional
    public void retirerMembre(Long uoId, UUID userId, User admin)
    {
        User cible = userRepository.findById(userId)
            .orElseThrow(() -> new UserNotFoundException(userId));

        if (userId.equals(admin.getId()))
            throw new AccessDeniedException("Vous ne pouvez pas retirer votre propre UO");
        if (isAdmin(cible) || isAdminUO(cible))
            throw new AccessDeniedException("Vous ne pouvez pas retirer l'admin de cette UO");

        if (!aAutoriteSur(uoId, admin))
            throw new AccessDeniedException("Vous n'avez pas l'autorisation de modifier cette UO");

        MembreUniteOrganisationnelle membership = membreUORepository.findByUserIdAndActifTrue(userId)
            .filter(m -> m.getUniteOrganisationnelle().getId().equals(uoId))
            .orElseThrow(() -> new AccessDeniedException("Cet utilisateur n'est pas membre actif de cette UO"));

        membership.setActif(false);
        membership.setDateRetrait(LocalDateTime.now());
        membership.setRetirePar(admin);
        membreUORepository.save(membership);

        auditLogService.log(admin, AuditAction.UO_MEMBRE_RETIRE, AuditCible.UNITE_ORGANISATIONNELLE,
            uoId.toString(), uoId, cible.getEmail() + " retiré de l'UO", true);
    }

    @Transactional
    public void retirerMembreAndAdmin(Long uoId, UUID userId, User admin)
    {
        if (userId.equals(admin.getId()))
            throw new AccessDeniedException("Vous ne pouvez pas retirer votre propre UO");

        if (!aAutoriteSur(uoId, admin))
            throw new AccessDeniedException("Vous n'avez pas l'autorisation de retirer cet ADMIN_UO");

        User cible = userRepository.findById(userId)
            .orElseThrow(() -> new UserNotFoundException(userId));

        MembreUniteOrganisationnelle membership = membreUORepository.findByUserIdAndActifTrue(userId)
            .filter(m -> m.getUniteOrganisationnelle().getId().equals(uoId))
            .orElseThrow(() -> new AccessDeniedException("Cet utilisateur n'est pas membre actif de cette UO"));

        membership.setActif(false);
        membership.setDateRetrait(LocalDateTime.now());
        membership.setRetirePar(admin);
        membreUORepository.save(membership);

        auditLogService.log(admin, AuditAction.UO_MEMBRE_RETIRE, AuditCible.UNITE_ORGANISATIONNELLE,
            uoId.toString(), uoId, cible.getEmail() + " (ADMIN_UO) retiré de l'UO", true);
    }

    private boolean isAdmin(User user)
    {
        if (user == null || user.getRoles() == null)
        {
            return false;
        }
        return user.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);
    }

    private boolean isAdminUO(User user)
    {
        if (user == null || user.getRoles() == null)
        {
            return false;
        }
        return user.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN_UO);
    }

    private boolean isArchiviste(User user)
    {
        if (user == null || user.getRoles() == null)
        {
            return false;
        }
        return user.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ARCHIVISTE);
    }

    /**
     * Doublon détecté après NORMALISATION (casse, accents, espacement — voir
     * NormalisationNoms), pas une simple comparaison IgnoreCase : "Éducation",
     * "education" ET "Education Nationale"→"educationnationale" (espaces
     * intégralement retirés, pas juste réduits) sont considérés comme LE MÊME
     * nom s'ils normalisent identiquement. Portée : entre frères/sœurs
     * (même parent, ou même niveau racine si parentId==null) — jamais globale
     * sur tout l'arbre.
     */
    private void verifierNomUnique(String nom, Long parentId)
    {
        List<UniteOrganisationnelle> fratrie = (parentId == null)
            ? uoRepository.findByParentIsNull()
            : uoRepository.findByParentId(parentId);

        String nomNormalise = NormalisationNoms.normaliser(nom);
        boolean existe = fratrie.stream()
            .anyMatch(u -> NormalisationNoms.normaliser(u.getNom()).equals(nomNormalise));

        if (existe)
        {
            throw new UONonVideException("Une UO avec le nom " + nom + "existe deja");
        }

        verifierPasMemeNomQueParent(parentId, nomNormalise);
    }

    /** Même vérification que verifierNomUnique, en excluant l'UO qu'on est justement en train de renommer/déplacer. */
    private void verifierNomUniqueExclut(String nom, Long parentId, Long exclutId)
    {
        List<UniteOrganisationnelle> fratrie = (parentId == null)
            ? uoRepository.findByParentIsNull()
            : uoRepository.findByParentId(parentId);

        String nomNormalise = NormalisationNoms.normaliser(nom);
        boolean conflit = fratrie.stream()
            .anyMatch(u -> NormalisationNoms.normaliser(u.getNom()).equals(nomNormalise) && !u.getId().equals(exclutId));

        if (conflit)
        {
            throw new UONomDejeExistantException(nom);
        }

        verifierPasMemeNomQueParent(parentId, nomNormalise);
    }

    /**
     * Une UO ne peut pas porter le même nom que son PARENT DIRECT — même
     * règle déjà en place pour les Dossiers et les Emplacements physiques
     * (voir DossierService/PhysicalLocationService.verifierNomUnique),
     * reprise ici à l'identique pour les UO, après normalisation (casse,
     * accents, espacement — voir NormalisationNoms), donc "Esp" et "esp "
     * comptent comme le même nom. parentId == null (racine) : rien à
     * comparer, jamais concerné par cette règle.
     */
    private void verifierPasMemeNomQueParent(Long parentId, String nomNormalise)
    {
        if (parentId == null)
        {
            return;
        }
        UniteOrganisationnelle parent = uoRepository.findById(parentId).orElse(null);
        if (parent != null && NormalisationNoms.normaliser(parent.getNom()).equals(nomNormalise))
        {
            throw new BusinessException(
                "Une UO ne peut pas porter le même nom que son parent direct (\"" + parent.getNom() + "\")");
        }
    }

    private void verifierPasDeCycle(UniteOrganisationnelle uo, UniteOrganisationnelle nouveauParent)
    {
        UniteOrganisationnelle courant = nouveauParent;
        while (courant != null)
        {
            if (courant.getId().equals(uo.getId()))
            {
                throw new IllegalArgumentException("Déplacement invalide : créerait un cycle dans la hiérarchie des UO");
            }
            courant = courant.getParent();
        }
    }

    private Map<Long, String> chargerCheminComplets()
    {
        return uoRepository.findAllCheminsComplets()
            .stream()
            .collect(Collectors.toMap(UOCheminProjection::getId, UOCheminProjection::getChemin));
    }

    /**
     * null si l'appelant est ADMIN (aucune troncature nécessaire) ou n'est pas
     * ADMIN_UO ; sinon l'id de sa propre UO administrée — à résoudre UNE FOIS
     * à la demande (ex. DocumentExportService.lancerExport, où l'appelant est
     * un objet pleinement chargé) et à transmettre tel quel à un traitement
     * différé (ex. génération @Async du ZIP d'export) qui n'a alors plus
     * besoin de recharger l'appelant, ni de savoir lire son rôle/UO — voir
     * chargerCheminsPourExport.
     */
    public Long getRacineTroncatureId(User appelant)
    {
        if (appelant == null || isAdmin(appelant) || !isAdminUO(appelant))
        {
            return null;
        }
        return getUOActuelleId(appelant.getId()).orElse(null);
    }

    /**
     * Chemins complets de TOUTES les UO, tronqués à racineTroncatureId si non
     * null (voir getRacineTroncatureId) — même garantie que cheminPourAffichage
     * mais en lot : un ADMIN_UO ne doit jamais voir apparaître le nom d'une UO
     * au-dessus de son périmètre administré, y compris dans l'arborescence
     * d'un ZIP d'export (DocumentExportGenerationService). racineTroncatureId
     * null : aucune troncature, chemin absolu complet (appelant ADMIN).
     */
    @Transactional
    public Map<Long, String> chargerCheminsPourExport(Long racineTroncatureId)
    {
        Map<Long, String> chemins = chargerCheminComplets();
        if (racineTroncatureId == null)
        {
            return chemins;
        }

        String racineChemin = chemins.get(racineTroncatureId);
        if (racineChemin == null || !racineChemin.contains("/"))
        {
            return chemins;
        }

        String prefixAncetres = racineChemin.substring(0, racineChemin.lastIndexOf('/') + 1);

        Map<Long, String> tronques = new HashMap<>();
        for (Map.Entry<Long, String> entree : chemins.entrySet())
        {
            String chemin = entree.getValue();
            tronques.put(entree.getKey(),
                chemin.startsWith(prefixAncetres) ? chemin.substring(prefixAncetres.length()) : chemin);
        }
        return tronques;
    }

    /**
     * currentUser null : chemin complet jusqu'à la racine absolue (utilisé
     * uniquement là où ce champ n'est jamais affiché à un utilisateur, voir
     * getUOActuelleUser — sinon toujours passer l'acteur courant).
     */
    private UniteOrganisationnelleDto toDTOAvecChemin(UniteOrganisationnelle uo, User currentUser)
    {
        return toDto(uo, cheminPourAffichage(uo, currentUser));
    }

    /**
     * Chemin affiché à CET utilisateur : complet jusqu'à la racine absolue
     * pour un ADMIN (ou currentUser null), mais TRONQUÉ à sa PROPRE UO
     * administrée pour un ADMIN_UO — ne doit jamais révéler l'existence d'une
     * UO parente au-dessus de son périmètre d'administration (même principe
     * de cloisonnement que getUoIdsVisiblesPourLecture pour documents/dossiers
     * : un ADMIN_UO d'"Esp", enfant d'"Ucad", ne doit jamais voir "Ucad").
     */
    private String cheminPourAffichage(UniteOrganisationnelle uo, User currentUser)
    {
        if (currentUser == null || isAdmin(currentUser) || !isAdminUO(currentUser))
        {
            return uoRepository.findCheminCompletById(uo.getId()).orElse(uo.getNom());
        }

        Long limiteId = getUOActuelleId(currentUser.getId()).orElse(null);
        return cheminTronque(uo, limiteId);
    }

    /** Remonte les parents de uo jusqu'à limiteId (inclus) ou jusqu'à la racine si limiteId est null/jamais atteint. */
    private String cheminTronque(UniteOrganisationnelle uo, Long limiteId)
    {
        Deque<String> segments = new ArrayDeque<>();
        UniteOrganisationnelle courant = uo;
        while (courant != null)
        {
            segments.addFirst(courant.getNom());
            if (limiteId != null && courant.getId().equals(limiteId))
            {
                break;
            }
            courant = courant.getParent();
        }
        return String.join("/", segments);
    }

    private UniteOrganisationnelleDto toDto(UniteOrganisationnelle uo, String cheminComplet)
    {
        return new UniteOrganisationnelleDto(
            uo.getId(),
            uo.getNom(),
            uo.getParent() != null ? uo.getParent().getId() : null,
            cheminComplet,
            null,
            null
        );
    }

    private List<Long> cheminVersRacine(Long uoId)
    {
        List<Long> chemin = new ArrayList<>();
        UniteOrganisationnelle courant = uoRepository.findById(uoId).orElse(null);
        while (courant != null)
        {
            chemin.add(courant.getId());
            courant = courant.getParent();
        }
        return chemin;
    }

    private Optional<Long> getUOActuelleId(UUID userId)
    {
        return membreUORepository.findByUserIdAndActifTrue(userId)
            .map(m -> m.getUniteOrganisationnelle().getId());
    }

    /**
     * cheminComplet toujours COMPLET ici (jamais tronqué) : réservé à des
     * vérifications d'autorité internes entre services (ex. estArchivisteDeUO,
     * peutGererDossier — comparaison d'id, jamais affiché à un utilisateur),
     * pas à un affichage — voir les appelants.
     */
    @Transactional
    public Optional<UniteOrganisationnelleDto> getUOActuelleUser(UUID userId)
    {
        return getUOActuelleId(userId).map(uoId -> {
            UniteOrganisationnelle uo = uoRepository.findById(uoId)
                .orElseThrow(() -> new UONotFoundException(uoId));

            return toDTOAvecChemin(uo, null);
        });
    }

    /**
     * Retourne l'entité UO actuelle (active) d'un utilisateur.
     * Utilisé notamment à l'upload d'un document, pour rattacher le document
     * à l'UO de l'archiviste (scope de la détection de doublons).
     */
    @Transactional
    public UniteOrganisationnelle getUOActuelleEntite(UUID userId)
    {
        Long uoId = getUOActuelleId(userId)
            .orElseThrow(() -> new BusinessException(
                "Cet utilisateur n'appartient à aucune unité organisationnelle active"));

        return uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));
    }

    public boolean aAutoriteSur(Long uoCibleId, User acteur)
    {
        if (isAdmin(acteur))
            return true;

        if (!isAdminUO(acteur))
            return false;

        Optional<Long> acteurUOId = getUOActuelleId(acteur.getId());
        if (acteurUOId.isEmpty())
            return false;

        return cheminVersRacine(uoCibleId).contains(acteurUOId.get());
    }

    /**
     * true si l'acteur est un ARCHIVISTE rattaché exactement à cette UO — jamais
     * ADMIN ni ADMIN_UO ici (voir aAutoriteSur pour ceux-là), et jamais une UO
     * descendante non plus : contrairement à ADMIN_UO, un ARCHIVISTE n'administre
     * que sa propre UO, pas de sous-arbre. Utilisé pour les types de documents
     * (TypeDocumentService), gestion désormais réservée aux ARCHIVISTE de leur
     * propre UO — ADMIN/ADMIN_UO n'y ont plus accès du tout.
     */
    public boolean estArchivisteDeUO(Long uoId, User acteur)
    {
        if (uoId == null || !isArchiviste(acteur))
        {
            return false;
        }
        return getUOActuelleId(acteur.getId()).map(uoId::equals).orElse(false);
    }

    /** Équivalent de getUOEntiteAvecAutorite, mais pour un ARCHIVISTE de sa propre UO
     *  (voir estArchivisteDeUO) — jamais ADMIN/ADMIN_UO. */
    public UniteOrganisationnelle getUOEntiteSiArchiviste(Long uoId, User currentUser)
    {
        if (!estArchivisteDeUO(uoId, currentUser))
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");
        }
        return uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));
    }

    /**
     * Tous les ADMIN_UO ayant autorité sur cette UO — leur propre UO est
     * cette UO elle-même ou un de ses ancêtres (même logique que aAutoriteSur,
     * mais dans l'autre sens : de la cible vers les responsables).
     * Utilisé pour résoudre les destinataires de notification (document
     * corrompu, dossier créé...). N'inclut PAS les ADMIN globaux — à ajouter
     * séparément si besoin (ils ne sont rattachés à aucune UO).
     */
    @Transactional
    public List<User> getAdminUOAvecAutoriteSur(Long uoId)
    {
        List<Long> chemin = cheminVersRacine(uoId);
        if (chemin.isEmpty())
        {
            return List.of();
        }

        return membreUORepository.findByUniteOrganisationnelleIdInAndActifTrue(chemin).stream()
            .map(MembreUniteOrganisationnelle::getUser)
            .filter(this::isAdminUO)
            .toList();
    }

    @Transactional
    public void changerUOUtilisateur(UUID userId, Long nouvelUoId, User demandePar)
    {
        User cible = userRepository.findById(userId)
            .orElseThrow(() -> new UserNotFoundException(userId));

        if (cible.getId().equals(demandePar.getId()))
            throw new AccessDeniedException("Vous ne pouvez pas changer votre propre UO");

        if (isAdmin(cible))
            throw new AccessDeniedException("Un ADMIN n'est pas rattaché à une UO");

        MembreUniteOrganisationnelle ancienneMembership = membreUORepository.findByUserIdAndActifTrue(userId)
            .orElseThrow(() -> new AccessDeniedException("Cet utilisateur n'appartient à aucune UO"));

        if (!aAutoriteSur(ancienneMembership.getUniteOrganisationnelle().getId(), demandePar))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur l'UO d'origine");
        if (!aAutoriteSur(nouvelUoId, demandePar))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur l'UO de destination");

        UniteOrganisationnelle nouvelleUO = uoRepository.findById(nouvelUoId)
            .orElseThrow(() -> new UONotFoundException(nouvelUoId));

        ancienneMembership.setActif(false);
        ancienneMembership.setDateRetrait(LocalDateTime.now());
        ancienneMembership.setRetirePar(demandePar);
        // flush() explicite indispensable ici : par défaut, Hibernate exécute
        // TOUS les INSERT en attente avant TOUS les UPDATE au moment du flush,
        // quel que soit l'ordre des save() dans le code. Sans ce flush, l'INSERT
        // de nouvelleMembership (plus bas) partirait avant que cet UPDATE ne
        // soit réellement appliqué en base, et l'index unique partiel
        // uk_membre_uo_user_actif (une seule ligne actif=true par user_id, voir
        // schema.sql) verrait momentanément deux lignes actives pour le même
        // utilisateur → violation de contrainte → 400 en conditions réelles.
        membreUORepository.saveAndFlush(ancienneMembership);

        MembreUniteOrganisationnelle nouvelleMembership = new MembreUniteOrganisationnelle();
        nouvelleMembership.setUser(cible);
        nouvelleMembership.setUniteOrganisationnelle(nouvelleUO);
        nouvelleMembership.setAjoutePar(demandePar);
        nouvelleMembership.setDateAjout(LocalDateTime.now());
        nouvelleMembership.setActif(true);
        membreUORepository.save(nouvelleMembership);

        auditLogService.log(demandePar, AuditAction.UO_MEMBRE_TRANSFERE, AuditCible.UNITE_ORGANISATIONNELLE,
            nouvelUoId.toString(), nouvelUoId,
            cible.getEmail() + " transféré vers l'UO " + nouvelleUO.getNom(), true,
            Map.of("uoOrigine", ancienneMembership.getUniteOrganisationnelle().getNom(),
                   "uoDestination", nouvelleUO.getNom()));

        // Une session déjà ouverte de l'utilisateur transféré (JWT encore valide) porte
        // potentiellement des droits/notifications liés à l'ancienne UO — on la force à se
        // reconnecter, comme pour un blocage de compte ou un changement de rôle. Le client
        // (SessionGuard) affiche d'abord un message dédié ("UO_CHANGEE", voir SecurityConfig)
        // le temps d'un court délai avant la déconnexion effective, plutôt qu'une coupure brutale.
        sessionInvalidationService.invalider(cible, made.archive.utilisateur.security.SessionInvalidationService.RAISON_UO_CHANGEE);
        auditLogService.log(demandePar, AuditAction.SESSION_INVALIDEE, AuditCible.UTILISATEUR,
            cible.getId().toString(), nouvelUoId,
            "Session invalidée suite au transfert d'UO de " + cible.getEmail(), true);
    }

    public boolean aUOActive(UUID userId)
    {
        return membreUORepository.existsByUserIdAndActifTrue(userId);
    }

    @Transactional
    public void retirerUOPourPromotion(UUID userId, User admin)
    {
        if (!isAdmin(admin))
            throw new AccessDeniedException("Seul un ADMIN peut promouvoir un utilisateur au rang ADMIN");

        membreUORepository.findByUserIdAndActifTrue(userId).ifPresent(membership -> {
            membership.setActif(false);
            membership.setDateRetrait(LocalDateTime.now());
            membership.setRetirePar(admin);
            membreUORepository.save(membership);
        });
    }

    @Transactional
    public List<User> getUtilisateursDeUO(Long uoId, User currentUser)
    {
        // Autorisé si : autorité admin classique (ADMIN, ou ADMIN_UO sur cette UO ou une
        // ancêtre — usage historique : gestion des membres depuis AdminUoDashboard), OU
        // c'est la propre UO actuelle de l'appelant — sans quoi un ARCHIVISTE ne pouvait jamais
        // lister ses propres collègues d'UO (ex. choix des membres d'un groupe de partage),
        // alors qu'aAutoriteSur ne reconnaît que ADMIN/ADMIN_UO comme "autorités".
        boolean estSaPropreUO = uoId.equals(getUOActuelleId(currentUser.getId()).orElse(null));
        if (!aAutoriteSur(uoId, currentUser) && !estSaPropreUO)
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");
        }

        uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));

        List<MembreUniteOrganisationnelle> memberships = membreUORepository.findByUniteOrganisationnelleId(uoId);

        // 1. Utilisateurs actifs dans cette UO
        List<User> actifs = memberships.stream()
            .filter(MembreUniteOrganisationnelle::getActif)
            .map(MembreUniteOrganisationnelle::getUser)
            .toList();

        // 2. Dernier retrait le plus récent par utilisateur
        Map<UUID, MembreUniteOrganisationnelle> dernierRetraitParUser = memberships.stream()
            .filter(m -> !m.getActif())
            .collect(Collectors.toMap(
                m -> m.getUser().getId(),
                m -> m,
                (a, b) -> {
                    if (a.getDateRetrait() == null) return b;
                    if (b.getDateRetrait() == null) return a;
                    return a.getDateRetrait().isAfter(b.getDateRetrait()) ? a : b;
                }
            ));

        // 3. Utilisateurs sans UO active — vérifié en UNE requête batch au lieu d'une par utilisateur
        List<UUID> candidatsIds = dernierRetraitParUser.values().stream()
            .map(m -> m.getUser().getId())
            .toList();

        Set<UUID> actifsAilleurs = candidatsIds.isEmpty()
            ? Set.of()
            : membreUORepository.findByUserIdInAndActifTrue(candidatsIds).stream()
                .map(m -> m.getUser().getId())
                .collect(Collectors.toSet());

        List<User> enAttente = dernierRetraitParUser.values().stream()
            .map(MembreUniteOrganisationnelle::getUser)
            .filter(u -> !actifsAilleurs.contains(u.getId()))
            .toList();

        // 4. Fusion
        List<User> resultat = new ArrayList<>(actifs);
        resultat.addAll(enAttente);
        return resultat;
    }

    /**
     * Utilisateurs "légitimes" comme membres d'un groupe d'accès (document ou
     * dossier privé) pour une UO donnée : ses membres actifs (voir
     * getUtilisateursDeUO ci-dessus), les ADMIN_UO ayant autorité sur cette UO
     * (elle-même ou un ancêtre — voir getAdminUOAvecAutoriteSur, même logique
     * que pour les destinataires de notification : un admin_uo d'une UO
     * parente a autorité sur les documents/dossiers de ses UO filles, donc un
     * candidat légitime, pas seulement les membres de l'UO exacte), plus tous
     * les ADMIN globaux — rattachés à aucune UO, mais légitimes sur tout
     * document/dossier par leur rôle. uoId nullable : un demandeur sans UO
     * active (cas d'un ADMIN global, voir changerUOUtilisateur) n'a alors que
     * les ADMIN comme candidats.
     *
     * Règle PARTAGÉE entre trois appelants : GroupeAccessService et
     * DossierService.getUtilisateursDisponibles* (APRÈS la création d'un
     * document/dossier, qui filtrent ensuite les déjà-membres) et
     * UserService.getCandidatsGroupeAccesPourUO (À LA création, avant
     * qu'aucun groupe n'existe encore, donc sans ce filtre) — un seul endroit
     * décide qui est "légitime", plutôt que trois copies de la même logique
     * pouvant diverger avec le temps.
     */
    @Transactional
    public List<User> getCandidatsGroupeAcces(Long uoId, User currentUser)
    {
        // Map plutôt que Set/List : dédoublonne par id si un même utilisateur
        // (ex. un ADMIN_UO admin ET membre de sa propre UO, ou un admin_uo
        // d'ancêtre déjà remonté par getAdminUOAvecAutoriteSur) apparaîtrait
        // plusieurs fois, tout en préservant un ordre stable.
        Map<UUID, User> candidats = new LinkedHashMap<>();

        if (uoId != null)
        {
            getUtilisateursDeUO(uoId, currentUser).forEach(u -> candidats.put(u.getId(), u));
            getAdminUOAvecAutoriteSur(uoId).forEach(u -> candidats.put(u.getId(), u));
        }

        userRepository.findByRoleName(Role_Name.ADMIN)
            .forEach(u -> candidats.put(u.getId(), u));

        return new ArrayList<>(candidats.values());
    }

    public boolean aAutoriteSurUtilisateur(UUID cibleUserId, User acteur)
    {
        if (isAdmin(acteur))
            return true;

        Optional<Long> uoCibleId = getUOActuelleId(cibleUserId);
        if (uoCibleId.isEmpty())
            return false;

        return aAutoriteSur(uoCibleId.get(), acteur);
    }

    // Types Documents

    public UniteOrganisationnelle getUOEntiteAvecAutorite(Long uoId, User currentUser)
    {
        if (!aAutoriteSur(uoId, currentUser))
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cette UO");

        return uoRepository.findById(uoId)
            .orElseThrow(() -> new UONotFoundException(uoId));
    }

    @Transactional
    public Map<UUID, UniteOrganisationnelleDto> getUOActuellesUsers(Collection<UUID> userIds)
    {
        if (userIds == null || userIds.isEmpty())
        {
            return Map.of();
        }

        List<MembreUniteOrganisationnelle> memberships = membreUORepository.findByUserIdInAndActifTrue(userIds);
        if (memberships.isEmpty())
        {
            return Map.of();
        }

        Map<Long, String> chemins = chargerCheminComplets(); // 1 seule requête pour tous

        return memberships.stream().collect(Collectors.toMap(
            m -> m.getUser().getId(),
            m -> toDto(m.getUniteOrganisationnelle(), chemins.get(m.getUniteOrganisationnelle().getId()))
        ));
    }

   
    /**
     * La requête elle-même est mise en cache par UOTreeCacheService (Redis) —
     * cette méthode reconstruit juste la map en mémoire à partir du résultat
     * (mis en cache ou frais), opération locale bon marché à chaque appel.
     */
    private Map<Long, List<Long>> chargerArbreEnfants()
    {
        Map<Long, List<Long>> enfantsParParent = new HashMap<>();
        for (made.archive.organisation.dto.UOParentIdPair p : uoTreeCacheService.chargerLiaisons())
        {
            if (p.parentId() != null)
            {
                enfantsParParent.computeIfAbsent(p.parentId(), k -> new ArrayList<>()).add(p.id());
            }
        }
        return enfantsParParent;
    }

    
    @Transactional
    public Set<UUID> getUtilisateursAutorisesIds(User acteur)
    {
        if (isAdmin(acteur))
        {
            return null; // signal : aucun filtrage nécessaire
        }

        if (!isAdminUO(acteur))
        {
            return Set.of();
        }

        Long racineId = getUOActuelleId(acteur.getId()).orElse(null);
        if (racineId == null)
        {
            return Set.of();
        }

        Map<Long, List<Long>> arbre = chargerArbreEnfants(); // 1 requête

        List<Long> sousArbre = new ArrayList<>();
        sousArbre.add(racineId);
        Deque<Long> aTraiter = new ArrayDeque<>();
        aTraiter.push(racineId);

        while (!aTraiter.isEmpty())
        {
            Long courant = aTraiter.pop();
            List<Long> enfants = arbre.getOrDefault(courant, List.of());
            sousArbre.addAll(enfants);
            enfants.forEach(aTraiter::push);
        }

        return membreUORepository.findByUniteOrganisationnelleIdInAndActifTrue(sousArbre).stream()
            .map(m -> m.getUser().getId())
            .collect(Collectors.toSet());
    }

    /**
     * Même sémantique de retour que {@link #getUtilisateursAutorisesIds} (null = ADMIN
     * global, aucun filtrage), mais renvoie les UO elles-mêmes (l'UO de l'acteur + tout
     * son sous-arbre) plutôt que les utilisateurs qui s'y trouvent. Utilisé pour scoper
     * la consultation du journal d'audit aux ADMIN_UO.
     */
    @Transactional
    public Set<Long> getUoIdsSousAutorite(User acteur)
    {
        if (isAdmin(acteur))
        {
            return null; // signal : aucun filtrage nécessaire
        }

        if (!isAdminUO(acteur))
        {
            return Set.of();
        }

        Long racineId = getUOActuelleId(acteur.getId()).orElse(null);
        if (racineId == null)
        {
            return Set.of();
        }

        return sousArbreDe(racineId);
    }

    /**
     * UO dont les DOCUMENTS sont visibles en lecture pour cet acteur — utilisé
     * par DocumentAccessService et DocumentSearchService pour scoper les
     * résultats de recherche/listage de documents.
     *
     * Diffère délibérément de {@link #getUoIdsSousAutorite} : celle-ci renvoie
     * un ensemble VIDE pour ARCHIVISTE/USER, ce qui est correct pour le journal
     * d'audit (ils n'y ont aucun accès), mais serait faux ici — un ARCHIVISTE ou un
     * USER doit voir les documents de sa PROPRE UO, jamais zéro. On renvoie donc
     * un singleton {leurUOId} pour eux, et le même sous-arbre {UO + descendantes}
     * que getUoIdsSousAutorite pour un ADMIN_UO.
     *
     * null = ADMIN global, aucun filtrage nécessaire (même convention que
     * getUoIdsSousAutorite / getUtilisateursAutorisesIds).
     */
    @Transactional
    public Set<Long> getUoIdsVisiblesPourLecture(User acteur)
    {
        if (isAdmin(acteur))
        {
            return null; // signal : aucun filtrage nécessaire
        }

        Long racineId = getUOActuelleId(acteur.getId()).orElse(null);
        if (racineId == null)
        {
            return Set.of();
        }

        if (!isAdminUO(acteur))
        {
            // ARCHIVISTE / USER : uniquement leur propre UO, jamais les UO enfants
            // (à la différence d'ADMIN_UO ci-dessous) — voir la règle établie
            // pour AdminUoDashboard/UOLectureController plus tôt dans ce dossier.
            return Set.of(racineId);
        }

        return sousArbreDe(racineId);
    }

    /**
     * Racine + tout son sous-arbre d'UO descendantes. Partagé par
     * getUoIdsSousAutorite() et getUoIdsVisiblesPourLecture().
     */
    private Set<Long> sousArbreDe(Long racineId)
    {
        Map<Long, List<Long>> arbre = chargerArbreEnfants();

        Set<Long> sousArbre = new HashSet<>();
        sousArbre.add(racineId);
        Deque<Long> aTraiter = new ArrayDeque<>();
        aTraiter.push(racineId);

        while (!aTraiter.isEmpty())
        {
            Long courant = aTraiter.pop();
            List<Long> enfants = arbre.getOrDefault(courant, List.of());
            sousArbre.addAll(enfants);
            enfants.forEach(aTraiter::push);
        }

        return sousArbre;
    }
}