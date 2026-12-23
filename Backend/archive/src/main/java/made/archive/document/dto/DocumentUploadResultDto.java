package made.archive.document.dto;

import lombok.Data;
import made.archive.document.entite.DocumentStatus;

import java.util.Map;
import java.util.UUID;
import lombok.Builder;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class DocumentUploadResultDto
{
    /** Null si le document attend une signature obligatoire : il n'est pas encore archivé (voir demandeSignatureId). */
    private UUID documentId;

    /** Demande de signature ouverte pour ce dépôt (type à signature obligatoire), statut PENDING. */
    private UUID demandeSignatureId;
    private DocumentStatus status;
    private String originalSha256;
    private String pdfaSha256;
    private String storageKey;
    private Long version;
    private String versionLabel;
    private Map<String, String> metaDataSuggestions;
}