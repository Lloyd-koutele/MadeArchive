package made.archive.audit.repository;

import java.util.List;
import java.util.UUID;

import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.JournalAudit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/**
 * JpaSpecificationExecutor permet de composer dynamiquement les filtres du
 * journal d'audit (acteur, action, cible, UO, période, texte libre) sans devoir
 * écrire une requête @Query différente pour chaque combinaison — voir AuditLogService.
 */
public interface JournalAuditRepository
    extends JpaRepository<JournalAudit, Long>, JpaSpecificationExecutor<JournalAudit>
{
    /**
     * Un compte s'est-il DÉJÀ connecté au moins une fois ? Détermine, dans
     * UserService.supprimerUtilisateur, si sa suppression peut être réelle
     * (jamais servi) ou seulement logique (a déjà servi, donc potentiellement
     * référencé ailleurs — documents, dossiers, exports...).
     */
    boolean existsByActeurIdAndAction(UUID acteurId, AuditAction action);

    /** Entrées pas encore chaînées — voir AuditChainService.calculerChainage. L'ordre par id n'est
     *  qu'une préférence de traitement : c'est positionChaine, attribuée au chaînage, qui fait foi. */
    List<JournalAudit> findByChainHashIsNullOrderByIdAsc();

    /** Dernière entrée déjà chaînée (le "bout" actuel de la chaîne), ou null
     *  si la chaîne n'a encore jamais été amorcée. */
    JournalAudit findTopByPositionChaineIsNotNullOrderByPositionChaineDesc();

    /** Toute la plage chaînée, dans l'ordre de la chaîne — pour la vérification à la
     *  demande (voir AuditChainService.verifierChaine). */
    List<JournalAudit> findByPositionChaineIsNotNullOrderByPositionChaineAsc();

    /**
     * Verrou PostgreSQL propre au chaînage, relâché automatiquement à la fin de la transaction.
     * Garantit qu'une seule instance de l'application (déploiement Helm à plusieurs réplicas) chaîne
     * à la fois : deux chaînages simultanés liraient le même "bout" de chaîne et produiraient deux
     * branches. false = une autre instance chaîne déjà, ce passage est simplement sauté.
     */
    @Query(value = "SELECT pg_try_advisory_xact_lock(:cle)", nativeQuery = true)
    boolean verrouillerChainage(@Param("cle") long cle);

    /**
     * Journal de cycle de vie d'UN document : ses propres entrées (cible DOCUMENT) + celles de son groupe
     * d'accès (cible GROUPE_ACCES — ajout/retrait de membres, qui changent qui peut le voir). Plus
     * récent d'abord. groupeId vaut "" si le document n'a pas de groupe (aucune entrée ne correspond).
     */
    @Query("SELECT j FROM JournalAudit j WHERE (j.cibleType = made.archive.audit.entite.AuditCible.DOCUMENT AND j.cibleId = :docId) "
         + "OR (j.cibleType = made.archive.audit.entite.AuditCible.GROUPE_ACCES AND j.cibleId = :groupeId) "
         + "ORDER BY j.horodatage DESC, j.id DESC")
    Page<JournalAudit> findJournalDocument(@Param("docId") String docId, @Param("groupeId") String groupeId, Pageable pageable);
}
