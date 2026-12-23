package made.archive.integrite.service;

import java.time.LocalDateTime;
import java.util.List;


record AttestationPdfData(
    String titreDocument,
    String typeDocumentNom,
    /** Nom de l'unité organisationnelle du document (le producteur / fonds) ; null si le document n'en a pas. */
    String institution,
    LocalDateTime dateArchivage,
    String pdfaSha256,
    List<MetaEntry> metadonnees,
    String uploadeurNomComplet,
    String uploadeurEmail,
    String uploadeurTelephone,
    String lienPublic,
    /** Date de la vérification d'intégrité faite à l'émission ; null pour une attestation émise avant ce contrôle. */
    LocalDateTime verifieLe,
    /** true si la vérification n'a pu s'appuyer sur aucune preuve indépendante (ancien document non signé). */
    boolean verificationDegradee,
    /** Signatures de responsables relues dans le PDF à l'instant, une phrase chacune ; vide si le document n'est pas signé. */
    List<String> signatures
)
{
    AttestationPdfData(String titreDocument, String typeDocumentNom, String institution, LocalDateTime dateArchivage,
        String pdfaSha256, List<MetaEntry> metadonnees, String uploadeurNomComplet, String uploadeurEmail,
        String uploadeurTelephone, String lienPublic, LocalDateTime verifieLe, boolean verificationDegradee)
    {
        this(titreDocument, typeDocumentNom, institution, dateArchivage, pdfaSha256, metadonnees, uploadeurNomComplet,
            uploadeurEmail, uploadeurTelephone, lienPublic, verifieLe, verificationDegradee, List.of());
    }

    record MetaEntry(String label, String valeur) { }
}
