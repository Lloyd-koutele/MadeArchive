package made.archive.signature.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.service.AuditLogService;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.conversion.exception.PdfAConversionException;
import made.archive.conversion.service.PdfAConversionService;
import made.archive.cryptographie.service.AutoriteCertificationService;
import made.archive.cryptographie.service.AutoriteCertificationService.IdentiteSignature;
import made.archive.cryptographie.service.SignaturePdfService;
import made.archive.cryptographie.service.SignaturePdfService.Apparence;
import made.archive.document.dto.DocumentUploadDto;
import made.archive.document.dto.DocumentUploadResultDto;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.EtatSignature;
import made.archive.document.entite.ModeSignature;
import made.archive.document.entite.TypeAccess;
import made.archive.document.service.DocumentUploadeService;
import made.archive.document.service.DocumentUploadeService.OptionsArchivage;
import made.archive.integrite.service.HashService;
import made.archive.notification.entite.NotificationType;
import made.archive.ocr.service.OcrSessionCache.OcrSessionData;
import made.archive.signature.dto.SignatureDtos.Placement;
import made.archive.signature.entite.DemandeSignature;
import made.archive.signature.entite.GenreEvenement;
import made.archive.signature.entite.SignatureDocument;
import made.archive.signature.entite.StatutDemande;
import made.archive.signature.repository.DemandeSignatureRepository;
import made.archive.signature.repository.SignatureDocumentRepository;
import made.archive.signature.service.PerimetreSignatureService.Signataire;
import made.archive.utilisateur.entite.User;

/**
 * Signature d'un document par le responsable de son unité.
 *
 * Trois temps : la demande est réservée ; le PDF est signé puis recontrôlé, hors de toute transaction ; le document signé est
 * archivé et, DANS LA MÊME transaction, la demande est close. Une panne à n'importe quel moment laisse donc soit une demande
 * à signer, soit un document signé et archivé, jamais les deux ni aucun des deux.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignatureResponsableService
{
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm").withZone(ZoneId.systemDefault());

    private final DemandeSignatureService demandeService;
    private final DemandeSignatureRepository demandes;
    private final SignatureDocumentRepository signatures;
    private final PerimetreSignatureService perimetres;
    private final SignatureManuscriteService images;
    private final ZoneAttenteService zoneAttente;
    private final AutoriteCertificationService autorite;
    private final SignaturePdfService signaturePdf;
    private final PdfAConversionService pdfA;
    private final HashService empreintes;
    private final DocumentUploadeService archivage;
    private final AuditLogService audit;
    private final TransactionTemplate transaction;
    private final EntityManager em;

    /**
     * L'identité du signataire doit avoir été confirmée avant (voir ConfirmationIdentiteService).
     *
     * @param placement position de l'image choisie par le responsable ; null = celle du type de document
     * @return l'identifiant du document archivé et signé
     */
    public UUID signer(UUID demandeId, User signataire, Placement placement, boolean parLot)
    {
        UUID jeton = UUID.randomUUID();
        DemandeSignature demande = reserver(demandeId, signataire, jeton, parLot);
        try
        {
            return signerReservee(demande, signataire, placement, jeton, parLot);
        }
        catch (RuntimeException e)
        {
            String raison = e instanceof BusinessException || e instanceof AccessDeniedException
                ? e.getMessage() : "Erreur technique pendant la signature";
            log.warn("[Signature] Demande {} non signée : {}", demandeId, e.getMessage(), e instanceof BusinessException ? null : e);
            liberer(demandeId, jeton, raison);
            audit.log(signataire, AuditAction.SIGNATURE_ECHOUEE, AuditCible.DEMANDE_SIGNATURE, demandeId.toString(),
                demande.getUniteOrganisationnelle().getId(), "Signature du document \"" + demande.getTitre() + "\" échouée : " + raison, false);
            throw e instanceof AccessDeniedException ? e : new BusinessException(raison, e);
        }
    }

    private DemandeSignature reserver(UUID id, User signataire, UUID jeton, boolean parLot)
    {
        return transaction.execute(tx ->
        {
            DemandeSignature d = demandeService.verrouiller(id);
            DemandeSignatureService.exiger(d, StatutDemande.EN_ATTENTE);
            demandeService.exigerSignataire(d, signataire);
            if (parLot && !d.getTypeDocument().isSignatureLotAutorise())
            {
                throw new BusinessException("Ce type de document se signe un par un");
            }
            d.setStatut(StatutDemande.EN_COURS);
            d.setJeton(jeton);
            d.setEnCoursDepuis(Instant.now());
            demandes.saveAndFlush(d);
            return demandes.findCompleteById(id).orElseThrow();
        });
    }

    private void liberer(UUID id, UUID jeton, String raison)
    {
        transaction.executeWithoutResult(tx ->
        {
            // Ce que la tentative ratée a laissé dans la session de persistance ne doit pas être réécrit.
            em.clear();
            DemandeSignature d = demandeService.verrouiller(id);
            if (d.getStatut() == StatutDemande.EN_COURS && jeton.equals(d.getJeton()))
            {
                d.setStatut(StatutDemande.EN_ATTENTE);
                d.setJeton(null);
                d.setEnCoursDepuis(null);
                d.setDerniereErreur(raison);
                demandes.save(d);
            }
        });
    }

    private UUID signerReservee(DemandeSignature d, User signataire, Placement placement, UUID jeton, boolean parLot)
    {
        Signataire habilitation = DemandeSignatureService.signataire(perimetres.charger(), d, signataire.getId());
        if (habilitation == null)
        {
            throw new AccessDeniedException("Vous n'êtes plus le responsable chargé de signer ce document");
        }
        if (!d.isObligatoire() && (d.getDocument().getStatus() != DocumentStatus.ACTIVE || !d.getDocument().isDerniereVersion()))
        {
            throw new BusinessException("Ce document a été remplacé, supprimé ou n'est plus disponible : il n'y a plus rien à signer");
        }
        byte[] original = demandeService.octets(d);
        String empreinteAvant = empreintes.calculateFromBytes(original);
        if (!empreinteAvant.equals(d.getPdfaSha256()))
        {
            throw new BusinessException("Le fichier n'est plus identique à celui qui a été proposé à la signature : signature refusée");
        }

        boolean avecImage = d.getTypeDocument().getSignatureMode() == ModeSignature.NUMERIQUE_IMAGE;
        User personne = habilitation.personne();
        String nom = DemandeSignatureService.nomDe(personne);
        Instant date = Instant.now();
        Apparence apparence = avecImage
            ? apparence(d, placement, signataire.getId(), List.of("Signé numériquement par " + nom, habilitation.fonction(), "Le " + DATE.format(date)))
            : null;

        IdentiteSignature identite = autorite.identiteDe(personne.getId(), personne.getPrenom(), personne.getNom(), habilitation.unite());
        byte[] signe = signaturePdf.signer(original, identite, nom, habilitation.fonction(), date, apparence);
        try
        {
            pdfA.verifierToujoursConforme(signe, d.getTitre());
        }
        catch (PdfAConversionException e)
        {
            throw new BusinessException("Le document signé ne respecte plus le format d'archivage PDF/A : signature annulée", e);
        }
        String empreinteSignee = empreintes.calculateFromBytes(signe);

        DocumentUploadResultDto archive = archiver(d, signe, empreinteSignee, document ->
        {
            DemandeSignature x = demandeService.verrouiller(d.getId());
            if (x.getStatut() != StatutDemande.EN_COURS || !jeton.equals(x.getJeton()))
            {
                // Réservation perdue (traitement resté bloqué puis repris ailleurs) : tout est annulé, rien n'est signé deux fois.
                throw new BusinessException("Ce document a été traité par une autre opération : cette signature est annulée");
            }
            User acteur = demandeService.utilisateur(personne.getId());
            SignatureDocument s = new SignatureDocument();
            s.setDocumentId(document.getId());
            s.setDemandeId(x.getId());
            s.setSignataireId(acteur.getId());
            s.setSignataireNom(nom);
            s.setFonction(tronquer(habilitation.fonction(), 300));
            s.setCertificatId(identite.certificatId());
            s.setEmpreinteAvant(empreinteAvant);
            s.setEmpreinteSignee(empreinteSignee);
            s.setAvecImage(avecImage);
            s.setParLot(parLot);
            s.setSigneeLe(date);
            signatures.save(s);
            demandeService.tracer(x, GenreEvenement.SIGNATURE, acteur, parLot ? "Signé par lot" : null, empreinteSignee);
            demandeService.clore(x, StatutDemande.SIGNEE);
            x.setDocumentSigne(document);
            demandes.save(x);
        });

        // Le document est archivé : ce qui suit ne peut plus le remettre en cause.
        if (d.isObligatoire())
        {
            zoneAttente.supprimer(d.getCleStockage());
        }
        audit.log(signataire, AuditAction.DOCUMENT_SIGNE, AuditCible.DOCUMENT, archive.getDocumentId().toString(),
            d.getUniteOrganisationnelle().getId(), "Document \"" + d.getTitre() + "\" signé " + (parLot ? "par lot " : "") + "par "
                + signataire.getEmail() + " (" + habilitation.fonction() + "), certificat "
                + identite.certificat().getSerialNumber().toString(16) + " — SHA-256 PDF/A signé : " + empreinteSignee, true);
        if (!parLot)
        {
            demandeService.notifier(List.of(d.getDeposant()), NotificationType.SIGNATURE_EFFECTUEE,
                "Le document \"" + d.getTitre() + "\" que vous avez déposé a été signé par " + nom + ".");
        }
        return archive.getDocumentId();
    }

    private Apparence apparence(DemandeSignature d, Placement choisi, UUID signataireId, List<String> lignes)
    {
        byte[] image = images.image(signataireId).orElseThrow(() -> new BusinessException(
            "Ce type de document demande votre signature manuscrite : enregistrez-la d'abord dans « Ma signature »"));
        Placement p = choisi != null ? choisi : DemandeSignatureService.placementDe(d.getTypeDocument());
        verifier(p);
        return new Apparence(image, p.page(), p.x(), p.y(), p.largeur(), p.hauteur(), lignes);
    }

    static void verifier(Placement p)
    {
        for (double v : new double[] { p.x(), p.y(), p.largeur(), p.hauteur() })
        {
            if (Double.isNaN(v) || v < 0 || v > 1)
            {
                throw new BusinessException("Emplacement de signature invalide");
            }
        }
        if (p.largeur() < 0.03 || p.hauteur() < 0.015 || p.x() + p.largeur() > 1.001 || p.y() + p.hauteur() > 1.001)
        {
            throw new BusinessException("La signature sort de la page ou est trop petite : déplacez-la");
        }
    }

    private DocumentUploadResultDto archiver(DemandeSignature d, byte[] signe, String empreinteSignee,
        java.util.function.Consumer<Document> dansLaTransaction)
    {
        OcrSessionData session = demandeService.sessionDe(d, signe);
        session.pdfaSha256 = empreinteSignee;
        OptionsArchivage options = new OptionsArchivage(false, !d.isObligatoire(), d.getUniteOrganisationnelle().getId(),
            EtatSignature.SIGNE, dansLaTransaction);
        if (d.isObligatoire())
        {
            return archivage.archiver(demandeService.contenu(d).requete(), session, d.getDeposant().getId(), options);
        }

        // Facultative : la copie signée devient la version suivante du document déjà archivé, avec les mêmes informations.
        return archiverVersionSignee(d, session, empreinteSignee, options);
    }

    private DocumentUploadResultDto archiverVersionSignee(DemandeSignature d, OcrSessionData session, String empreinteSignee,
        OptionsArchivage options)
    {
        UUID[] archiviste = new UUID[1];
        FinalizeUploadRequestDto requete = transaction.execute(tx ->
        {
            Document doc = demandes.findCompleteById(d.getId()).orElseThrow().getDocument();
            DocumentUploadDto dto = new DocumentUploadDto();
            dto.setTitre(doc.getTitre());
            dto.setAccess(doc.getAccess());
            dto.setTypeDocumentId(doc.getTypeDocument().getId());
            dto.setUploadedById(doc.getUploadedBy().getId());
            dto.setIntegrityLevel(doc.getIntegrityLevel());
            dto.setDocumentPrecedentId(doc.getId());
            if (doc.getAccess() == TypeAccess.PRIVE && doc.getGroupe() != null)
            {
                dto.setGroupeMembresIds(doc.getGroupe().getMembres().stream().map(User::getId).toList());
            }
            archiviste[0] = doc.getUploadedBy().getId();
            session.typeDocumentId = doc.getTypeDocument().getId();
            session.texteNormaliseSha256 = doc.getTexteNormaliseSha256();
            return new FinalizeUploadRequestDto(null, dto, DemandeSignatureService.metaData(doc));
        });
        session.originalFilename = nomDeFichier(d.getTitre());
        // Le fichier source de cette version est le PDF signé lui-même.
        session.originalSha256 = empreinteSignee;
        return archivage.archiver(requete, session, archiviste[0], options);
    }

    private static String nomDeFichier(String titre)
    {
        return tronquer(titre.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_"), 100) + ".pdf";
    }

    private static String tronquer(String texte, int max)
    {
        return texte.length() <= max ? texte : texte.substring(0, max);
    }
}
