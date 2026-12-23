package made.archive.document.util;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import made.archive.document.dto.MetaDataDto;
import made.archive.document.dto.TypeDocumentDto;
import made.archive.document.entite.MetaData;
import made.archive.document.entite.TypeDocument;

@Component
public class TypeDocumentMapper 
{

    public TypeDocumentDto toDto(TypeDocument entity) 
    {
        if (entity == null) 
        {
            return null;
        }

        TypeDocumentDto dto = new TypeDocumentDto();
        dto.setId(entity.getId());
        dto.setNom(entity.getNom());
        dto.setUserId(entity.getUser().getId());

        // ✅ Aplatir les données de Retention
        if (entity.getRetention() != null) {
            dto.setRetentionYears(entity.getRetention().getRetentionYears());
            dto.setPeriodGrace(entity.getRetention().getPeriodGrace());
            dto.setSortFinal(entity.getRetention().getSortFinal() != null
                ? entity.getRetention().getSortFinal().name() : null);
        }

        if (entity.getPlanClassementNoeud() != null) {
            dto.setPlanClassementNoeudId(entity.getPlanClassementNoeud().getId());
            dto.setActivite(made.archive.classement.service.PlanClassementService
                .chemin(entity.getPlanClassementNoeud()));
        }

        // Mapper les MetaDatas
        if (entity.getMetaData() != null && !entity.getMetaData().isEmpty()) {
            dto.setMetaData(
                entity.getMetaData().stream()
                    .map(this::metaDataToDto)
                    .collect(Collectors.toList())
            );
        } else {
            dto.setMetaData(List.of());
        }

        dto.setSignatureExigence(entity.getSignatureExigence().name());
        dto.setSignatureMode(entity.getSignatureMode().name());
        dto.setSignatureLotAutorise(entity.isSignatureLotAutorise());
        dto.setSignaturePage(entity.getSignaturePage());
        dto.setSignatureX(entity.getSignatureX());
        dto.setSignatureY(entity.getSignatureY());
        dto.setSignatureLargeur(entity.getSignatureLargeur());
        dto.setSignatureHauteur(entity.getSignatureHauteur());

        dto.setRegexGenerated(entity.getRegexGenerated());
        dto.setExtractionRegexJson(entity.getExtractionRegexJson());

        return dto;
    }

    public List<TypeDocumentDto> toDtoList(List<TypeDocument> entities) {
        return entities.stream()
            .map(this::toDto)
            .collect(Collectors.toList());
    }

    private MetaDataDto metaDataToDto(MetaData entity) 
    {
        return new MetaDataDto(
            entity.getId(),
            entity.getNom(),
            entity.getObligatoire()
        );
    }
}