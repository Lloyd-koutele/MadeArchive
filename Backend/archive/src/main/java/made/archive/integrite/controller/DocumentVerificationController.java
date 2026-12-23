package made.archive.integrite.controller;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable ;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.document.dto.DocumentMetadataDto;
import made.archive.integrite.dto.DocumentVerificationDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.document.entite.Document;
import made.archive.commun.exception.BusinessException;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.entite.DocumentStatus;
import made.archive.integrite.entite.FixityCheckResult;
import made.archive.integrite.repository.FixityCheckResultRepository;
import made.archive.integrite.service.PreuveIntegriteService;
import made.archive.audit.service.AuditLogService;

/**
 * Contrôleur PUBLIC pour vérifier l'authenticité des documents archivés
 * 
 * Endpoints :
 * - GET /api/public/verify/{documentId} → Vérifier une signature
 * - GET /api/public/documents/{documentId} → Obtenir métadonnées du document
 */
@Slf4j
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
public class DocumentVerificationController
{
    private final DocumentRepository documentRepository;
    private final PreuveIntegriteService preuveIntegriteService;
    private final FixityCheckResultRepository fixityCheckResultRepository;
    private final AuditLogService auditLogService;

    /**
     * Vérifie l'authenticité d'un document
     * 
     * Endpoint PUBLIC - Accessible à tous
     * 
     * @param documentId UUID du document à vérifier
     * @return Résultat de vérification (authentique / falsifié / erreur)
     */
    @GetMapping("/verify/{documentId}")
    public ResponseEntity<?> verifyDocument(@PathVariable String documentId)
    {
        try
        {
            UUID docId = UUID.fromString(documentId);
            
            // 1. Récupérer le document
            Document document = documentRepository.findById(docId)
                .orElseThrow(() -> new BusinessException("Document non trouvé : " + docId));

            // 2. Les preuves sont vérifiées avec les clés du HSM, les jetons d'horodatage ancrés et le manifeste
            //    verrouillé — jamais avec la clé publique stockée en base (qu'un accès à PostgreSQL permettrait
            //    de remplacer en même temps que l'empreinte et la signature).
            PreuveIntegriteService.VerificationPreuves preuves = preuveIntegriteService.verifierPreuves(document);

            Optional<FixityCheckResult> controle = fixityCheckResultRepository.findByDocumentId(docId);
            String dernierControle = controle
                .map(c -> " Dernier contrôle d'intégrité du fichier : " + c.getResult() + " le "
                    + c.getCheckedAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + ".")
                .orElse(" Le fichier n'a pas encore fait l'objet d'un contrôle d'intégrité.");
            String detail = String.join(" ; ", preuves.constats());

            boolean fichierCorrompu = document.getStatus() == DocumentStatus.CORRUPTED;
            boolean fichierIntrouvable = document.getStatus() == DocumentStatus.MISSING;

            String status;
            String message;
            boolean isValid;
            if (!preuves.verifiable())
            {
                isValid = false;
                status = "NON VÉRIFIABLE";
                message = "Aucune preuve de confiance n'a pu être consultée pour ce document. " + detail + ".";
            }
            else if (!preuves.authentique())
            {
                isValid = false;
                status = "FALSIFIÉ ✗";
                message = "Les preuves de ce document ne sont pas concordantes : " + detail + ".";
            }
            else if (fichierCorrompu)
            {
                isValid = false;
                status = "FICHIER CORROMPU ⚠";
                message = "Les preuves sont valides mais le fichier archivé a été détecté corrompu. " + detail + "."
                    + dernierControle;
            }
            else if (fichierIntrouvable)
            {
                isValid = false;
                status = "FICHIER INTROUVABLE ⚠";
                message = "Les preuves sont valides mais le fichier archivé est actuellement introuvable dans le "
                    + "stockage ; rien n'indique qu'il a été modifié. " + detail + "." + dernierControle;
            }
            else
            {
                isValid = true;
                status = "AUTHENTIQUE ✓";
                message = "Les preuves cryptographiques sont valides et concordantes. " + detail + "." + dernierControle;
            }

            log.info("[Verification] Document {} : {}", docId, status);

            // Acteur anonyme : endpoint public, accessible sans authentification.
            auditLogService.log(null, AuditAction.DOCUMENT_VERIFICATION_PUBLIQUE, AuditCible.DOCUMENT,
                docId.toString(),
                document.getUniteOrganisationnelle() != null ? document.getUniteOrganisationnelle().getId() : null,
                "Vérification publique d'authenticité du document \"" + document.getTitre() + "\" — " + status,
                isValid);

            DocumentVerificationDto.DocumentMetadata metadonnees = DocumentVerificationDto.DocumentMetadata.fromEntity(document);
            metadonnees.setPublicKey(preuveIntegriteService.clePubliqueDeConfiance(document).orElse(null));

            return ResponseEntity.ok(new DocumentVerificationDto(isValid, status, message, metadonnees));
        }
        catch (IllegalArgumentException e)
        {
            return ResponseEntity.badRequest()
                .body(new DocumentVerificationDto(false, "Erreur", "ID de document invalide", null));
        }
        catch (Exception e)
        {
            log.error("[Verification] Erreur : {}", e.getMessage());
            return ResponseEntity.internalServerError()
                .body(new DocumentVerificationDto(false, "Erreur serveur", e.getMessage(), null));
        }
    }

    /**
     * Obtient les métadonnées publiques d'un document
     * (pour vérification manuelle avec la clé publique)
     */
    @GetMapping("/documents/{documentId}")
    public ResponseEntity<?> getDocumentMetadata(@PathVariable String documentId)
    {
        try
        {
            UUID docId = UUID.fromString(documentId);
            
            Document document = documentRepository.findById(docId)
                .orElseThrow(() -> new BusinessException("Document non trouvé"));

            String publicKey = preuveIntegriteService.clePubliqueDeConfiance(document).orElse(null);

            return ResponseEntity.ok(new DocumentMetadataDto(
                document.getId(),
                document.getTitre(),
                document.getPdfaSha256(),
                publicKey,
                document.getPkiSignature(),
                document.getCreateAt(),
                document.getRetentionUntil()
            ));
        }
        catch (Exception e)
        {
            return ResponseEntity.badRequest()
                .body(Map.of("error", "Erreur : " + e.getMessage()));
        }
    }
}