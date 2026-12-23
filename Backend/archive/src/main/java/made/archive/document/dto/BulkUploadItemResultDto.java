package made.archive.document.dto;

import lombok.Builder;
import lombok.Data;
import java.util.UUID;

@Data
@Builder
public class BulkUploadItemResultDto
{
    private String nomFichier;
    private String typeDocument;
    private String status; // "SUCCESS" ou "FAILED"
    private UUID documentId; // null si FAILED ou en attente de signature
    /** Déposé mais masqué jusqu'à la signature du responsable d'unité. */
    private boolean enAttenteSignature;
    private String erreur;   // null si SUCCESS
}