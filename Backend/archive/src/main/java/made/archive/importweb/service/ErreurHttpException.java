package made.archive.importweb.service;

import made.archive.commun.exception.BusinessException;

/** Le serveur distant a répondu par un code HTTP d'erreur (hors redirection) — le code permet un message précis. */
public class ErreurHttpException extends BusinessException
{
    private static final long serialVersionUID = 1L;

    private final int statut;
    private final String raison;
    private String extrait;

    public ErreurHttpException(int statut)
    {
        this(statut, null);
    }

    /** @param raison code court renvoyé par le serveur distant (ex. « downloadQuotaExceeded » chez Google), null si inconnu. */
    public ErreurHttpException(int statut, String raison)
    {
        super("Le serveur distant a répondu avec le code " + statut + (raison != null ? " (" + raison + ")" : ""));
        this.statut = statut;
        this.raison = raison;
    }

    public String raison()
    {
        return raison;
    }

    /** Début (200 caractères, sur une ligne) de la réponse du serveur distant — pour les journaux, jamais affiché à l'utilisateur. */
    public String extrait()
    {
        return extrait;
    }

    public ErreurHttpException avecExtrait(String extrait)
    {
        this.extrait = extrait;
        return this;
    }

    public int statut()
    {
        return statut;
    }
}
