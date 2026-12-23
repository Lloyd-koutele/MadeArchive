package made.archive.audit.entite;

/** Type de l'entité visée par une action journalisée (voir JournalAudit). */
public enum AuditCible
{
    SESSION,
    UTILISATEUR,
    UNITE_ORGANISATIONNELLE,
    DOCUMENT,
    GROUPE_ACCES,
    TYPE_DOCUMENT,
    DOSSIER,
    PHYSICAL_LOCATION,
    PLAN_CLASSEMENT,
    /** Demande de signature : le document n'est pas encore archivé tant qu'elle est obligatoire et ouverte. */
    DEMANDE_SIGNATURE
}
