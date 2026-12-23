package made.archive.document.service;

import java.util.UUID;

import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.ocr.service.OcrSessionCache.OcrSessionData;

/**
 * Ce que l'archivage attend du circuit de signature — implémenté par le module signature, pour que le module document
 * n'en dépende pas.
 */
public interface CircuitSignature
{
    /** Met un dépôt en attente de signature OBLIGATOIRE : rien n'est archivé. Rend l'identifiant de la demande. */
    UUID deposer(FinalizeUploadRequestDto requete, OcrSessionData session, UUID deposantId);

    /** Propose à la signature FACULTATIVE un document déjà archivé ; son texte servira à indexer la version signée. */
    UUID proposer(UUID documentId, UUID deposantId, String texteExtrait);
}
