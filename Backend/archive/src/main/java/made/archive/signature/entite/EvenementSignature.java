package made.archive.signature.entite;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import made.archive.utilisateur.entite.User;

/** Historique d'une demande : ajout seul (un déclencheur en base interdit de le modifier). */
@Entity
@Table(name = "evenements_signature")
@Getter
@Setter
@NoArgsConstructor
public class EvenementSignature
{
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "demande_id", nullable = false)
    private DemandeSignature demande;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private GenreEvenement genre;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "acteur_id")
    private User acteur;

    @Column(name = "acteur_nom", nullable = false, length = 120)
    private String acteurNom;

    @Column(columnDefinition = "text")
    private String motif;

    /** Empreinte du fichier concerné : celui qui a été refusé, corrigé ou signé. */
    @Column(length = 64)
    private String empreinte;

    @Column(name = "survenu_le", nullable = false)
    private Instant survenuLe;
}
