package made.archive.signature.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import made.archive.document.dto.FinalizeUploadRequestDto;

/** Échanges de l'API /api/signature. */
public final class SignatureDtos
{
    private SignatureDtos() {}

    /** Position en proportion de la page affichée (0 à 1), depuis le coin supérieur gauche ; page 1 = première, 0 = dernière. */
    public record Placement(int page, double x, double y, double largeur, double hauteur) {}

    public record Compteurs(
        /** Peut avoir des documents à signer : responsable d'unité ou suppléant du moment. */
        boolean signataire,
        long obligatoires, long enRetard, long facultatives,
        /** Côté archiviste : ses dépôts refusés, et ceux qui attendent une signature. */
        long aCorriger, long enAttente,
        boolean imageEnregistree, int joursRetard) {}

    public record Demande(UUID id, boolean obligatoire, String statut, String titre, Long typeDocumentId, String typeDocumentNom,
        Long uoId, String uoNom, String deposant, boolean prive, Instant soumiseLe, long joursAttente, boolean enRetard,
        String motifRefus, Instant refuseeLe, boolean lotAutorise, String mode, UUID documentId, String derniereErreur,
        /** Dépôt d'un collègue absent, que l'utilisateur peut reprendre pour le corriger. */
        boolean aReprendre) {}

    public record PageDemandes(List<Demande> content, int page, int size, long totalElements, int totalPages) {}

    public record Evenement(String genre, String acteur, String motif, String empreinte, Instant survenuLe) {}

    public record Detail(Demande demande, Placement placement, List<Evenement> historique,
        List<FinalizeUploadRequestDto.MetaDataValueDto> metaData,
        /** Saisie d'origine, pour préremplir la correction : seulement pour l'archiviste qui l'a déposée. */
        FinalizeUploadRequestDto saisie, boolean peutSigner, boolean peutCorriger, boolean peutReprendre) {}

    public record DemandeSigner(String motDePasse, Placement placement) {}

    public record DemandeMotif(String motif) {}

    public record DemandeLot(List<UUID> demandes, String motDePasse) {}

    public record EchecLot(UUID demandeId, String titre, String erreur) {}

    public record Lot(UUID id, int total, long signes, long echecs, boolean termine, Instant creeLe, List<EchecLot> details) {}

    public record Personne(UUID id, String nom, String prenom, String unite) {}

    public record Suppleance(Long id, Personne titulaire, Personne suppleant, LocalDate debut, LocalDate fin, boolean enVigueur,
        String creePar) {}

    public record DemandeSuppleance(UUID titulaireId, UUID suppleantId, LocalDate debut, LocalDate fin) {}

    /** Signature lue dans le PDF archivé, puis recontrôlée : le résultat ne vient pas de la base. */
    public record SignatureVerifiee(String signataire, String fonction, Instant signeeLe, boolean valide, boolean integre,
        boolean emetteurReconnu, boolean certificatValideALaDate, String numeroSerie, boolean avecImage, boolean parLot) {}

    public record SignaturesDocument(String etat, List<SignatureVerifiee> signatures, List<Evenement> historique) {}
}
