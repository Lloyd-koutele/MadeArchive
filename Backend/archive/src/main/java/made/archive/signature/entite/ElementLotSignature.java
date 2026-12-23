package made.archive.signature.entite;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Un document d'un lot. */
@Entity
@Table(name = "lots_signature_elements")
@Getter
@Setter
@NoArgsConstructor
public class ElementLotSignature
{
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "lot_id", nullable = false)
    private UUID lotId;

    @Column(name = "demande_id", nullable = false)
    private UUID demandeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutElement statut;

    @Column(columnDefinition = "text")
    private String erreur;

    @Column(name = "maj_le", nullable = false)
    private Instant majLe;
}
