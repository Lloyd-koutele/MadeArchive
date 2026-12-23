package made.archive.signature.entite;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import made.archive.utilisateur.entite.User;

/** Signature de plusieurs documents en une confirmation : traitée en tâche de fond, reprise après un redémarrage. */
@Entity
@Table(name = "lots_signature")
@Getter
@Setter
@NoArgsConstructor
public class LotSignature
{
    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "signataire_id", nullable = false)
    private User signataire;

    @Column(nullable = false)
    private int total;

    @Column(name = "cree_le", nullable = false)
    private Instant creeLe;

    @Column(name = "termine_le")
    private Instant termineLe;
}
