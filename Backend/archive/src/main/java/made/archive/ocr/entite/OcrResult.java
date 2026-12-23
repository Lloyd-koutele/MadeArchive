package made.archive.ocr.entite;

import jakarta.persistence.Entity;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import jakarta.persistence.Table;
import jakarta.persistence.Id;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Column;
import jakarta.persistence.OneToOne;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import java.time.LocalDateTime;
import java.util.UUID;



import made.archive.document.entite.Document;
@Data
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "ocr_results")
public class OcrResult 
{

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne
    @JoinColumn(name = "document_id", nullable = false, unique = true)
    private Document document;

    // Historique : clé MinIO d'un ancien fichier .txt. Plus renseignée (le texte OCR n'est plus stocké hors de l'index de recherche).
    @Column(length = 200)
    private String textStorageKey;

    @Column(length = 50)
    private String language;

    @Column(nullable = false)
    private LocalDateTime processedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OcrStatus status;
}