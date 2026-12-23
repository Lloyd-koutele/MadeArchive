package made.archive.document.dto;

import lombok.Data;
import made.archive.document.entite.MotifSuppression;

/** Motif d'une suppression (mise en corbeille ou suppression définitive) saisi par l'archiviste. */
@Data
public class SuppressionDocumentRequestDto
{
    private MotifSuppression motif;
    /** Obligatoire si motif = AUTRE. */
    private String commentaire;
}
