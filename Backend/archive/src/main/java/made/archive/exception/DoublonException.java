package made.archive.exception;

import made.archive.dto.DocumentSimilaireDto;

/**
 * Le fichier déposé est déjà archivé dans l'unité (même empreinte d'origine). Porte, quand l'utilisateur a le droit
 * de le voir, le document déjà archivé — pour que l'écran puisse l'afficher au lieu d'un simple message d'erreur.
 * {@code documentExistant} est null si ce document est privé et inaccessible à l'utilisateur : on ne révèle alors
 * ni son existence détaillée ni son titre, seulement le message habituel.
 */
public class DoublonException extends BusinessException
{
    private static final long serialVersionUID = 1L;

    private final transient DocumentSimilaireDto documentExistant;

    public DoublonException(String message, DocumentSimilaireDto documentExistant)
    {
        super(message);
        this.documentExistant = documentExistant;
    }

    public DocumentSimilaireDto getDocumentExistant()
    {
        return documentExistant;
    }
}
