package made.archive.signature.entite;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import made.archive.document.entite.Document;
import made.archive.document.entite.TypeDocument;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;

/** Document proposé à la signature du responsable d'unité.
 *
 * Obligatoire : le document n'est pas encore archivé. Son PDF/A chiffré est en zone d'attente (cleStockage) et tout ce qu'il
 * faut pour l'archiver est ici ; c'est ce qui le rend invisible partout ailleurs. Facultative : document désigne le document
 * déjà archivé, dont la version signée deviendra la version suivante.
 */
@Entity
@Table(name = "demandes_signature")
@Getter
@Setter
@NoArgsConstructor
public class DemandeSignature
{
    @Id
    private UUID id;

    @Column(nullable = false)
    private boolean obligatoire;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StatutDemande statut;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "uo_id", nullable = false)
    private UniteOrganisationnelle uniteOrganisationnelle;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "type_document_id", nullable = false)
    private TypeDocument typeDocument;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "deposant_id", nullable = false)
    private User deposant;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "document_id")
    private Document document;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "document_signe_id")
    private Document documentSigne;

    @Column(nullable = false)
    private String titre;

    @Column(name = "nom_fichier", length = 300)
    private String nomFichier;

    @Column(nullable = false)
    private boolean prive;

    @Column(name = "cle_stockage", length = 300)
    private String cleStockage;

    @Column(name = "original_sha256", length = 64)
    private String originalSha256;

    /** Empreinte du PDF/A tel que déposé, avant signature : ce que le responsable a lu. */
    @Column(name = "pdfa_sha256", length = 64)
    private String pdfaSha256;

    @Column(name = "texte_normalise_sha256", length = 64)
    private String texteNormaliseSha256;

    /** Texte reconnu, pour l'indexer sans refaire la reconnaissance : chiffré (jamais en clair hors de l'index), effacé à la fin. */
    @JdbcTypeCode(SqlTypes.VARBINARY)
    @Column(name = "texte_chiffre", columnDefinition = "bytea")
    private byte[] texteChiffre;

    /** Saisie de l'archiviste (titre, accès, dossier, métadonnées…), rejouée à l'archivage. */
    @Column(name = "requete_json", columnDefinition = "text")
    private String requeteJson;

    @Column(name = "cree_le", nullable = false)
    private Instant creeLe;

    /** Dernière soumission : une correction relance le délai. */
    @Column(name = "soumise_le", nullable = false)
    private Instant soumiseLe;

    @Column(name = "terminee_le")
    private Instant termineeLe;

    /** Dernier motif de refus : gardé après correction, le responsable le revoit. */
    @Column(name = "motif_refus", columnDefinition = "text")
    private String motifRefus;

    @Column(name = "refusee_le")
    private Instant refuseeLe;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "refusee_par_id")
    private User refuseePar;

    /** Réservation d'une signature en cours : seul son détenteur peut la conclure, donc jamais deux signatures. */
    private UUID jeton;

    @Column(name = "en_cours_depuis")
    private Instant enCoursDepuis;

    @Column(name = "derniere_erreur", columnDefinition = "text")
    private String derniereErreur;

    @Column(name = "derniere_relance_le")
    private LocalDate derniereRelanceLe;
}
