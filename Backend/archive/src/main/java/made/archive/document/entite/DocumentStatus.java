package made.archive.document.entite;

public enum DocumentStatus
{
    PENDING,
    ACTIVE,
    ACTIVE_WARNING,
    CORRUPTED,
    /**
     * Fichier introuvable dans le stockage (absence confirmée à deux reprises par le contrôle d'intégrité) : rien ne
     * dit que son contenu a été altéré, il n'est donc pas CORRUPTED. Mêmes restrictions de visibilité qu'un document
     * corrompu tant qu'il manque, mais revérifié à chaque contrôle : s'il réapparaît à sa place et que son empreinte
     * concorde, il redevient ACTIVE ; s'il réapparaît altéré, il devient CORRUPTED (voir FixityCheckService).
     */
    MISSING,
    /**
     * Dans la corbeille — suppression demandée par un archiviste (n'importe quel
     * document, plus seulement un corrompu) OU mis de côté automatiquement en
     * fin de rétention légale, en attente du délai de grâce (voir
     * DocumentService.DELAI_GRACE_CORBEILLE_JOURS) avant purge définitive
     * (voir DocumentRetentionService). Exclu de tout listage/recherche
     * normal, seule la corbeille elle-même
     * (DocumentAccessService.getDocumentsCorbeille) le montre. Restaurable :
     * voir Document.statutAvantCorbeille pour le statut auquel il revient.
     */
    CORBEILLE,
    DELETED;

    /** Fichier inutilisable (corrompu ou introuvable) : visibilité restreinte, hors recherche, aucune attestation. */
    public boolean estIndisponible()
    {
        return this == CORRUPTED || this == MISSING;
    }
}
