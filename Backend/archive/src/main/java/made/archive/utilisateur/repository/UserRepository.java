package made.archive.utilisateur.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import made.archive.cryptographie.entite.PkiKeyStatus;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;

public interface UserRepository extends JpaRepository<User, UUID>
{
    Optional<User> findByEmail(String email);

    /** Comptes dont la clé de signature a ce statut (contrôle quotidien des clés des archivistes). */
    List<User> findByPkiKeyStatus(PkiKeyStatus statut);

    Optional<User> findByTelephone(String telephone);

    Optional<User> findByEmailAndRoles (String email, Role roles);
    
    boolean existsByEmail(String email);

    List<User> findByRoles(Role roles);

    List<User> findByActif(boolean actif);

    Optional<User> findById(Long userId);


    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE r.name = :roleName")
    List<User> findByRoleName(@Param("roleName") Role_Name roleName);

    /** Utilisé par InitialAdminCreation/SetupService pour savoir si un admin
     *  existe déjà — sans charger les entités User complètes (roles EAGER
     *  compris) juste pour une vérification d'existence. */
    @Query("SELECT COUNT(u) > 0 FROM User u JOIN u.roles r WHERE r.name = :roleName")
    boolean existsByRoleName(@Param("roleName") Role_Name roleName);

    // UserRepository
    @Query("SELECT u FROM User u JOIN u.membresUniteOrganisationnelles m WHERE m.uniteOrganisationnelle.id = :uoId")
    List<User> findByUniteOrganisationnelleId(@Param("uoId") Long uoId);

    /**
     * Suppressions demandées dont le délai de grâce de 2 jours est écoulé — voir
     * UserSuppressionCleanupScheduler et User.suppressionPrevueLe.
     * supprimeLe IS NULL exclut celles déjà exécutées (ne devrait normalement
     * jamais coexister avec suppressionPrevueLe non-null, mais défensif).
     */
    List<User> findBySuppressionPrevueLeLessThanEqualAndSupprimeLeIsNull(LocalDate date);
}