package made.archive.utilisateur.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import made.archive.organisation.dto.UniteOrganisationnelleDto;
import made.archive.utilisateur.dto.UserDto;
import made.archive.utilisateur.dto.UserResponseDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.cryptographie.entite.PkiKeyStatus;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.utilisateur.exception.EmailDejaUtiliseException;
import made.archive.utilisateur.entite.UserActiveToken;
import made.archive.utilisateur.repository.RoleRepository;
import made.archive.utilisateur.repository.UserActiveTokenRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.cryptographie.service.HsmKeyStoreService;
import made.archive.cryptographie.service.PkiService;
import made.archive.audit.service.AuditLogService;
import made.archive.organisation.service.UniteOrganisationnelleService;

@Service
@lombok.extern.slf4j.Slf4j
public class UserService
{
    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private UniteOrganisationnelleService uniteOrganisationnelleService;

    @Autowired
    private PkiService pkiService;

    @Autowired
    private HsmKeyStoreService hsmKeyStoreService;

    @Autowired
    private made.archive.cryptographie.service.AutoriteCertificationService autoriteCertification;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private UserActiveTokenRepository activeTokenRepository;

    @Autowired
    private made.archive.utilisateur.security.AuthCacheService authCacheService;

    @Autowired
    private made.archive.utilisateur.security.SessionInvalidationService sessionInvalidationService;

    @Autowired
    private made.archive.organisation.repository.MembreUORepository membreUORepository;

    @Autowired
    private made.archive.audit.repository.JournalAuditRepository journalAuditRepository;

    @Autowired
    private made.archive.utilisateur.service.LoginAttemptService loginAttemptService;

    /** UO actuelle de l'utilisateur, pour le contexte du journal d'audit (null si aucune / ADMIN). */
    private Long uoDe(UUID userId)
    {
        return uniteOrganisationnelleService.getUOActuelleUser(userId)
            .map(UniteOrganisationnelleDto::getId)
            .orElse(null);
    }

    /**
     * Invalide la session déjà ouverte d'un utilisateur — appelée aux 3 seuls
     * endroits où sessionInvalidatedAt change (blocage, changement de rôle,
     * changement de mot de passe). L'éviction du cache Redis (voir
     * AuthCacheService) est centralisée ici plutôt que dupliquée à chaque site
     * d'appel : ça garantit qu'aucun futur appelant de setSessionInvalidatedAt
     * n'oublie d'évincer, tant qu'il passe par cette méthode.
     */
    private void expirerTokenActif(User user)
    {
        activeTokenRepository.findByUser(user).ifPresent(uat -> {
            uat.setExpiresAt(Instant.now());
            activeTokenRepository.save(uat);
        });
        authCacheService.evict(user.getEmail());
    }

    private List<UserResponseDto> convertUsersToDto(List<User> users)
    {
        if (users.isEmpty())
        {
            return List.of();
        }

        List<UUID> ids = users.stream().map(User::getId).toList();
        Map<UUID, UniteOrganisationnelleDto> uoParUser = uniteOrganisationnelleService.getUOActuellesUsers(ids);

        return users.stream().map(u -> {
            UniteOrganisationnelleDto uo = uoParUser.get(u.getId());
            return new UserResponseDto(
                u.getId(),
                u.getNom(),
                u.getPrenom(),
                u.getEmail(),
                u.getTelephone(),
                u.isActif(),
                u.getRoles(),
                uo != null ? uo.getId() : null,
                uo != null ? uo.getNom() : null,
                u.getSupprimeLe(),
                u.getSuppressionPrevueLe()
            );
        }).toList();
    }

    private UserDto convertToDtoWithoutPassword(User entity)
    {
        UserDto dto = new UserDto();
        dto.setNom(entity.getNom());
        dto.setPrenom(entity.getPrenom());
        dto.setEmail(entity.getEmail());
        dto.setTelephone(entity.getTelephone());
        dto.setRoles(entity.getRoles());
        dto.setPassword(null);
        return dto;
    }

    @Transactional(readOnly = true)
    public List<UserResponseDto> getAllUsers(User currentUser)
    {
        // Le compte technique « Système MadeArchive » n'est pas un utilisateur : jamais listé.
        List<User> tous = userRepository.findAll().stream()
            .filter(u -> !UtilisateurSystemeService.EMAIL.equals(u.getEmail()))
            .toList();

        if (isAdmin(currentUser))
        {
            return convertUsersToDto(tous);
        }

        // null = admin (cas géré au-dessus), sinon Set des IDs autorisés (peut être vide)
        Set<UUID> autorises = uniteOrganisationnelleService.getUtilisateursAutorisesIds(currentUser);

        List<User> filtres = tous.stream()
            .filter(u -> autorises.contains(u.getId()))
            .toList();

        return convertUsersToDto(filtres);
    }

    @Transactional(readOnly = true)
    public List<UserResponseDto> getUsersByUO(Long uoId, User currentUser)
    {
        if (uoId == null)
        {
            throw new BusinessException("L'UO est obligatoire");
        }
        List<User> users = uniteOrganisationnelleService.getUtilisateursDeUO(uoId, currentUser);
        return convertUsersToDto(users);
    }

    /**
     * Utilisateurs proposables comme membres d'un groupe d'accès (document ou
     * dossier privé) À LA CRÉATION — avant qu'aucun document/dossier/groupe
     * n'existe encore, donc sans "déjà membre" à exclure (contrairement à
     * GroupeAccessService/DossierService.getUtilisateursDisponibles*, qui
     * appliquent la même règle APRÈS coup, une fois le groupe créé). Voir
     * UniteOrganisationnelleService.getCandidatsGroupeAcces pour la règle
     * elle-même (collègues de l'UO + tous les ADMIN globaux), partagée entre
     * les trois appelants.
     */
    @Transactional(readOnly = true)
    public List<UserResponseDto> getCandidatsGroupeAccesPourUO(Long uoId, User currentUser)
    {
        if (uoId == null)
        {
            throw new BusinessException("L'UO est obligatoire");
        }
        List<User> candidats = uniteOrganisationnelleService.getCandidatsGroupeAcces(uoId, currentUser);
        return convertUsersToDto(candidats);
    }

    @Transactional(readOnly = true)
    public List<UserResponseDto> getUsersByRole(Role_Name roleName)
    {
        if (roleName == null)
        {
            throw new BusinessException("Le rôle est obligatoire");
        }

        Role role = roleRepository.findByName(roleName)
            .orElseThrow(() -> new BusinessException("Rôle introuvable : " + roleName));

        List<User> users = userRepository.findByRoles(role);
        return convertUsersToDto(users);
    }

    @Transactional(readOnly = true)
    public List<User> getUsersByStatus(boolean actif)
    {
        return userRepository.findByActif(actif);
    }

    @Transactional(readOnly = true)
    public Optional<UserResponseDto> getUserById(UUID id)
    {
        if (id == null) {
            throw new BusinessException("L'ID est obligatoire");
        }
        return userRepository.findById(id).map(u -> convertUsersToDto(List.of(u)).get(0));
    }

    @Transactional(readOnly = true)
    public Optional<UserResponseDto> getMe(UUID userId)
    {
        if (userId == null) {
            throw new BusinessException("L'ID est obligatoire");
        }
        return userRepository.findById(userId).map(u -> convertUsersToDto(List.of(u)).get(0));
    }

    @Transactional(readOnly = true)
    public Optional<UserResponseDto> getUserByEmail(String email)
    {
        if (!StringUtils.hasText(email)) {
            throw new BusinessException("L'email est obligatoire");
        }
        return userRepository.findByEmail(email).map(u -> convertUsersToDto(List.of(u)).get(0));
    }

    @Transactional
    public User updateUserStatus(UUID id, UserDto dto, User currentUser)
    {
        if (dto == null || id == null || currentUser == null)
        {
            throw new BusinessException("Les données de mise à jour sont invalides");
        }

        if (currentUser.getId().equals(id))
        {
            throw new BusinessException("Vous ne pouvez pas mettre à jour votre propre statut");
        }
        User user = userRepository.findById(id)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + id));

        if (user.getSupprimeLe() != null)
        {
            throw new BusinessException("Ce compte a été supprimé, son statut ne peut plus être modifié");
        }
        if (user.getSuppressionPrevueLe() != null)
        {
            throw new BusinessException(
                "Une suppression est en attente pour ce compte — annulez-la d'abord pour modifier son statut");
        }

        if (!uniteOrganisationnelleService.aAutoriteSurUtilisateur(id, currentUser))
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cet utilisateur");
        }

        boolean etaitActif = Boolean.TRUE.equals(user.isActif());
        user.setActif(dto.isActif());

        Long uoCible = uoDe(id);

        // Blocage d'un compte jusque-là actif : toute session déjà ouverte (JWT valide en
        // main de l'utilisateur) doit être invalidée immédiatement, sans attendre son expiration.
        if (etaitActif && !dto.isActif())
        {
            user.setSessionInvalidatedAt(Instant.now());
            expirerTokenActif(user);
            auditLogService.log(currentUser, AuditAction.UTILISATEUR_BLOQUE, AuditCible.UTILISATEUR,
                id.toString(), uoCible, "Blocage du compte " + user.getEmail(), true);
            auditLogService.log(currentUser, AuditAction.SESSION_INVALIDEE, AuditCible.UTILISATEUR,
                id.toString(), uoCible, "Session invalidée suite au blocage du compte " + user.getEmail(), true);
        }
        else if (!etaitActif && dto.isActif())
        {
            auditLogService.log(currentUser, AuditAction.UTILISATEUR_REACTIVE, AuditCible.UTILISATEUR,
                id.toString(), uoCible, "Réactivation du compte " + user.getEmail(), true);
        }

        return userRepository.save(user);
    }

    /** Délai de grâce avant qu'une suppression demandée ne devienne exécutable —
     *  voir User.suppressionPrevueLe. Raison de sécurité explicite : laisser le
     *  temps à un autre ADMIN de repérer et annuler une suppression demandée par
     *  un compte ADMIN malveillant ou compromis, avant qu'elle ne devienne
     *  irréversible. */
    private static final long DELAI_GRACE_SUPPRESSION_JOURS = 2;

    /**
     * DEMANDE de suppression d'un compte.
     *
     * Compte n'ayant JAMAIS servi (aucun LOGIN_REUSSI au journal) : suppression
     * AUTOMATIQUE et IMMÉDIATE — pas de délai de grâce. Un compte jamais utilisé
     * ne porte aucune identité ni donnée à protéger contre un ADMIN malveillant
     * (voir la Javadoc de DELAI_GRACE_SUPPRESSION_JOURS, dont la raison d'être ne
     * s'applique qu'aux comptes déjà connectés) — le retarder n'apporterait
     * aucune sécurité supplémentaire, seulement de la friction.
     *
     * Compte ayant déjà servi : n'exécute rien d'irréversible tout de suite.
     * Bloque le compte immédiatement (actif=false, session invalidée — même
     * effet immédiat qu'un blocage classique, entièrement réversible via
     * annulerSuppression), et programme l'exécution réelle (logique, voir
     * executerSuppressionsEnAttente) après DELAI_GRACE_SUPPRESSION_JOURS.
     *
     * Autorité (les deux cas) : un ADMIN_UO ne peut jamais viser un ADMIN
     * global (blocage absolu), mais PEUT viser un autre ADMIN_UO — comme
     * n'importe quelle autre cible, scopé par autorité (sa UO ou une UO
     * descendante, voir aAutoriteSurUtilisateur), pas un blocage inconditionnel.
     * Un ADMIN global peut tout, sauf se supprimer lui-même (personne ne peut
     * se supprimer soi-même, quel que soit son rôle — vérifié plus haut) et
     * sauf supprimer le dernier ADMIN du système (sans quoi plus personne ne
     * pourrait administrer l'application) — cette dernière garde ne concerne
     * QUE le rôle ADMIN global, jamais le nombre d'ADMIN_UO d'une UO.
     *
     * @return true si la suppression a été exécutée immédiatement (jamais
     *         connecté), false si elle a seulement été programmée.
     */
    @Transactional
    public boolean demanderSuppression(UUID id, User currentUser)
    {
        if (id == null || currentUser == null)
        {
            throw new BusinessException("Les données sont invalides");
        }
        if (currentUser.getId().equals(id))
        {
            throw new BusinessException("Vous ne pouvez pas supprimer votre propre compte");
        }

        User cible = userRepository.findById(id)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + id));

        if (cible.getSupprimeLe() != null)
        {
            throw new BusinessException("Ce compte est déjà supprimé");
        }
        if (cible.getSuppressionPrevueLe() != null)
        {
            throw new BusinessException("Une suppression est déjà en attente pour ce compte");
        }

        boolean cibleEstAdmin = cible.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);
        boolean acteurEstAdmin = currentUser.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);

        if (!acteurEstAdmin)
        {
            // ADMIN_UO : jamais sur un ADMIN global — blocage absolu, quelle
            // que soit l'UO. Un ADMIN_UO ciblant un AUTRE ADMIN_UO (ou un
            // simple ARCHIVISTE/USER) n'est PAS bloqué ici — juste scopé par
            // autorité juste en dessous, comme toute autre cible.
            if (cibleEstAdmin)
            {
                throw new AccessDeniedException("Vous n'avez pas l'autorité pour supprimer ce compte");
            }
            if (!uniteOrganisationnelleService.aAutoriteSurUtilisateur(id, currentUser))
            {
                throw new AccessDeniedException("Vous n'avez pas l'autorité sur cet utilisateur");
            }
        }

        // Dernier ADMIN du système : jamais, quel que soit son statut (actif ou
        // bloqué) — sinon plus personne ne pourrait ni administrer l'application
        // ni annuler la suppression d'un autre compte.
        if (cibleEstAdmin && userRepository.findByRoleName(Role_Name.ADMIN).size() <= 1)
        {
            throw new BusinessException("Impossible de supprimer le dernier administrateur du système");
        }

        Long uoCible = uoDe(id);
        boolean dejaConnecte = journalAuditRepository.existsByActeurIdAndAction(id, AuditAction.LOGIN_REUSSI);

        if (!dejaConnecte)
        {
            // Automatique et immédiat : voir Javadoc de la méthode. La seule ligne
            // qui peut référencer ce compte à ce stade est son adhésion UO — créée
            // à la création du compte par l'admin (pas une action de la cible
            // elle-même, voir createUser) — on la retire d'abord pour ne pas
            // violer la contrainte de clé étrangère. Si un document/dossier/export
            // existe malgré tout (ne devrait jamais arriver sans connexion
            // préalable), le DELETE échoue sur une violation de contrainte plutôt
            // que de risquer une perte silencieuse de données réelles.
            String emailCible = cible.getEmail();
            String aliasCle = cible.getPkiKeyAlias();
            membreUORepository.deleteAll(membreUORepository.findByUserId(id));
            userRepository.delete(cible);
            // Jamais connecté = aucun document signé : la paire de clés (clé privée et certificat) est supprimée du
            // SoftHSM avec le compte. Un échec du jeton annule toute la suppression (transaction).
            boolean cleSupprimee = hsmKeyStoreService.supprimerCle(aliasCle);
            auditLogService.log(currentUser, AuditAction.UTILISATEUR_SUPPRIME, AuditCible.UTILISATEUR,
                id.toString(), uoCible, "Suppression définitive et automatique (compte jamais utilisé) de "
                    + emailCible + (cleSupprimee ? " — clé de signature supprimée du SoftHSM" : ""), true);
            return true;
        }

        LocalDate prevueLe = LocalDate.now().plusDays(DELAI_GRACE_SUPPRESSION_JOURS);
        cible.setSuppressionPrevueLe(prevueLe);
        cible.setActif(false);
        userRepository.save(cible);

        sessionInvalidationService.invalider(cible, made.archive.utilisateur.security.SessionInvalidationService.RAISON_COMPTE_SUPPRIME);

        auditLogService.log(currentUser, AuditAction.UTILISATEUR_SUPPRESSION_DEMANDEE, AuditCible.UTILISATEUR,
            id.toString(), uoCible,
            "Suppression demandée pour " + cible.getEmail() + " — exécution prévue le " + prevueLe
                + " sauf annulation d'ici là", true);
        return false;
    }

    /**
     * Annule une suppression en attente (voir demanderSuppression) — le compte
     * n'a encore rien perdu d'irréversible, la seule chose à défaire est le
     * blocage. Même modèle d'autorité que demanderSuppression (les deux cas) :
     * un ADMIN_UO ne peut jamais viser un ADMIN global (blocage absolu), mais
     * PEUT viser un autre ADMIN_UO — comme n'importe quelle autre cible, scopé
     * par autorité (sa UO ou une UO descendante, voir aAutoriteSurUtilisateur),
     * pas un blocage inconditionnel. C'est précisément ce qui permet à un AUTRE
     * administrateur (global, ou ADMIN_UO ayant autorité) de contrer une
     * suppression demandée par un compte malveillant ou compromis avant
     * qu'elle ne s'exécute.
     */
    @Transactional
    public void annulerSuppression(UUID id, User currentUser)
    {
        if (id == null || currentUser == null)
        {
            throw new BusinessException("Les données sont invalides");
        }

        User cible = userRepository.findById(id)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + id));

        if (cible.getSuppressionPrevueLe() == null)
        {
            throw new BusinessException("Aucune suppression en attente pour ce compte");
        }

        boolean cibleEstAdmin = cible.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);
        boolean acteurEstAdmin = currentUser.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);

        if (!acteurEstAdmin)
        {
            // ADMIN_UO : jamais sur un ADMIN global — blocage absolu, quelle
            // que soit la UO. Un ADMIN_UO ciblant un AUTRE ADMIN_UO (ou un
            // simple ARCHIVISTE/USER) n'est PAS bloqué ici — juste scopé par
            // autorité juste en dessous, comme toute autre cible.
            if (cibleEstAdmin)
            {
                throw new AccessDeniedException("Vous n'avez pas l'autorité pour annuler cette suppression");
            }
            if (!uniteOrganisationnelleService.aAutoriteSurUtilisateur(id, currentUser))
            {
                throw new AccessDeniedException("Vous n'avez pas l'autorité sur cet utilisateur");
            }
        }

        cible.setSuppressionPrevueLe(null);
        cible.setActif(true);
        userRepository.save(cible);

        auditLogService.log(currentUser, AuditAction.UTILISATEUR_SUPPRESSION_ANNULEE, AuditCible.UTILISATEUR,
            id.toString(), uoDe(id), "Suppression annulée pour " + cible.getEmail(), true);
    }

    /**
     * Exécute réellement les suppressions dont le délai de grâce est écoulé — voir
     * UserSuppressionCleanupScheduler (une fois par jour, même rythme que la purge
     * de la corbeille documentaire).
     *
     * Ne devrait normalement voir passer QUE des comptes déjà connectés : un
     * compte jamais connecté est supprimé automatiquement et immédiatement par
     * demanderSuppression, sans jamais transiter par suppressionPrevueLe (voir sa
     * Javadoc) — donc sans jamais atteindre ce scheduler. Le cas "jamais connecté"
     * ci-dessous reste néanmoins traité par sécurité (défensif, pas le chemin
     * attendu) plutôt que de supposer cet invariant sans filet.
     */
    @Transactional
    public void executerSuppressionsEnAttente()
    {
        List<User> aSupprimer = userRepository.findBySuppressionPrevueLeLessThanEqualAndSupprimeLeIsNull(LocalDate.now());

        for (User cible : aSupprimer)
        {
            UUID id = cible.getId();
            Long uoCible = uoDe(id);
            boolean dejaConnecte = journalAuditRepository.existsByActeurIdAndAction(id, AuditAction.LOGIN_REUSSI);
            String emailCible = cible.getEmail();

            if (!dejaConnecte)
            {
                // Cas défensif — voir Javadoc de la méthode : ne devrait normalement
                // jamais se produire. Même traitement que le chemin immédiat de
                // demanderSuppression : retirer l'adhésion UO avant le DELETE pour
                // ne pas violer la contrainte de clé étrangère.
                String aliasCle = cible.getPkiKeyAlias();
                membreUORepository.deleteAll(membreUORepository.findByUserId(id));
                userRepository.delete(cible);
                boolean cleSupprimee = hsmKeyStoreService.supprimerCle(aliasCle);
                auditLogService.log(null, AuditAction.UTILISATEUR_SUPPRIME, AuditCible.UTILISATEUR,
                    id.toString(), uoCible, "Suppression définitive (compte jamais utilisé) de " + emailCible
                        + " — délai de grâce écoulé" + (cleSupprimee ? ", clé de signature supprimée du SoftHSM" : ""), true);
                continue;
            }

            boolean clePriveeDetruite = false;
            if (cible.getPkiKeyStatus() == PkiKeyStatus.ACTIVE)
            {
                // Clé privée détruite dans le SoftHSM, certificat (clé publique) conservé pour vérifier les signatures des
                // documents déjà archivés. Si le jeton est indisponible, ce compte reste en attente et sera repris à la
                // prochaine exécution : une clé ne doit jamais rester utilisable sur un compte déclaré supprimé.
                try
                {
                    clePriveeDetruite = hsmKeyStoreService.revoquerCle(cible.getPkiKeyAlias());
                }
                catch (BusinessException e)
                {
                    log.error("Révocation de la clé du compte {} impossible, suppression reportée : {}", emailCible, e.getMessage());
                    continue;
                }
                cible.setPkiKeyStatus(PkiKeyStatus.REVOKED);
            }

            // Responsable d'unité (ou suppléant) : sa clé personnelle est détruite, son certificat révoqué. Les documents
            // qu'il a signés restent vérifiables : la signature est antérieure à la révocation.
            try
            {
                autoriteCertification.revoquer(id);
            }
            catch (BusinessException e)
            {
                log.error("Révocation du certificat de signature du compte {} impossible, suppression reportée : {}", emailCible, e.getMessage());
                continue;
            }

            // Suppression logique : le compte a déjà servi. On coupe tout ce qui
            // permettrait de s'en servir à nouveau, mais on garde nom/prénom/email/id
            // intacts — ils restent affichés sur les documents/dossiers/exports déjà
            // réalisés par ce compte, et dans le journal d'audit (voir la Javadoc de
            // JournalAudit : un snapshot texte y survit de toute façon, mais l'attente
            // ici est de garder aussi l'affichage "live" — ex. sur un document).
            membreUORepository.findByUserIdAndActifTrue(id).ifPresent(m -> {
                m.setActif(false);
                m.setDateRetrait(LocalDateTime.now());
                membreUORepository.save(m);
            });

            cible.setActif(false);
            cible.setPassword(passwordEncoder.encode(UUID.randomUUID().toString()));
            cible.setSuppressionPrevueLe(null);
            cible.setSupprimeLe(Instant.now());
            userRepository.save(cible);

            auditLogService.log(null, AuditAction.UTILISATEUR_SUPPRIME, AuditCible.UTILISATEUR,
                id.toString(), uoCible,
                "Suppression logique de " + emailCible
                    + " (mot de passe invalidé, clé de signature révoquée si active"
                    + (clePriveeDetruite ? " : clé privée détruite dans le SoftHSM, clé publique conservée" : "")
                    + ") — délai de grâce écoulé", true);
        }
    }

    @Transactional(readOnly = true)
    public boolean isUserActive(UUID userId)
    {
        if (userId == null) {
            throw new BusinessException("L'ID est obligatoire");
        }
        return userRepository.findById(userId)
            .map(User::isActif)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + userId));
    }

    // ----------- CREATE -----------

    @Transactional
    public UserDto createUser(UserDto dto, List<Long> uoIds, User createPar)
    {
        if (userRepository.findByEmail(dto.getEmail()).isPresent())
        {
            throw new EmailDejaUtiliseException(dto.getEmail());
        }

        if (dto.getPassword() == null || dto.getPassword().isBlank())
        {
            throw new BusinessException("Le mot de passe est obligatoire");
        }

        if (userRepository.findByTelephone(dto.getTelephone()).isPresent())
        {
            throw new BusinessException("Le numéro de téléphone est déjà utilisé");
        }

        Set<Role> rolesAttribues = new HashSet<>();
        for (Role roleDto : dto.getRoles())
        {
            Role roleExistant = roleRepository.findByName(roleDto.getName())
                .orElseThrow(() -> new BusinessException("Le rôle " + roleDto.getName() + " n'existe pas"));
            rolesAttribues.add(roleExistant);
        }

        boolean estAdmin = rolesAttribues.stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);

        if (estAdmin && !isAdmin(createPar))
        {
            throw new AccessDeniedException("Seul un ADMIN peut attribuer le rôle ADMIN");
        }

        if (estAdmin)
        {
            if (uoIds != null && !uoIds.isEmpty())
            {
                throw new BusinessException("Un ADMIN ne doit pas être rattaché à une unité organisationnelle");
            }
        }
        else
        {
            if (uoIds == null || uoIds.isEmpty())
            {
                throw new BusinessException("Une unité organisationnelle est obligatoire pour ce rôle");
            }
            if (uoIds.size() > 1)
            {
                throw new BusinessException("Un utilisateur ne peut appartenir qu'à une seule unité organisationnelle");
            }
        }

        User user = new User();
        user.setNom(dto.getNom());
        user.setPrenom(dto.getPrenom());
        user.setEmail(dto.getEmail());
        user.setPassword(passwordEncoder.encode(dto.getPassword()));
        user.setTelephone(dto.getTelephone());
        user.setRoles(rolesAttribues);

        User saved = userRepository.save(user);
        User executant = (createPar != null) ? createPar : saved;

        if (!estAdmin)
        {
            uniteOrganisationnelleService.ajouterMembre(uoIds.get(0), saved.getId(), executant);
        }

        boolean estArchiviste = rolesAttribues.stream().anyMatch(r -> r.getName() == Role_Name.ARCHIVISTE);
        if (estArchiviste)
        {
            provisionnerClePki(saved);
        }

        auditLogService.log(createPar, AuditAction.UTILISATEUR_CREE, AuditCible.UTILISATEUR,
            saved.getId().toString(), estAdmin ? null : uoIds.get(0),
            "Création de l'utilisateur " + saved.getEmail()
                + " (rôles : " + roleNamesToString(rolesAttribues) + ")",
            true);

        dto.setPassword(null);
        return dto;
    }

    private String roleNamesToString(Set<Role> roles)
    {
        return roles.stream().map(r -> r.getName().name()).collect(Collectors.joining(","));
    }

    private void provisionnerClePki(User user)
    {
        try
        {
            String alias = "editor-" + user.getId();

            // La paire est générée dans le SoftHSM : la clé privée n'est jamais en mémoire dans l'application.
            java.security.PublicKey clePublique = hsmKeyStoreService.provisionnerCle(alias);

            user.setPkiKeyAlias(alias);
            user.setPkiPublicKey(pkiService.encodePublicKeyToPem(clePublique));
            user.setPkiKeyStatus(PkiKeyStatus.ACTIVE);
            user.setPkiKeyCreatedAt(LocalDateTime.now());
            userRepository.save(user);

            // L'empreinte de la clé publique entre dans le journal d'audit chaîné, scellé et horodaté : référence
            // que la base seule ne permet pas de réécrire sans que le chaînage le révèle.
            auditLogService.log(null, AuditAction.CLE_PKI_CREEE, AuditCible.UTILISATEUR, user.getId().toString(), null,
                "Clé de signature créée pour " + user.getEmail() + " (alias " + alias + ") — empreinte SHA-256 de la clé publique : "
                    + java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(clePublique.getEncoded())),
                true);
        }
        catch (Exception e)
        {
            throw new BusinessException(
                "Impossible de générer la clé de signature PKI pour l'archiviste " + user.getEmail(), e);
        }
    }

    // ----------- UPDATE -----------

    @Transactional
    public Optional<UserDto> updateUser(UUID id, UserDto dto, Long uoId, User currentUser)
    {
        if (dto == null || id == null || currentUser == null)
        {
            throw new BusinessException("Les données de mise à jour sont invalides");
        }

        if (currentUser.getId().equals(id))
        {
            throw new BusinessException("Vous ne pouvez pas modifier votre propre profil");
        }

        User user = userRepository.findById(id)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + id));

        if (user.getSupprimeLe() != null)
        {
            throw new BusinessException("Ce compte a été supprimé, il ne peut plus être modifié");
        }
        if (user.getSuppressionPrevueLe() != null)
        {
            throw new BusinessException(
                "Une suppression est en attente pour ce compte — annulez-la d'abord pour le modifier");
        }

        Set<Role> nouveauxRoles = new HashSet<>();
        for (Role roleDto : dto.getRoles())
        {
            Role roleExistant = roleRepository.findByName(roleDto.getName())
                .orElseThrow(() -> new BusinessException("Rôle introuvable : " + roleDto.getName()));
            nouveauxRoles.add(roleExistant);
        }

        Set<Role_Name> rolesActuels = user.getRoles().stream().map(Role::getName).collect(Collectors.toSet());
        Set<Role_Name> rolesDemandes = nouveauxRoles.stream().map(Role::getName).collect(Collectors.toSet());
        boolean roleChange = !rolesActuels.equals(rolesDemandes);

        boolean cibleEtaitAdmin = user.getRoles().stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);
        boolean cibleSeraAdmin = nouveauxRoles.stream().anyMatch(r -> r.getName() == Role_Name.ADMIN);
        boolean cibleSeraArchiviste = nouveauxRoles.stream().anyMatch(r -> r.getName() == Role_Name.ARCHIVISTE);

        if (cibleSeraAdmin && !isAdmin(currentUser))
        {
            throw new AccessDeniedException("Seul un ADMIN peut attribuer le rôle ADMIN");
        }

        if (cibleEtaitAdmin && !isAdmin(currentUser))
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorisation de modifier un ADMIN");
        }

        if (!uniteOrganisationnelleService.aAutoriteSurUtilisateur(id, currentUser))
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cet utilisateur");
        }

        String emailAvant = user.getEmail();
        String telephoneAvant = user.getTelephone();

        if (!user.getEmail().equalsIgnoreCase(dto.getEmail()))
        {
            userRepository.findByEmail(dto.getEmail()).ifPresent(u ->
            {
                throw new EmailDejaUtiliseException(dto.getEmail());
            });
            user.setEmail(dto.getEmail());
        }

        if (!user.getTelephone().equalsIgnoreCase(dto.getTelephone()))
        {
            userRepository.findByTelephone(dto.getTelephone()).ifPresent(u ->
            {
                throw new BusinessException("Le numéro de téléphone est déjà utilisé");
            });
            user.setTelephone(dto.getTelephone());
        }

        user.setNom(dto.getNom());
        user.setPrenom(dto.getPrenom());
        user.setTelephone(dto.getTelephone());

        boolean passwordChange = dto.getPassword() != null && !dto.getPassword().isBlank();
        if (passwordChange)
        {
            user.setPassword(passwordEncoder.encode(dto.getPassword()));
        }

        // Rôle ou mot de passe changé par un administrateur : la session déjà ouverte de
        // l'utilisateur cible (JWT encore valide) porte potentiellement d'anciens droits ou
        // un ancien mot de passe — on force sa reconnexion.
        if (roleChange || passwordChange)
        {
            user.setSessionInvalidatedAt(Instant.now());
            expirerTokenActif(user);
        }

        user.setRoles(nouveauxRoles);
        User saved = userRepository.save(user);

        if (cibleSeraArchiviste && saved.getPkiKeyAlias() == null)
        {
            provisionnerClePki(saved);
        }

        boolean aUOActive = uniteOrganisationnelleService.aUOActive(saved.getId());

        if (cibleSeraAdmin)
        {
            if (uoId != null)
            {
                throw new BusinessException("Un ADMIN ne doit pas être rattaché à une unité organisationnelle");
            }
            if (aUOActive)
            {
                uniteOrganisationnelleService.retirerUOPourPromotion(saved.getId(), currentUser);
            }
        }
        else
        {
            if (uoId != null)
            {
                if (aUOActive)
                {
                    uniteOrganisationnelleService.changerUOUtilisateur(saved.getId(), uoId, currentUser);
                }
                else
                {
                    uniteOrganisationnelleService.ajouterMembre(uoId, saved.getId(), currentUser);
                }
            }
            else if (!aUOActive)
            {
                throw new BusinessException("Une unité organisationnelle est obligatoire pour ce rôle");
            }
        }

        boolean emailChange = !emailAvant.equalsIgnoreCase(saved.getEmail());
        boolean telChange   = !telephoneAvant.equalsIgnoreCase(saved.getTelephone());
        Long uoCible = uoDe(saved.getId());

        Map<String, Object> details = new LinkedHashMap<>();
        if (roleChange) details.put("roles", Map.of("avant", rolesActuels.toString(), "apres", rolesDemandes.toString()));
        if (emailChange) details.put("email", Map.of("avant", emailAvant, "apres", saved.getEmail()));
        if (telChange) details.put("telephone", Map.of("avant", telephoneAvant, "apres", saved.getTelephone()));
        if (passwordChange) details.put("motDePasse", "changé");

        auditLogService.log(currentUser, AuditAction.UTILISATEUR_MODIFIE, AuditCible.UTILISATEUR,
            saved.getId().toString(), uoCible,
            "Modification de l'utilisateur " + saved.getEmail(), true, details);

        if (roleChange || passwordChange)
        {
            auditLogService.log(currentUser, AuditAction.SESSION_INVALIDEE, AuditCible.UTILISATEUR,
                saved.getId().toString(), uoCible,
                "Session invalidée suite à la modification de " + saved.getEmail()
                    + " (" + (roleChange ? "rôle" : "") + (roleChange && passwordChange ? " + " : "")
                    + (passwordChange ? "mot de passe" : "") + ")",
                true);
        }

        dto.setPassword(null);
        return Optional.of(dto);
    }

    /**
     * Lève manuellement le blocage anti-bruteforce (LoginAttemptService) d'un
     * compte, par email — VOLONTAIREMENT indépendant d'un changement de mot
     * de passe (updateUser ci-dessus ne touche jamais à LoginAttemptService :
     * un mot de passe réinitialisé ne débloque pas seul l'accès si un
     * blocage par email est encore actif). Ne touche jamais au blocage par
     * IP — potentiellement partagée avec d'autres utilisateurs légitimes
     * (voir LoginAttemptService.debloquerAdmin).
     */
    public void deverrouillerConnexion(UUID id, User currentUser)
    {
        User user = userRepository.findById(id)
            .orElseThrow(() -> new BusinessException("Utilisateur non trouvé avec l'ID: " + id));

        if (!uniteOrganisationnelleService.aAutoriteSurUtilisateur(id, currentUser))
        {
            throw new AccessDeniedException("Vous n'avez pas l'autorité sur cet utilisateur");
        }

        loginAttemptService.debloquerAdmin(user.getEmail(), null);

        auditLogService.log(currentUser, AuditAction.CONNEXION_DEVERROUILLEE, AuditCible.UTILISATEUR,
            user.getId().toString(), uoDe(user.getId()),
            "Déblocage manuel de connexion pour " + user.getEmail(), true);
    }

    @Transactional
    public Optional<UserDto> updateMe(UUID userId, UserDto dto)
    {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException("L'utilisateur est introuvable"));

        user.setPrenom(dto.getPrenom());
        user.setNom(dto.getNom());
        user.setTelephone(dto.getTelephone());

        boolean passwordChange = dto.getPassword() != null && !dto.getPassword().isBlank();
        if (passwordChange) {
            user.setPassword(passwordEncoder.encode(dto.getPassword()));
            user.setSessionInvalidatedAt(Instant.now());
            expirerTokenActif(user);
        }

        User updated = userRepository.save(user);

        Long uoCible = uoDe(userId);
        auditLogService.log(user, AuditAction.PROFIL_MODIFIE, AuditCible.UTILISATEUR,
            userId.toString(), uoCible, "Modification de son propre profil par " + user.getEmail(), true,
            passwordChange ? Map.of("motDePasse", "changé") : null);

        if (passwordChange)
        {
            auditLogService.log(user, AuditAction.SESSION_INVALIDEE, AuditCible.UTILISATEUR,
                userId.toString(), uoCible,
                "Session invalidée suite à l'auto-changement de mot de passe de " + user.getEmail(), true);
        }

        return Optional.of(convertToDtoWithoutPassword(updated));
    }

    private boolean isAdmin(User user)
    {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) return false;

        return authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
    }
}