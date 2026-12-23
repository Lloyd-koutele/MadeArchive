package made.archive.cryptographie.entite;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Certificat X.509 émis par l'autorité interne de MadeArchive : celui de l'autorité elle-même, ou celui, NOMINATIF, d'un
 * signataire. Aucune clé privée ici : elles restent dans le HSM (voir {@link #aliasCle}). La base n'est pas la racine de
 * confiance : un certificat n'est reconnu que si sa signature se vérifie avec la clé publique de l'autorité, lue dans le HSM.
 */
@Entity
@Data
@NoArgsConstructor
@Table(name = "certificats_signature")
public class CertificatSignature
{
    public enum Genre
    {
        AUTORITE,
        SIGNATAIRE
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Genre genre;

    /** Titulaire (users.id) — null pour l'autorité. */
    @Column(name = "utilisateur_id")
    private UUID utilisateurId;

    @Column(name = "alias_cle", nullable = false, length = 100)
    private String aliasCle;

    @Column(nullable = false, length = 500)
    private String sujet;

    @Column(name = "numero_serie", nullable = false, length = 60, unique = true)
    private String numeroSerie;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String pem;

    @Column(name = "emis_le", nullable = false)
    private Instant emisLe;

    @Column(name = "expire_le", nullable = false)
    private Instant expireLe;

    @Column(name = "revoque_le")
    private Instant revoqueLe;
}
