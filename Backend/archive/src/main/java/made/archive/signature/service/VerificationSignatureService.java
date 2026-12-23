package made.archive.signature.service;

import java.util.List;
import java.util.UUID;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import made.archive.cryptographie.service.SignaturePdfService;
import made.archive.cryptographie.service.SignaturePdfService.SignatureConstatee;
import made.archive.document.entite.Document;
import made.archive.document.entite.EtatSignature;
import made.archive.document.service.DocumentService;
import made.archive.integrite.service.HashService;
import made.archive.signature.dto.SignatureDtos.Evenement;
import made.archive.signature.dto.SignatureDtos.SignatureVerifiee;
import made.archive.signature.dto.SignatureDtos.SignaturesDocument;
import made.archive.signature.entite.SignatureDocument;
import made.archive.signature.repository.DemandeSignatureRepository;
import made.archive.signature.repository.EvenementSignatureRepository;
import made.archive.signature.repository.SignatureDocumentRepository;

/** Signatures d'un document archivé, relues DANS le PDF et revérifiées à chaque demande ; la base n'apporte que la fonction. */
@Service
@RequiredArgsConstructor
public class VerificationSignatureService
{
    private final DocumentService documents;
    private final SignaturePdfService signaturePdf;
    private final SignatureDocumentRepository signatures;
    private final DemandeSignatureRepository demandes;
    private final EvenementSignatureRepository evenements;
    private final HashService empreintes;

    /** Mêmes droits que la consultation du document. */
    @Transactional(readOnly = true)
    public SignaturesDocument signatures(UUID documentId, UserDetails lecteur)
    {
        Document document = documents.resolveDocumentPourAttestation(documentId, lecteur);
        List<Evenement> historique = demandes.findByDocumentConcerne(documentId).stream()
            .filter(d -> d.isObligatoire() || document.getEtatSignature() == EtatSignature.SIGNE)
            .limit(1)
            .flatMap(d -> evenements.findByDemandeIdOrderById(d.getId()).stream())
            .map(DemandeSignatureService::versDto)
            .toList();
        if (document.getEtatSignature() != EtatSignature.SIGNE)
        {
            return new SignaturesDocument(document.getEtatSignature() == null ? null : document.getEtatSignature().name(), List.of(), historique);
        }
        byte[] pdf = documents.lireBytesPdfAViaAttestation(document);
        boolean fichierAttendu = empreintes.calculateFromBytes(pdf).equals(document.getPdfaSha256());
        List<SignatureDocument> lignes = signatures.findByDocumentIdOrderById(documentId);
        List<SignatureConstatee> constatees = signaturePdf.verifier(pdf);
        List<SignatureVerifiee> verifiees = new java.util.ArrayList<>();
        for (int i = 0; i < constatees.size(); i++)
        {
            SignatureConstatee c = constatees.get(i);
            SignatureDocument ligne = i < lignes.size() ? lignes.get(i) : null;
            verifiees.add(new SignatureVerifiee(c.signataire(), ligne == null ? null : ligne.getFonction(), c.signeLe(),
                c.valide() && fichierAttendu, c.integre() && fichierAttendu, c.emetteurReconnu(), c.certificatValideALaDate(),
                c.numeroSerie(), ligne != null && ligne.isAvecImage(), ligne != null && ligne.isParLot()));
        }
        return new SignaturesDocument(document.getEtatSignature().name(), verifiees, historique);
    }
}
