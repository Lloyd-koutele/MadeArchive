package made.archive.signature.entite;

/** État d'une demande de signature. */
public enum StatutDemande
{
    EN_ATTENTE,
    /** Signature en train de se faire : réservée par un seul traitement (voir DemandeSignature.jeton). */
    EN_COURS,
    /** Refusée avec un motif : chez l'archiviste, document toujours masqué. */
    A_CORRIGER,
    SIGNEE,
    /** L'archiviste a renoncé : le document n'entre pas dans les archives. */
    ABANDONNEE,
    /** Facultative que le responsable a choisi de ne pas signer : le document reste « Non signé ». */
    ECARTEE
}
