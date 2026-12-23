package made.archive.ocr.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

import made.archive.document.dto.DocumentSimilaireDto;
/**
 * Réponse du serveur pour la PHASE 1 (OCR Preview)
 * 
 * Contient :
 * - sessionId : UUID pour la phase 2
 * - metaDataSuggestions : Pré-remplissages proposés
 * - message : Message optionnel ("Premier document", "Pas de texte", etc.)
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class OcrPreviewResponseDto
{
    private String sessionId;

    /**
     * Nom du fichier traité — utile côté client pour recomposer la liste sans
     * dépendre de l'ordre d'un File[] (notamment pour l'import via lien, où les
     * fichiers n'existent jamais côté navigateur).
     */
    private String nomFichier;

    private Map<String, String> metaDataSuggestions;
    private String message;

    /**
     * Absent (null, omis du JSON — voir @JsonInclude) si aucun document
     * similaire trouvé, OU si l'utilisateur n'y a pas accès (voir
     * DocumentSimilaireDto). Purement informatif : n'empêche jamais
     * l'archivage, contrairement à un vrai doublon (originalSha256).
     */
    private DocumentSimilaireDto documentSimilaire;

    /**
     * Absent (null, omis du JSON) si non pertinent (pas un tableur mis à
     * l'échelle sur une page) ou si la mesure a échoué. Sinon, la plus
     * petite taille de police (points) trouvée dans le PDF converti — au
     * client de décider du seuil d'alerte (8pt, voir ImportDocuments.tsx).
     * Purement informatif : n'empêche jamais l'archivage.
     */
    private Double policeMinPt;

    /**
     * Absent si rien à signaler. Sinon, mises en garde du contrôle de type de fichier (fichier sans extension, .doc
     * nommé .docx...) : l'archiviste doit en tenir compte et assume la validation de l'archivage. Jamais bloquant ici —
     * un type incohérent, lui, est refusé avant même d'arriver à cette réponse.
     */
    private java.util.List<String> avertissements;

    /**
     * Fichier refusé car DÉJÀ archivé dans l'unité : le document existant, pour l'afficher à côté du message d'erreur.
     * Absent (omis du JSON) s'il est privé et inaccessible à l'utilisateur, ou si le fichier n'est pas un doublon.
     */
    private DocumentSimilaireDto documentExistant;

    // Optionnel : pour debug
    private String extractedTextPreview;
}