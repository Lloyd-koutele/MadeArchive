package made.archive.signature.entite;

import java.time.Instant;
import java.time.LocalDate;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import made.archive.utilisateur.entite.User;

/** Le suppléant signe à la place du titulaire entre deux dates incluses. */
@Entity
@Table(name = "suppleances_signature")
@Getter
@Setter
@NoArgsConstructor
public class SuppleanceSignature
{
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "titulaire_id", nullable = false)
    private User titulaire;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "suppleant_id", nullable = false)
    private User suppleant;

    @Column(nullable = false)
    private LocalDate debut;

    @Column(nullable = false)
    private LocalDate fin;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "cree_par_id", nullable = false)
    private User creePar;

    @Column(name = "cree_le", nullable = false)
    private Instant creeLe;

    @Column(name = "annulee_le")
    private Instant annuleeLe;
}
