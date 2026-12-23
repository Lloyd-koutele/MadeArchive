package made.archive.signature.controller;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.signature.dto.SignatureDtos.Compteurs;
import made.archive.signature.dto.SignatureDtos.DemandeLot;
import made.archive.signature.dto.SignatureDtos.DemandeMotif;
import made.archive.signature.dto.SignatureDtos.DemandeSigner;
import made.archive.signature.dto.SignatureDtos.DemandeSuppleance;
import made.archive.signature.dto.SignatureDtos.Detail;
import made.archive.signature.dto.SignatureDtos.Lot;
import made.archive.signature.dto.SignatureDtos.PageDemandes;
import made.archive.signature.dto.SignatureDtos.Personne;
import made.archive.signature.dto.SignatureDtos.SignaturesDocument;
import made.archive.signature.dto.SignatureDtos.Suppleance;
import made.archive.signature.service.ConfirmationIdentiteService;
import made.archive.signature.service.DemandeSignatureService;
import made.archive.signature.service.ImageSignatureService;
import made.archive.signature.service.ImageSignatureService.ImageSignature;
import made.archive.signature.service.LotSignatureService;
import made.archive.signature.service.SignatureManuscriteService;
import made.archive.signature.service.SignatureResponsableService;
import made.archive.signature.service.SuppleanceService;
import made.archive.signature.service.VerificationSignatureService;
import made.archive.utilisateur.security.UserDetailsImpl;

/**
 * Signature des documents par le responsable d'unité. Ouvert à tout utilisateur connecté, car un suppléant peut avoir
 * n'importe quel rôle : chaque service vérifie lui-même que la personne est signataire, déposante ou administratrice.
 */
@RestController
@RequestMapping("/api/signature")
@RequiredArgsConstructor
public class SignatureController
{
    private final DemandeSignatureService demandes;
    private final SignatureResponsableService signature;
    private final LotSignatureService lots;
    private final ConfirmationIdentiteService identite;
    private final SignatureManuscriteService images;
    private final ImageSignatureService nettoyage;
    private final SuppleanceService suppleances;
    private final VerificationSignatureService verification;

    @GetMapping("/compteurs")
    public Compteurs compteurs(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        return demandes.compteurs(moi.getUser());
    }

    // ── Demandes ────────────────────────────────────────────────────────────────────────────

    @GetMapping("/demandes")
    public PageDemandes lister(@RequestParam DemandeSignatureService.Vue vue, @RequestParam(required = false) String recherche,
        @RequestParam(required = false) Long typeId, @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "50") int size, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return demandes.lister(moi.getUser(), vue, recherche, typeId, page, size);
    }

    @GetMapping("/demandes/{id}")
    public Detail detail(@PathVariable UUID id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return demandes.detail(id, moi.getUser());
    }

    @GetMapping("/demandes/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"document.pdf\"")
            .body(demandes.lirePdf(id, moi.getUser()));
    }

    @PostMapping("/demandes/{id}/signer")
    public Map<String, Object> signer(@PathVariable UUID id, @RequestBody DemandeSigner corps, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        identite.verifier(moi.getUser(), corps.motDePasse());
        return Map.of("documentId", signature.signer(id, moi.getUser(), corps.placement(), false));
    }

    @PostMapping("/demandes/{id}/refuser")
    public ResponseEntity<Void> refuser(@PathVariable UUID id, @RequestBody DemandeMotif corps, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        demandes.refuser(id, moi.getUser(), corps.motif());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/demandes/{id}/ecarter")
    public ResponseEntity<Void> ecarter(@PathVariable UUID id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        demandes.ecarter(id, moi.getUser());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/demandes/{id}/corriger")
    public ResponseEntity<Void> corriger(@PathVariable UUID id, @RequestBody FinalizeUploadRequestDto corps,
        @AuthenticationPrincipal UserDetailsImpl moi)
    {
        demandes.corriger(id, moi.getUser(), corps);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/demandes/{id}/abandonner")
    public ResponseEntity<Void> abandonner(@PathVariable UUID id, @RequestBody DemandeMotif corps, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        demandes.abandonner(id, moi.getUser(), corps.motif());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/demandes/{id}/reprendre")
    public ResponseEntity<Void> reprendre(@PathVariable UUID id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        demandes.reprendre(id, moi.getUser());
        return ResponseEntity.noContent().build();
    }

    // ── Lots ────────────────────────────────────────────────────────────────────────────────

    @PostMapping("/lots")
    public Lot lancerLot(@RequestBody DemandeLot corps, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        identite.verifier(moi.getUser(), corps.motDePasse());
        return lots.lancer(moi.getUser(), corps.demandes());
    }

    @GetMapping("/lots/{id}")
    public Lot lot(@PathVariable UUID id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return lots.lot(id, moi.getUser());
    }

    @GetMapping("/lots/dernier")
    public ResponseEntity<Lot> dernierLot(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        return lots.dernier(moi.getUser()).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    // ── Image de la signature manuscrite ────────────────────────────────────────────────────

    @GetMapping("/image")
    public ResponseEntity<byte[]> image(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        return images.image(moi.getId())
            .map(png -> ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(png))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Aperçu du nettoyage : rien n'est enregistré. */
    @PostMapping("/image/apercu")
    public Map<String, Object> apercu(@RequestParam("fichier") MultipartFile fichier,
        @RequestParam(defaultValue = "" + ImageSignatureService.INTENSITE_PAR_DEFAUT) int intensite) throws IOException
    {
        return versJson(nettoyage.nettoyer(fichier.getBytes(), intensite));
    }

    @PostMapping("/image")
    public Map<String, Object> enregistrer(@RequestParam("fichier") MultipartFile fichier,
        @RequestParam(defaultValue = "" + ImageSignatureService.INTENSITE_PAR_DEFAUT) int intensite,
        @AuthenticationPrincipal UserDetailsImpl moi) throws IOException
    {
        return versJson(images.enregistrer(moi.getUser(), fichier.getBytes(), intensite));
    }

    @DeleteMapping("/image")
    public ResponseEntity<Void> supprimerImage(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        images.supprimer(moi.getUser());
        return ResponseEntity.noContent().build();
    }

    private static Map<String, Object> versJson(ImageSignature image)
    {
        return Map.of("png", Base64.getEncoder().encodeToString(image.png()), "largeur", image.largeur(), "hauteur", image.hauteur());
    }

    // ── Suppléances ─────────────────────────────────────────────────────────────────────────

    @GetMapping("/suppleances")
    public List<Suppleance> listerSuppleances(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        return suppleances.lister(moi.getUser());
    }

    @GetMapping("/suppleances/titulaires")
    public List<Personne> titulaires(@AuthenticationPrincipal UserDetailsImpl moi)
    {
        return suppleances.titulaires(moi.getUser());
    }

    @GetMapping("/suppleances/candidats")
    public List<Personne> candidats(@RequestParam UUID titulaireId, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return suppleances.candidats(titulaireId, moi.getUser());
    }

    @PostMapping("/suppleances")
    public Suppleance creerSuppleance(@RequestBody DemandeSuppleance corps, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return suppleances.creer(corps, moi.getUser());
    }

    @DeleteMapping("/suppleances/{id}")
    public ResponseEntity<Void> annulerSuppleance(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        suppleances.annuler(id, moi.getUser());
        return ResponseEntity.noContent().build();
    }

    // ── Signatures d'un document archivé ────────────────────────────────────────────────────

    @GetMapping("/documents/{documentId}")
    public SignaturesDocument signaturesDuDocument(@PathVariable UUID documentId, @AuthenticationPrincipal UserDetailsImpl moi)
    {
        return verification.signatures(documentId, moi);
    }

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<Map<String, String>> refus(BusinessException e)
    {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String, String>> interdit(AccessDeniedException e)
    {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", e.getMessage()));
    }
}
