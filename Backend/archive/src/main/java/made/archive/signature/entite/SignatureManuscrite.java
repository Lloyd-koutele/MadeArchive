package made.archive.signature.entite;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Image de la signature manuscrite d'un responsable : PNG sans fond, chiffré, lisible par lui seul. */
@Entity
@Table(name = "signatures_manuscrites")
@Getter
@Setter
@NoArgsConstructor
public class SignatureManuscrite
{
    @Id
    @Column(name = "utilisateur_id")
    private UUID utilisateurId;

    @JdbcTypeCode(SqlTypes.VARBINARY)
    @Column(name = "image_chiffree", nullable = false, columnDefinition = "bytea")
    private byte[] imageChiffree;

    @Column(name = "modifiee_le", nullable = false)
    private Instant modifieeLe;
}
