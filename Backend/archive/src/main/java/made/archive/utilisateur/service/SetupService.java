package made.archive.utilisateur.service;

import java.util.HashSet;
import java.util.Set;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.utilisateur.dto.SetupAdminRequestDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.utilisateur.repository.RoleRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;

/**
 * Assistant de première configuration — voie INTERACTIVE de création de
 * l'admin initial (voir InitialAdminCreation pour la voie automatisée
 * .env). Utilisable une seule fois : dès qu'un admin existe, cette voie se
 * ferme définitivement, quelle que soit celle qui l'a créé.
 *
 * Fenêtre de course assumée, pas verrouillée : deux soumissions simultanées
 * du formulaire pourraient toutes deux passer la vérification avant que
 * l'une des deux n'ait sauvegardé. Accepté comme risque négligeable — un
 * geste humain unique, juste après le premier démarrage, pas un chemin
 * chaud ni exposé à un trafic non maîtrisé.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SetupService
{
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public boolean needsSetup()
    {
        return !userRepository.existsByRoleName(Role_Name.ADMIN);
    }

    @Transactional
    public void creerAdminInitial(SetupAdminRequestDto dto)
    {
        if (userRepository.existsByRoleName(Role_Name.ADMIN))
        {
            throw new BusinessException(
                "Un administrateur existe déjà — l'assistant de première configuration "
                + "ne peut être utilisé qu'une seule fois.");
        }

        if (userRepository.existsByEmail(dto.getEmail()))
        {
            throw new BusinessException("Cet email est déjà utilisé.");
        }

        Role adminRole = roleRepository.findByName(Role_Name.ADMIN)
            .orElseGet(() -> {
                Role r = new Role();
                r.setName(Role_Name.ADMIN);
                return roleRepository.save(r);
            });

        User admin = new User();
        admin.setNom(dto.getNom());
        admin.setPrenom(dto.getPrenom());
        admin.setEmail(dto.getEmail());
        admin.setPassword(passwordEncoder.encode(dto.getPassword()));
        admin.setTelephone(dto.getTelephone());
        admin.setActif(true);

        Set<Role> roles = new HashSet<>();
        roles.add(adminRole);
        admin.setRoles(roles);

        userRepository.save(admin);

        // Première trace du journal d'audit : le compte qui en administre le reste. Acteur : le système (aucun utilisateur connecté).
        auditLogService.log(null, AuditAction.UTILISATEUR_CREE, AuditCible.UTILISATEUR, admin.getId().toString(), null,
            "Création de l'administrateur initial " + admin.getEmail() + " (rôle : ADMIN) — assistant de première configuration", true);

        log.info("[Setup] Administrateur initial créé via l'assistant de première configuration : {}",
            admin.getEmail());
    }
}
