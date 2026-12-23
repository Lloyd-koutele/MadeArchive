package made.archive.document.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.document.dto.GroupeMembresDto;
import made.archive.organisation.dto.UniteOrganisationnelleDto;
import made.archive.commun.exception.BusinessException;
import made.archive.audit.service.AuditLogService;
import made.archive.notification.service.NotificationService;
import made.archive.organisation.service.UniteOrganisationnelleService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.document.entite.Document;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.entite.GroupeAccess;
import made.archive.document.repository.GroupeAccessRepository;
import made.archive.notification.entite.NotificationType;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.document.entite.TypeAccess;
import made.archive.utilisateur.entite.User;
import made.archive.utilisateur.repository.UserRepository;
@Slf4j
@Service
@RequiredArgsConstructor
public class GroupeAccessService
{
    private final GroupeAccessRepository groupeAccessRepository;
    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final UniteOrganisationnelleService uniteOrganisationnelleService;
    private final NotificationService notificationService;

    /**
     * Liste tous les membres ayant accès au document, ouvert à N'IMPORTE QUEL
     * membre du groupe (pas seulement l'uploadeur — voir verifierMembre) : tout
     * membre a le droit de savoir qui d'autre a accès au document. La gestion
     * (ajout/retrait) est elle réservée aux membres qui sont AUSSI archivistes
     * (voir verifierPeutGererGroupe) — d'où peutGerer, qui dit au client s'il
     * doit afficher ces contrôles pour CE demandeur.
     */
    @Transactional(readOnly = true)
    public GroupeMembresDto getMembres(UUID documentId, UUID demandeurId)
    {
        Document document = getDocumentPrive(documentId);
        verifierMembre(document.getGroupe(), demandeurId);

        return GroupeMembresDto.builder()
            .membres(document.getGroupe().getMembres())
            .uploadeurId(document.getUploadedBy().getId())
            .peutGerer(peutGererGroupe(document.getGroupe(), demandeurId))
            .build();
    }

    /**
     * Ajoute un membre au groupe du document.
     * Réservé à un membre ayant AUSSI le rôle archiviste — pas à n'importe quel
     * membre du groupe (voir verifierPeutGererGroupe). L'uploadeur n'est plus
     * seul à pouvoir gérer : ça évite qu'un groupe se retrouve figé si
     * l'uploadeur quitte l'unité organisationnelle (voir Javadoc de la classe).
     */
    @Transactional
    public void ajouterMembre(UUID documentId, UUID demandeurId, UUID nouveauMembreId)
    {
        Document document = getDocumentPrive(documentId);
        GroupeAccess groupe = document.getGroupe();
        verifierPeutGererGroupe(groupe, demandeurId);

        // Vérifier que le nouveau membre existe
        User nouveauMembre = userRepository.findById(nouveauMembreId)
            .orElseThrow(() -> new BusinessException(
                "Utilisateur introuvable : " + nouveauMembreId));

        // Vérifier qu'il n'est pas déjà membre
        boolean dejaPresent = groupe.getMembres().stream()
            .anyMatch(m -> m.getId().equals(nouveauMembreId));
        if (dejaPresent)
        {
            throw new BusinessException(
                "Cet utilisateur est déjà membre du groupe");
        }

        groupe.getMembres().add(nouveauMembre);
        groupeAccessRepository.save(groupe);
        log.info("[Groupe] Membre {} ajouté au groupe {} par {}",
                 nouveauMembreId, groupe.getId(), demandeurId);

        auditLogService.log(userRepository.findById(demandeurId).orElse(null),
            AuditAction.GROUPE_MEMBRE_AJOUTE, AuditCible.DOCUMENT, documentId.toString(),
            document.getUniteOrganisationnelle() != null ? document.getUniteOrganisationnelle().getId() : null,
            nouveauMembre.getEmail() + " ajouté au groupe d'accès du document \"" + document.getTitre() + "\"",
            true);

        // Notifie le NOUVEAU membre lui-même — il vient de gagner accès à un
        // document privé, il doit le savoir sans avoir à le découvrir par
        // hasard en tombant dessus dans "Documents accessibles".
        notificationService.notifier(List.of(nouveauMembre), NotificationType.GROUPE_MEMBRE_AJOUTE,
            "Vous avez été ajouté au groupe d'accès du document \"" + document.getTitre() + "\"");
    }

    /**
     * Retire un membre du groupe du document.
     * Réservé à un membre ayant AUSSI le rôle archiviste (voir verifierPeutGererGroupe).
     * L'uploadeur lui-même ne peut jamais être retiré — il reste TOUJOURS
     * membre de son propre groupe, quel que soit qui gère le groupe.
     *
     * Conséquence : le groupe ne peut plus jamais devenir vide par cette voie
     * (l'uploadeur y est ajouté dès la création — voir DocumentUploadeService —
     * et ne peut plus en être retiré). Le document ne repasse donc plus
     * automatiquement en PUBLIC par simple retrait de membres.
     */
    @Transactional
    public void retirerMembre(UUID documentId, UUID demandeurId, UUID membreARetirerID)
    {
        Document document = getDocumentPrive(documentId);
        GroupeAccess groupe = document.getGroupe();
        verifierPeutGererGroupe(groupe, demandeurId);

        if (membreARetirerID.equals(document.getUploadedBy().getId()))
        {
            throw new BusinessException(
                "L'archiviste ayant archivé ce document ne peut pas être retiré de son groupe d'accès");
        }

        // Vérifier que le membre à retirer est bien dans le groupe — récupéré
        // ici (pas juste son email) : nécessaire pour le notifier de son
        // retrait juste en dessous, une fois réellement retiré.
        User membreRetire = groupe.getMembres().stream()
            .filter(m -> m.getId().equals(membreARetirerID))
            .findFirst()
            .orElseThrow(() -> new BusinessException(
                "Cet utilisateur n'est pas membre du groupe"));

        groupe.getMembres().removeIf(m -> m.getId().equals(membreARetirerID));
        groupeAccessRepository.save(groupe);

        Long uoContexte = document.getUniteOrganisationnelle() != null
            ? document.getUniteOrganisationnelle().getId() : null;
        User acteur = userRepository.findById(demandeurId).orElse(null);

        log.info("[Groupe] Membre {} retiré du groupe {} par {}",
                 membreARetirerID, groupe.getId(), demandeurId);

        auditLogService.log(acteur, AuditAction.GROUPE_MEMBRE_RETIRE, AuditCible.DOCUMENT,
            documentId.toString(), uoContexte,
            membreRetire.getEmail() + " retiré du groupe d'accès de \"" + document.getTitre() + "\"",
            true);

        // Notifie le membre RETIRÉ lui-même — il perd l'accès à ce document
        // privé à partir de maintenant, il doit en être informé plutôt que de
        // le découvrir en le cherchant en vain plus tard.
        notificationService.notifier(List.of(membreRetire), NotificationType.GROUPE_MEMBRE_RETIRE,
            "Vous avez été retiré du groupe d'accès du document \"" + document.getTitre() + "\"");
    }

    /**
     * Liste les utilisateurs proposables comme membres du groupe d'accès d'un
     * document privé : les collègues de la PROPRE UO du demandeur (jamais de
     * toute la plateforme — cohérent avec le périmètre par UO appliqué partout
     * ailleurs), plus tous les ADMIN globaux (rattachés à aucune UO, mais
     * légitimes sur tout document par leur rôle) — règle déléguée à
     * UniteOrganisationnelleService.getCandidatsGroupeAcces, PARTAGÉE avec
     * DossierService.getUtilisateursDisponiblesDossier (même règle, un dossier
     * plutôt qu'un document) et UserService.getCandidatsGroupeAccesPourUO
     * (même règle, À LA CRÉATION plutôt qu'après coup). Ne renvoie jamais
     * ceux déjà membres.
     *
     * Avant ce correctif : userRepository.findAll() exposait l'annuaire complet
     * de la plateforme (toutes UO confondues) à n'importe quel archiviste.
     */
    @Transactional(readOnly = true)
    public List<User> getUtilisateursDisponibles(UUID documentId, UUID demandeurId)
    {
        Document document = getDocumentPrive(documentId);
        verifierPeutGererGroupe(document.getGroupe(), demandeurId);

        List<UUID> membresIds = document.getGroupe().getMembres().stream()
            .map(User::getId)
            .toList();

        User demandeur = userRepository.findById(demandeurId)
            .orElseThrow(() -> new BusinessException("Utilisateur introuvable : " + demandeurId));

        // Propre UO du demandeur — un ADMIN global n'a aucune UO active (voir
        // UniteOrganisationnelleService.changerUOUtilisateur), auquel cas
        // getCandidatsGroupeAcces(null, ...) ne lui propose que les ADMIN.
        Optional<UniteOrganisationnelleDto> uoActuelle =
            uniteOrganisationnelleService.getUOActuelleUser(demandeurId);
        Long uoId = uoActuelle.map(UniteOrganisationnelleDto::getId).orElse(null);

        List<User> candidats = uniteOrganisationnelleService.getCandidatsGroupeAcces(uoId, demandeur);

        return candidats.stream()
            .filter(u -> !membresIds.contains(u.getId()))
            .toList();
    }

    // -------------------------------------------------------------------------
    // Méthodes privées
    // -------------------------------------------------------------------------

    private Document getDocumentPrive(UUID documentId)
    {
        Document document = documentRepository.findById(documentId)
            .orElseThrow(() -> new BusinessException(
                "Document introuvable : " + documentId));

        if (document.getAccess() != TypeAccess.PRIVE || document.getGroupe() == null)
        {
            throw new BusinessException(
                "Ce document n'est pas un document privé");
        }

        return document;
    }

    private void verifierMembre(GroupeAccess groupe, UUID userId)
    {
        boolean estMembre = groupe.getMembres().stream()
            .anyMatch(m -> m.getId().equals(userId));
        if (!estMembre)
        {
            throw new BusinessException(
                "Accès refusé : vous n'êtes pas membre de ce groupe");
        }
    }

    /**
     * Gestion du groupe (ajout/retrait de membres) réservée à un membre ayant
     * AUSSI le rôle archiviste — pas à n'importe quel membre du groupe (voir
     * getMembres/verifierMembre pour la simple consultation, ouverte à tous).
     * Évite qu'un groupe se retrouve définitivement figé si l'uploadeur quitte
     * l'unité organisationnelle : les autres membres-archivistes peuvent prendre
     * le relais.
     */
    private boolean peutGererGroupe(GroupeAccess groupe, UUID userId)
    {
        boolean estMembre = groupe.getMembres().stream().anyMatch(m -> m.getId().equals(userId));
        if (!estMembre)
        {
            return false;
        }
        return userRepository.findById(userId)
            .map(u -> u.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ARCHIVISTE))
            .orElse(false);
    }

    private void verifierPeutGererGroupe(GroupeAccess groupe, UUID demandeurId)
    {
        if (!peutGererGroupe(groupe, demandeurId))
        {
            throw new BusinessException(
                "Seul un membre de ce groupe ayant le rôle archiviste peut le gérer");
        }
    }
}