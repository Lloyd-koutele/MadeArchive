package made.archive.integrite.entite;

import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.Instant;
import java.util.UUID;
import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import com.fasterxml.jackson.annotation.JsonIgnore;

import made.archive.document.entite.Document;
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "fixity_check_results")
public class FixityCheckResult
{
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    // @JsonIgnore : évite le cycle FixityCheckResult → document → fixityCheckResult → ...
    @OneToOne
    @JoinColumn(name="document_id", nullable=false, unique=true)
    @JsonIgnore
    private Document document;

    // Instant (pas LocalDate) — nécessaire pour comparer "vérifié il y a moins
    // de 6h" (dédoublonnage des déclenchements manuels, voir
    // FixityCheckAsyncExecutor) : une simple date ne distingue pas "vérifié il
    // y a 2h" de "vérifié il y a 20h" si les deux tombent le même jour.
    @Column(nullable = false)
    private Instant checkedAt;


    @Column(nullable = false, length = 50)
    @Enumerated(EnumType.STRING)
    private CheckResult result;

    /**
     * Explication lisible de ce qui a déclenché CORRUPTED/EMPTY (empreinte SHA-256
     * différente, échec de déchiffrement, fichier introuvable dans le stockage...) —
     * affichée à côté du document pour l'archiviste/l'admin. Null quand result == OK.
     */
    @Column(columnDefinition = "TEXT")
    private String raison;
}
