package made.archive.classement.dto;

import java.util.List;

import lombok.Builder;
import lombok.Data;

/**
 * Ce qu'un point de stockage contient réellement : nombre de documents au total, par type de document et par dossier.
 * Les dossiers sont donnés par identifiant : le client les nomme à partir de l'arbre des dossiers qu'il a le droit de voir
 * (un dossier inaccessible reste compté dans le total sans être nommé).
 */
@Data
@Builder
public class PhysicalLocationContenuDto
{
    private long total;
    private List<ParType> parType;
    private List<ParDossier> parDossier;

    public record ParType(String type, long nombre) {}

    public record ParDossier(Long dossierId, long nombre) {}
}
