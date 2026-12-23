package made.archive.document.controller;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;
import made.archive.document.dto.BulkFinalizeRequestDto;
import made.archive.ocr.dto.BulkOcrPreviewResponseDto;
import made.archive.document.dto.BulkUploadReportDto;
import made.archive.document.dto.DocumentUploadResultDto;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.ocr.dto.OcrPreviewResponseDto;
import made.archive.document.dto.TypeDocumentDto;
import made.archive.importweb.dto.WebImportOcrRequestDto;
import made.archive.importweb.dto.WebImportPreviewRequestDto;
import made.archive.importweb.dto.WebImportPreviewResponseDto;
import made.archive.document.entite.TypeDocument;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.document.service.BulkUploadSameTypeService;
import made.archive.ocr.service.DocumentOcrService;
import made.archive.document.service.DocumentUploadeService;
import made.archive.ocr.service.OcrSessionCache;
import made.archive.importweb.service.WebImportService;
import made.archive.utilisateur.security.UserDetailsImpl;
import made.archive.document.service.TypeDocumentService;
import made.archive.utilisateur.service.UserService;
import made.archive.document.util.TypeDocumentMapper;

@RestController
@RequestMapping("/api/archiviste")
@RequiredArgsConstructor
public class DocumentController
{
    private final DocumentUploadeService documentUploadeService;
    private final BulkUploadSameTypeService bulkUploadSameTypeService;
    private final WebImportService webImportService;
    private final TypeDocumentService typeDocumentService;
    private final TypeDocumentMapper typeDocumentMapper;
    private final UserService userService;
    private final DocumentOcrService documentOcrService;
    private final OcrSessionCache ocrSessionCache;

    // ═══════════════════════════════════════════════════════════════════
    // Types de documents
    // ═══════════════════════════════════════════════════════════════════

    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/types-documents")
    public ResponseEntity<?> getAllTypeDocuments()
    {
        try
        {
            List<TypeDocument> typeDocuments = typeDocumentService.getAllTypeDocuments();
            return ResponseEntity.ok(typeDocumentMapper.toDtoList(typeDocuments));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body("Erreur lors de la récupération de tous les types de documents : "
                    + e.getMessage());
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/types-documents/{id}")
    public ResponseEntity<?> getTypeDocumentById(@PathVariable Long id)
    {
        try
        {
            TypeDocument typeDocument = typeDocumentService.getTypeDocumentById(id);
            if (typeDocument == null)
            {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok(typeDocumentMapper.toDto(typeDocument));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body("Erreur lors de la récupération du type de document : " + e.getMessage());
        }
    }

    /**
     * GET /api/archiviste/types-documents/uo/{uoId}
     * Scopé à l'UO donnée — utilisé par l'onglet "Types de documents" de
     * l'archiviste (toujours SA propre UO, voir TypeDocumentService.getTypeDocumentsByUO
     * appelée avec le même currentUser que create/update/delete ci-dessous).
     */
    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/types-documents/uo/{uoId}")
    public ResponseEntity<?> getTypeDocumentsByUo(@PathVariable Long uoId, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            List<TypeDocument> typeDocuments = typeDocumentService.getTypeDocumentsByUO(uoId, currentUser.getUser());
            return ResponseEntity.ok(typeDocumentMapper.toDtoList(typeDocuments));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body("Erreur lors de la récupération des types de documents de cet UO : " + e.getMessage());
        }
    }

    /**
     * POST /api/archiviste/types-documents/create
     * Gestion des types de documents réservée aux ARCHIVISTE de leur propre UO —
     * ni ADMIN ni ADMIN_UO n'y ont accès (voir
     * UniteOrganisationnelleService.estArchivisteDeUO, qui applique la
     * vérification d'autorité réelle dans TypeDocumentService).
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/types-documents/create")
    public ResponseEntity<?> createTypeDocument(@RequestBody TypeDocumentDto dto, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            TypeDocumentDto result = typeDocumentService.createTypeDocument(dto, currentUser.getUser());
            return ResponseEntity.ok(result);
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest().body(buildError("Erreur serveur lors de la création du type de document: " + e.getMessage()));
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/{id}")
    public ResponseEntity<?> updateTypeDocument(@PathVariable Long id, @RequestBody TypeDocumentDto dto, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            return ResponseEntity.ok(typeDocumentService.updateTypeDocument(id, dto, currentUser.getUser()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la mise à jour du type de document: " + e.getMessage()));
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/renommer/{id}")
    public ResponseEntity<?> renommerTypeDocument(@PathVariable Long id, @RequestBody String nom, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            return ResponseEntity.ok(typeDocumentService.renommerTypeDocument(id, nom, currentUser.getUser()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors du renommage du type de document: " + e.getMessage()));
        }
    }

    /**
     * Réinitialise les regex d'extraction du type : le prochain document
     * déposé pour ce type régénérera automatiquement des regex fraîches.
     * À utiliser si le premier document ayant servi de base était un mauvais
     * candidat (scan flou, valeurs atypiques...).
     */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/{id}/reset-regex")
    public ResponseEntity<?> resetRegex(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            typeDocumentService.resetRegex(id, currentUser.getUser());
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("message", "Regex réinitialisées — elles seront régénérées au prochain document de ce type");
            return ResponseEntity.ok(response);
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la réinitialisation des regex : " + e.getMessage()));
        }
    }

    /**
     * POST /api/archiviste/types-documents/{id}/sort-final
     * Body : "CONSERVER" | "DETRUIRE" | "TRIER" (voir document.entite.SortFinal).
     * Contrairement à updateTypeDocument, modifiable même si des documents sont
     * déjà rattachés — voir TypeDocumentService.modifierSortFinal pour la raison.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/types-documents/{id}/sort-final")
    public ResponseEntity<?> modifierSortFinal(@PathVariable Long id, @RequestBody String sortFinal,
                                                @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            TypeDocumentDto result = typeDocumentService.modifierSortFinal(id, sortFinal, currentUser.getUser());
            return ResponseEntity.ok(result);
        }
        catch (BusinessException | AccessDeniedException e)
        {
            return ResponseEntity.badRequest().body(buildError("Erreur : " + e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la modification du sort final : " + e.getMessage()));
        }
    }

    /**
     * PUT /api/archiviste/types-documents/{id}/delai-grace
     * Body : nombre de jours (1 à 365), ou absent/null pour revenir au défaut (6 jours). Modifiable même
     * si des documents sont rattachés — voir TypeDocumentService.modifierDelaiGrace.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/{id}/delai-grace")
    public ResponseEntity<?> modifierDelaiGrace(@PathVariable Long id, @RequestBody(required = false) Long jours,
                                                 @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            return ResponseEntity.ok(typeDocumentService.modifierDelaiGrace(id, jours, currentUser.getUser()));
        }
        catch (BusinessException | AccessDeniedException e)
        {
            return ResponseEntity.badRequest().body(buildError("Erreur : " + e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la modification du délai de grâce : " + e.getMessage()));
        }
    }

    /**
     * PUT /api/archiviste/types-documents/{id}/signature — signature attendue du responsable d'unité (aucune, facultative,
     * obligatoire), mode et emplacement proposé. Modifiable même avec des documents : voir TypeDocumentService.modifierSignature.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/{id}/signature")
    public ResponseEntity<?> modifierSignature(@PathVariable Long id, @RequestBody TypeDocumentDto reglage,
                                                @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            return ResponseEntity.ok(typeDocumentService.modifierSignature(id, reglage, currentUser.getUser()));
        }
        catch (BusinessException | AccessDeniedException e)
        {
            return ResponseEntity.badRequest().body(buildError(e.getMessage()));
        }
    }

    /**
     * Corrige manuellement les regex d'extraction d'un type — pour quand une
     * regex générée automatiquement se trompe systématiquement, sans avoir à
     * réinitialiser (et donc attendre un nouveau document) via reset-regex.
     * Body : { "NomChamp": "regex", ... } — un champ par métadonnée du type.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types-documents/{id}/regex")
    public ResponseEntity<?> modifierRegex(@PathVariable Long id, @RequestBody Map<String, String> regexMap,
                                            @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            TypeDocumentDto result = typeDocumentService.modifierRegex(id, regexMap, currentUser.getUser());
            return ResponseEntity.ok(result);
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la modification des regex : " + e.getMessage()));
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @DeleteMapping("/types-documents/{id}")
    public ResponseEntity<?> deleteTypeDocumentById(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            typeDocumentService.deleteTypeDocumentById(id, currentUser.getUser());
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("message", "Type de document supprimé avec succès");
            return ResponseEntity.ok(response);
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la suppression du type de document: " + e.getMessage()));
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @DeleteMapping("/types-documents/delete-list")
    public ResponseEntity<?> deleteListTypeDocuments(@RequestBody List<Long> ids, @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            typeDocumentService.deleteListTypeDocumentBestEffort(ids, currentUser.getUser());
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("message", "Types de documents supprimés avec succès");
            return ResponseEntity.ok(response);
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(buildError("Erreur lors de la suppression des types de documents : " + e.getMessage()));
        }
    }

    /** Corps JSON {"message": ...} attendu par le client (error.response.data.message). */
    private Map<String, Object> buildError(String message)
    {
        return Map.of("message", message);
    }

    // ═══════════════════════════════════════════════════════════════════
    // Upload unitaire — Phase 1 : OCR Preview
    // ═══════════════════════════════════════════════════════════════════

    /**
     * POST /api/archiviste/ocr-preview
     * Lance l'OCR sur un fichier et retourne les suggestions de métadonnées.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/ocr-preview")
    public ResponseEntity<OcrPreviewResponseDto> ocrPreview(
        @RequestParam("file") MultipartFile file,
        @RequestParam("typeDocumentId") Long typeDocumentId,
        @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        if (file.isEmpty())
        {
            return ResponseEntity.badRequest()
                .body(OcrPreviewResponseDto.builder()
                    .message("Fichier vide")
                    .build());
        }

        try
        {
            OcrSessionCache.OcrSessionData sessionData = documentOcrService.processOcrPreview(
                file, typeDocumentId, currentUser.getUser());

            UUID sessionId = ocrSessionCache.storeSession(sessionData);

            return ResponseEntity.ok(OcrPreviewResponseDto.builder()
                .sessionId(sessionId.toString())
                .metaDataSuggestions(sessionData.suggestions)
                .message(determinePhase1Message(sessionData))
                .documentSimilaire(sessionData.documentSimilaire)
                .avertissements(sessionData.avertissements.isEmpty() ? null : sessionData.avertissements)
                .build());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(OcrPreviewResponseDto.builder().message(e.getMessage()).build());
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(OcrPreviewResponseDto.builder()
                    .message("Erreur lors de l'OCR : " + e.getMessage())
                    .build());
        }
    }

    /**
     * GET /api/archiviste/ocr-preview/{sessionId}/pdf
     *
     * Expose le PDF/A déjà généré pendant la Phase 1 OCR (voir
     * DocumentOcrService.processOcrPreview) — pour l'aperçu du document à
     * l'écran de validation, à côté des champs de métadonnées. Aucune
     * conversion supplémentaire : ce sont les octets déjà en mémoire dans la
     * session, quel que soit le format d'origine (Word, Excel, image...) —
     * LibreOffice les a déjà uniformisés en PDF avant l'OCR.
     */
    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/ocr-preview/{sessionId}/pdf")
    public ResponseEntity<byte[]> ocrPreviewPdf(@PathVariable String sessionId)
    {
        UUID id;
        try
        {
            id = UUID.fromString(sessionId);
        }
        catch (IllegalArgumentException e)
        {
            return ResponseEntity.badRequest().build();
        }

        OcrSessionCache.OcrSessionData data = ocrSessionCache.getSession(id);
        if (data == null || data.pdfABytes == null)
        {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .body(data.pdfABytes);
    }

    // ═══════════════════════════════════════════════════════════════════
    // Upload unitaire — Phase 2 : Finalisation
    // ═══════════════════════════════════════════════════════════════════

    /**
     * POST /api/archiviste/finalize-upload
     * Valide les métadonnées et crée le Document définitif.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/finalize-upload")
    public ResponseEntity<?> finalizeUpload(
        @RequestBody FinalizeUploadRequestDto request,
        @AuthenticationPrincipal UserDetails userDetails)
    {
        if (request.getSessionId() == null || request.getSessionId().isBlank())
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("SESSION_INVALID", "Session ID invalide"));
        }

        try
        {
            DocumentUploadResultDto result = documentUploadeService.finalizeUpload(request, userDetails);
            return ResponseEntity.ok(result);
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(buildErrorResponse("ACCESS_DENIED", e.getMessage()));
        }
        catch (BusinessException e)
        {
            if (e.getMessage().contains("Session expirée"))
            {
                return ResponseEntity.badRequest()
                    .body(buildErrorResponse("SESSION_EXPIRED", e.getMessage()));
            }
            else if (e.getMessage().contains("Validation"))
            {
                return ResponseEntity.badRequest()
                    .body(buildErrorResponse("VALIDATION_ERROR", e.getMessage()));
            }
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("BUSINESS_ERROR", e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(buildErrorResponse("INTERNAL_ERROR",
                    "Erreur serveur : " + e.getMessage()));
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Bulk same-type — Phase 1 : OCR Preview sur N fichiers
    // ═══════════════════════════════════════════════════════════════════

    /**
     * POST /api/archiviste/docs/bulk/same-type/ocr-preview
     *
     * Reçoit N fichiers du même type et lance l'OCR Phase 1 sur chacun.
     * Retourne une liste de sessionId + suggestions, une par fichier.
     * Le client affiche les suggestions, permet la correction, puis appelle
     * /bulk/same-type/finalize avec les métadonnées validées.
     *
     * multipart/form-data :
     *   - files[]        : les fichiers à archiver
     *   - typeDocumentId : ID du type commun à tous les fichiers
     *   - uploadedById   : UUID de l'utilisateur connecté
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping(value = "/docs/bulk/same-type/ocr-preview",
                 consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> bulkSameTypeOcrPreview(
        @RequestPart("files") List<MultipartFile> files,
        @RequestParam("typeDocumentId") Long typeDocumentId,
        @RequestParam(value = "uploadedById", required = false) UUID uploadedById,
        @AuthenticationPrincipal UserDetails userDetails)
    {
        if (files == null || files.isEmpty())
        {
            return ResponseEntity.badRequest().body("Aucun fichier fourni");
        }

        try
        {
            BulkOcrPreviewResponseDto response =
                bulkUploadSameTypeService.startOcrPreview(files, typeDocumentId,
                    documentUploadeService.archivisteConnecte(userDetails, uploadedById));
            return ResponseEntity.ok(response);
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(buildErrorResponse("ACCESS_DENIED", e.getMessage()));
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("BUSINESS_ERROR", e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(buildErrorResponse("INTERNAL_ERROR",
                    "Erreur OCR bulk : " + e.getMessage()));
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Bulk same-type — Phase 1 (source distante) : import via lien web
    // ═══════════════════════════════════════════════════════════════════

    /**
     * POST /api/archiviste/docs/bulk/same-type/web/preview
     *
     * Découvre les fichiers derrière un lien SANS les télécharger : si le lien
     * pointe directement sur un fichier, retourne ce fichier seul ; si c'est une
     * page web, en extrait les liens vers des documents (PDF, Word, Excel,
     * images...). Le client affiche cette liste pour confirmation avant
     * d'appeler /web/ocr-preview.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/docs/bulk/same-type/web/preview")
    public ResponseEntity<?> bulkSameTypeWebPreview(@RequestBody WebImportPreviewRequestDto requete,
                                                    @AuthenticationPrincipal UserDetailsImpl currentUser)
    {
        try
        {
            WebImportPreviewResponseDto response = webImportService.previewer(requete, currentUser.getUser());
            return ResponseEntity.ok(response);
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("BUSINESS_ERROR", e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(buildErrorResponse("INTERNAL_ERROR",
                    "Erreur lors de l'analyse du lien : " + e.getMessage()));
        }
    }

    /**
     * POST /api/archiviste/docs/bulk/same-type/web/ocr-preview
     *
     * Télécharge uniquement les fichiers confirmés par le client sur l'aperçu
     * ci-dessus, puis leur applique exactement le même traitement OCR Phase 1
     * que les autres sources. Retourne le même BulkOcrPreviewResponseDto — le
     * client enchaîne ensuite sur /bulk/same-type/finalize, inchangé.
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/docs/bulk/same-type/web/ocr-preview")
    public ResponseEntity<?> bulkSameTypeOcrPreviewFromWeb(@RequestBody WebImportOcrRequestDto requete,
        @AuthenticationPrincipal UserDetails userDetails)
    {
        try
        {
            BulkOcrPreviewResponseDto response = bulkUploadSameTypeService.startOcrPreviewFromWeb(requete,
                documentUploadeService.archivisteConnecte(userDetails, requete.getUploadedById()));
            return ResponseEntity.ok(response);
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(buildErrorResponse("ACCESS_DENIED", e.getMessage()));
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("BUSINESS_ERROR", e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(buildErrorResponse("INTERNAL_ERROR",
                    "Erreur import lien web : " + e.getMessage()));
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Bulk same-type — Phase 2 : Finalisation après validation client
    // ═══════════════════════════════════════════════════════════════════

    /**
     * POST /api/archiviste/docs/bulk/same-type/finalize
     *
     * Finalise chaque document après validation des métadonnées par le client.
     * Appelle DocumentUploadeService.finalizeUpload() pour chacun —
     * identique à l'upload unitaire, appliqué en batch.
     *
     * Body JSON (BulkFinalizeRequestDto) :
     * {
     *   "requests": [
     *     {
     *       "sessionId": "uuid-aaa",
     *       "documentUploadDto": { "titre": "...", "access": "PRIVE", ... },
     *       "metaDataValidated": [
     *         { "nom": "Date", "valeur": "2024-01-15", "typeValeur": "DATE" },
     *         ...
     *       ]
     *     },
     *     ...
     *   ]
     * }
     */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/docs/bulk/same-type/finalize")
    public ResponseEntity<?> bulkSameTypeFinalize(
        @RequestBody BulkFinalizeRequestDto bulkRequest,
        @AuthenticationPrincipal UserDetails userDetails)
    {
        if (bulkRequest.getRequests() == null || bulkRequest.getRequests().isEmpty())
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("INVALID_REQUEST",
                    "La liste des requêtes de finalisation est vide"));
        }

        try
        {
            BulkUploadReportDto report = bulkUploadSameTypeService.finalizeAll(bulkRequest, userDetails);
            return ResponseEntity.ok(report);
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(buildErrorResponse("ACCESS_DENIED", e.getMessage()));
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest()
                .body(buildErrorResponse("BUSINESS_ERROR", e.getMessage()));
        }
        catch (Exception e)
        {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(buildErrorResponse("INTERNAL_ERROR",
                    "Erreur finalisation bulk : " + e.getMessage()));
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Utilisateurs
    // ═══════════════════════════════════════════════════════════════════

    /**
     * GET /api/archiviste/uo/{id}/users
     * Liste les utilisateurs de l'UO donnée. Volontairement PAS utilisé pour
     * le choix des membres d'un groupe d'accès (voir getCandidatsGroupe
     * ci-dessous) : ne renvoie que les collègues de l'UO, jamais les ADMIN
     * globaux — c'était historiquement l'endpoint utilisé pour ça, ce qui
     * excluait à tort tout ADMIN global n'étant pas lui-même membre de cette
     * UO. Conservé pour un usage plus générique (afficher les utilisateurs
     * d'une UO, sans intention de leur donner accès à un document privé).
     */
    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/uo/{id}/users")
    public ResponseEntity<?> getUserByUO(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(userService.getUsersByUO(id, principal.getUser()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body("Erreur récupération utilisateurs : " + e.getMessage());
        }
    }

    /**
     * GET /api/archiviste/uo/{id}/candidats-groupe
     * Utilisateurs proposables comme membres d'un groupe d'accès (document ou
     * dossier privé) À LA CRÉATION — collègues de l'UO donnée, PLUS tous les
     * ADMIN globaux (voir UserService.getCandidatsGroupeAccesPourUO et
     * UniteOrganisationnelleService.getCandidatsGroupeAcces pour la règle
     * partagée avec GestionGroupe/GestionGroupeDossier, utilisés eux APRÈS la
     * création).
     */
    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/uo/{id}/candidats-groupe")
    public ResponseEntity<?> getCandidatsGroupe(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(userService.getCandidatsGroupeAccesPourUO(id, principal.getUser()));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body("Erreur récupération des candidats au groupe : " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Helpers privés
    // ═══════════════════════════════════════════════════════════════════

    private String determinePhase1Message(OcrSessionCache.OcrSessionData sessionData)
    {
        if (sessionData.suggestions != null && !sessionData.suggestions.isEmpty())
        {
            return "✅ Métadonnées pré-remplies via analyse OCR. "
                + "Veuillez vérifier et corriger avant d'archiver.";
        }
        else if (!sessionData.regexAlreadyGenerated)
        {
            // Premier document de ce type : pas de règle d'extraction encore
            // générée, donc aucune suggestion possible — c'est normal, pas une
            // erreur d'OCR. La règle sera créée automatiquement après validation.
            return "ℹ️ Premier document de ce type : aucune règle d'extraction "
                + "n'existe encore. Veuillez remplir les métadonnées manuellement — "
                + "une règle sera générée automatiquement pour les prochains documents.";
        }
        else if (sessionData.extractedText != null && !sessionData.extractedText.isBlank())
        {
            return "⚠️ Le texte extrait ne correspond à aucune règle d'extraction "
                + "existante. Veuillez vérifier et remplir les champs manuellement.";
        }
        return "ℹ️ Analyse OCR terminée. Veuillez remplir les métadonnées.";
    }

    private Map<String, Object> buildErrorResponse(String errorCode, String message)
    {
        Map<String, Object> response = new HashMap<>();
        response.put("error", errorCode);
        response.put("message", message);
        response.put("timestamp", System.currentTimeMillis());
        return response;
    }
}