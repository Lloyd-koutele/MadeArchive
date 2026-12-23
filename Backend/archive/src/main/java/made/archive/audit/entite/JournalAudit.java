package made.archive.audit.entite;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * Une ligne = une action journalisée pour l'audit du système (voir AuditLogService).
 *
 * Délibérément SANS relation JPA (@ManyToOne) vers User/Document/UO : l'acteur et la
 * cible sont capturés en snapshot (id + libellé lisible au moment de l'action). Une
 * ligne d'audit doit survivre à la suppression de l'entité qu'elle décrit, et ne doit
 * jamais déclencher de chargement paresseux coûteux lors d'un simple listage.
 */
@Entity
@Table(name = "journal_audit", indexes = {
    @Index(name = "idx_audit_horodatage", columnList = "horodatage"),
    @Index(name = "idx_audit_acteur", columnList = "acteurId"),
    @Index(name = "idx_audit_uo", columnList = "uoId"),
    @Index(name = "idx_audit_action", columnList = "action"),
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JournalAudit
{
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Instant horodatage;

    /** Null pour une action anonyme (ex. vérification publique d'authenticité). */
    private UUID acteurId;

    /** Snapshot — reste lisible même si l'utilisateur est ensuite modifié/supprimé. */
    @Column(length = 150)
    private String acteurEmail;

    @Column(length = 100)
    private String acteurRole;

    @Column(length = 45)
    private String adresseIp;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private AuditAction action;

    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private AuditCible cibleType;

    /** Générique (UUID pour Document/Utilisateur, Long pour UO/TypeDocument/Dossier). */
    @Column(length = 60)
    private String cibleId;

    /**
     * Contexte organisationnel de l'action — utilisé pour restreindre la consultation
     * du journal aux ADMIN_UO (ils ne voient que ce qui concerne leur UO et son
     * sous-arbre). Peut être null pour une action hors contexte UO (ex. login).
     */
    private Long uoId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private boolean succes;

    /** JSON optionnel — ex. { "avant": "USER", "apres": "ARCHIVISTE" } pour un changement de rôle. */
    @Column(columnDefinition = "TEXT")
    private String details;

    /**
     * SHA-256 (hex) de cette entrée chaînée à chainHash de l'entrée précédente
     * (dans l'ordre de positionChaine) — voir audit.service.AuditChainService. Null
     * tant que le job de chaînage (quelques secondes) n'est pas passé dessus, et DÉFINITIVEMENT
     * null pour toute entrée antérieure à la mise en place de la chaîne (pas de
     * chaînage rétroactif — voir Javadoc d'AuditChainService pour la raison :
     * un chaînage rétroactif donnerait une fausse impression d'avoir protégé un
     * historique qui, en réalité, ne l'était pas au moment où il a été écrit).
     */
    @Column(name = "chain_hash", length = 64)
    private String chainHash;

    /**
     * Rang de l'entrée dans la chaîne, attribué par le job de chaînage au moment où il la traite —
     * l'ordre de référence de la chaîne, PAS l'id : un id est attribué à l'insertion, pas au commit,
     * une transaction lente peut donc valider une entrée d'id inférieur après qu'une entrée d'id
     * supérieur a déjà été chaînée (voir migration V8). Null tant que l'entrée n'est pas chaînée.
     * Volontairement absent des données hachées : l'ordre est déjà protégé par le chaînage lui-même
     * (chaque empreinte dépend de la précédente), et l'ajouter invaliderait les empreintes existantes.
     */
    @Column(name = "position_chaine", unique = true)
    private Long positionChaine;
}
