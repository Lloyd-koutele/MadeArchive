package made.archive.signature.entite;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Signature apposée sur un document archivé : ajout seul. La preuve elle-même est dans le PDF. */
@Entity
@Table(name = "signatures_documents")
@Getter
@Setter
@NoArgsConstructor
public class SignatureDocument
{
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "demande_id")
    private UUID demandeId;

    @Column(name = "signataire_id", nullable = false)
    private UUID signataireId;

    @Column(name = "signataire_nom", nullable = false, length = 120)
    private String signataireNom;

    /** Qualité au moment de signer, ex. « Responsable de l'unité Finances ». */
    @Column(nullable = false, length = 300)
    private String fonction;

    @Column(name = "certificat_id", nullable = false)
    private Long certificatId;

    @Column(name = "empreinte_avant", nullable = false, length = 64)
    private String empreinteAvant;

    @Column(name = "empreinte_signee", nullable = false, length = 64)
    private String empreinteSignee;

    @Column(name = "avec_image", nullable = false)
    private boolean avecImage;

    @Column(name = "par_lot", nullable = false)
    private boolean parLot;

    @Column(name = "signee_le", nullable = false)
    private Instant signeeLe;
}
