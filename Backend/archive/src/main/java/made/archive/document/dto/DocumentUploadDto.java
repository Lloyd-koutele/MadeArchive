package made.archive.document.dto;

import lombok.Data;
import made.archive.integrite.entite.IntegrityLevel;
import made.archive.document.entite.TypeAccess;

import java.util.List;
import java.util.UUID;

@Data
public class DocumentUploadDto
{
    private String titre;
    private TypeAccess access;
    private Long typeDocumentId;
    private UUID uploadedById;
    private IntegrityLevel integrityLevel;

    // Optionnel — l'uploadeur est toujours ajouté automatiquement
    private List<UUID> groupeMembresIds;

    // Optionnel — rattache le document à un dossier (dossier/affaire) existant
    private Long dossierId;

    // Optionnel — ce document devient la version suivante de ce document
    // existant (doit être la version actuelle de sa chaîne, même UO, même type)
    private UUID documentPrecedentId;

    // Optionnel — emplacement physique de l'original papier (voir
    // PhysicalLocation). Doit être un point de stockage ACTIF de la même UO,
    // validé par PhysicalLocationService.resolvePourRattachement.
    private UUID physicalLocationId;

    /**
     * Activité (plan de classement de l'UO) de CE document, si elle diffère de l'activité par défaut de son
     * type — null = il suit celle de son type. Ignorée (remise à null) si elle est identique à celle du type.
     */
    private Long planClassementNoeudId;
}