package made.archive.organisation.dto;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import made.archive.document.dto.TypeDocumentDto;
import made.archive.utilisateur.dto.UserResponseDto;
@Data
@AllArgsConstructor
@NoArgsConstructor
public class UniteOrganisationnelleDto 
{
    private Long id;
    private String nom;
    private Long parentId;
    private String cheminComplet;
    private List<UserResponseDto> users;
    private List<TypeDocumentDto> typeDocuments;
}
