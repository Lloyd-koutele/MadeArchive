package made.archive.integrite.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.commun.config.AppProperties;
import made.archive.integrite.dto.AttestationDto;
import made.archive.integrite.dto.RapportVerificationDto;
import made.archive.integrite.entite.Attestation;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.cryptographie.service.SignaturePdfService;
import made.archive.cryptographie.service.SignaturePdfService.SignatureConstatee;
import made.archive.document.entite.Document;
import made.archive.document.entite.EtatSignature;
import made.archive.document.entite.DocumentStatus;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.integrite.repository.AttestationRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;

import made.archive.document.service.DocumentService;
@Slf4j
@Service
@RequiredArgsConstructor
public class AttestationService
{
    /** Durée de vie d'une attestation — voir Javadoc de l'entité Attestation. */
    private static final long VALIDITE_JOURS = 2;

    private final AttestationRepository attestationRepository;
    private final UserRepository userRepository;
    private final DocumentService documentService;
    private final AttestationPdfService attestationPdfService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;
    private final VerificationDocumentService verificationDocumentService;
    private final SignaturePdfService signaturePdf;

    static final String VERDICT_DEGRADE = "DEGRADE";
    static final String MESSAGE_DOCUMENT_CORROMPU = "L'intégrité de ce document n'est plus confirmée : aucune attestation "
        + "ne peut être émise ni consultée. Signalez-le à un administrateur.";
    static final String MESSAGE_DOCUMENT_INTROUVABLE = "Le fichier de ce document est introuvable dans le stockage : aucune "
        + "attestation ne peut être émise ni consultée tant qu'il n'a pas été retrouvé. Signalez-le à un administrateur.";

    /**
     * Refuse l'émission si l'intégrité n'est pas confirmée. Les détails d'une altération (qui peut révéler une
     * intrusion dans la base) ne sont pas donnés à l'utilisateur : le rapport complet et l'alerte aux administrateurs
     * relèvent de la vérification instantanée et du contrôle de nuit.
     *
     * @return true si l'émission est permise mais que la vérification n'a pu s'appuyer sur aucune preuve indépendante
     */
    private boolean verifierAvantEmission(RapportVerificationDto rapport, Document doc)
    {
        String verdict = rapport.getVerdict();
        if (RapportVerificationDto.CONFORME.equals(verdict))
        {
            return rapport.isDegrade();
        }
        if (RapportVerificationDto.NON_VERIFIABLE.equals(verdict))
        {
            log.warn("[Attestation] Émission refusée pour {} : intégrité non vérifiable ({})", doc.getId(), rapport.getConclusion());
            throw new BusinessException("Attestation impossible pour le moment : l'intégrité du document n'a pas pu être "
                + "vérifiée (stockage ou clé de chiffrement indisponible). Réessayez plus tard.");
        }
        log.warn("[Attestation] Émission refusée pour {} : {} ({})", doc.getId(), verdict, rapport.getConclusion());
        throw new BusinessException("Attestation impossible : l'intégrité de ce document n'est pas confirmée. "
            + "Signalez-le à un administrateur.");
    }

    /**
     * Crée toujours une NOUVELLE attestation indépendante — jamais de
     * réutilisation, même si d'autres sont encore valides pour ce même
     * document (voir Javadoc de l'entité Attestation).
     */
    @Transactional
    public AttestationDto genererNouvelle(UUID documentId, UserDetails userDetails)
    {
        Document doc = documentService.resolveDocumentPourAttestation(documentId, userDetails);
        if (doc.getStatus() == DocumentStatus.CORRUPTED)
        {
            throw new BusinessException(MESSAGE_DOCUMENT_CORROMPU);
        }
        if (doc.getStatus() == DocumentStatus.MISSING)
        {
            throw new BusinessException(MESSAGE_DOCUMENT_INTROUVABLE);
        }

        User user = userRepository.findByEmail(userDetails.getUsername())
            .orElseThrow(() -> new BusinessException("Utilisateur introuvable"));

        // Une attestation certifie à un tiers que le fichier est intègre : on le vérifie VRAIMENT avant de l'émettre
        // (fichier relu et empreinte recalculée, signature du HSM, jeton d'horodatage, manifeste), au lieu de recopier
        // ce que dit la base. Le journal d'audit n'est pas parcouru : il ne concerne pas le document.
        RapportVerificationDto rapport = verificationDocumentService.verifier(documentId, userDetails, false);
        boolean degradee = verifierAvantEmission(rapport, doc);

        LocalDateTime maintenant = LocalDateTime.now();
        Attestation attestation = new Attestation();
        attestation.setVerifieLe(maintenant);
        attestation.setVerdictVerification(degradee ? VERDICT_DEGRADE : RapportVerificationDto.CONFORME);
        attestation.setToken(genererToken());
        attestation.setDocument(doc);
        attestation.setGenerePar(user);
        attestation.setGenereLe(maintenant);
        attestation.setExpireLe(maintenant.plusDays(VALIDITE_JOURS));
        attestationRepository.save(attestation);

        auditLogService.log(user, AuditAction.ATTESTATION_GENEREE, AuditCible.DOCUMENT,
            documentId.toString(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getId() : null,
            "Attestation d'archivage générée pour \"" + doc.getTitre() + "\" par " + user.getEmail(),
            true);

        return versDto(attestation);
    }

    /**
     * Purge quotidienne des attestations expirées (voir
     * AttestationExpirationScheduler) — trace conservée dans le journal
     * d'audit avant chaque suppression.
     */
    @Transactional
    public void purgerAttestationsExpirees()
    {
        List<Attestation> expirees = attestationRepository.findByExpireLeBefore(LocalDateTime.now());
        for (Attestation attestation : expirees)
        {
            purgerAvecLog(attestation, "expiration du délai de " + VALIDITE_JOURS + " jours");
        }
    }

    private void purgerAvecLog(Attestation attestation, String raison)
    {
        Document doc = attestation.getDocument();
        auditLogService.log(null, AuditAction.ATTESTATION_PURGEE, AuditCible.DOCUMENT,
            doc.getId().toString(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getId() : null,
            "Attestation d'archivage purgée pour \"" + doc.getTitre() + "\" — " + raison,
            true);
        attestationRepository.delete(attestation);
    }

    @Transactional(readOnly = true)
    public byte[] genererPdfPourToken(String token)
    {
        Attestation attestation = resolveAttestationValide(token);
        Document doc = attestation.getDocument();

        // Le QR/lien imprimé sur l'attestation mène au DOCUMENT ORIGINAL
        // (page /attestation/{token}/document, voir AttestationDocumentPublique
        // côté frontend), jamais à cette attestation elle-même — décision
        // produit assumée : même un document PRIVÉ reste accessible via ce
        // jeton, exactement comme l'attestation l'est déjà (voir
        // AttestationPublicController). Le lien "/attestation/{token}" seul
        // (sans /document) reste réservé à la consultation de CETTE
        // attestation, utilisé par ex. par le bouton "Ouvrir" après génération
        // côté archiviste (voir AttestationDto.url) — jamais confondu avec celui-ci.
        String lien = "https://" + appProperties.getAppDomain() + "/attestation/" + token + "/document";

        AttestationPdfData data = new AttestationPdfData(
            doc.getTitre(),
            doc.getTypeDocument().getNom(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getNom() : null,
            doc.getCreateAt(),
            doc.getPdfaSha256(),
            doc.getData().stream()
                .map(dt -> new AttestationPdfData.MetaEntry(
                    dt.getMetaData() != null ? dt.getMetaData().getNom() : "Métadonnée",
                    dt.getValeur()))
                .toList(),
            doc.getUploadedBy().getPrenom() + " " + doc.getUploadedBy().getNom(),
            doc.getUploadedBy().getEmail(),
            doc.getUploadedBy().getTelephone(),
            lien,
            attestation.getVerifieLe(),
            VERDICT_DEGRADE.equals(attestation.getVerdictVerification()),
            signaturesDe(doc)
        );

        auditLogService.log(null, AuditAction.ATTESTATION_CONSULTEE_PUBLIQUEMENT,
            AuditCible.DOCUMENT, doc.getId().toString(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getId() : null,
            "Consultation publique de l'attestation du document \"" + doc.getTitre() + "\"",
            true);

        return attestationPdfService.genererPdf(data);
    }

    private List<String> signaturesDe(Document doc)
    {
        return doc.getEtatSignature() != EtatSignature.SIGNE ? List.of()
            : signaturePdf.verifier(documentService.lireBytesPdfAViaAttestation(doc)).stream()
                .map(SignatureConstatee::description).toList();
    }

    /**
     * Résout le document ORIGINAL derrière un jeton d'attestation valide —
     * pour AttestationPublicController (/{token}/document/view|download).
     * AUCUNE vérification de confidentialité ici (voir DocumentService.
     * lireBytesPdfAViaAttestation) : décision produit assumée, le jeton
     * donne accès au fichier même pour un document PRIVÉ.
     */
    @Transactional(readOnly = true)
    public Document resolveDocumentPourToken(String token)
    {
        Attestation attestation = resolveAttestationValide(token);
        Document doc = attestation.getDocument();

        auditLogService.log(null, AuditAction.DOCUMENT_VERIFICATION_PUBLIQUE,
            AuditCible.DOCUMENT, doc.getId().toString(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getId() : null,
            "Consultation publique du document original \"" + doc.getTitre() + "\" via son attestation",
            true);

        return doc;
    }

    /** Lève si le jeton est inconnu, le document supprimé ou détecté corrompu, ou l'attestation expirée. */
    private Attestation resolveAttestationValide(String token)
    {
        Attestation attestation = attestationRepository.findByToken(token)
            .orElseThrow(() -> new BusinessException("Attestation introuvable"));

        Document doc = attestation.getDocument();
        if (doc.getStatus() == DocumentStatus.DELETED)
        {
            throw new BusinessException("Ce document a été supprimé");
        }
        if (doc.getStatus() == DocumentStatus.CORRUPTED)
        {
            throw new BusinessException(MESSAGE_DOCUMENT_CORROMPU);
        }
        if (doc.getStatus() == DocumentStatus.MISSING)
        {
            throw new BusinessException(MESSAGE_DOCUMENT_INTROUVABLE);
        }
        if (attestation.getExpireLe().isBefore(LocalDateTime.now()))
        {
            throw new BusinessException("Cette attestation a expiré");
        }

        return attestation;
    }

    private AttestationDto versDto(Attestation attestation)
    {
        return AttestationDto.builder()
            .token(attestation.getToken())
            .url("https://" + appProperties.getAppDomain() + "/attestation/" + attestation.getToken())
            .build();
    }

    private String genererToken()
    {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
