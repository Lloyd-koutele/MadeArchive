package made.archive.cryptographie.service;

import java.awt.geom.AffineTransform;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.ess.ESSCertIDv2;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.commun.exception.BusinessException;
import made.archive.cryptographie.service.AutoriteCertificationService.IdentiteSignature;

/**
 * Signature électronique d'un PDF au format PAdES (ETSI EN 319 142, profil de base), calculée par le HSM.
 *
 * La signature est AJOUTÉE à la fin du fichier (mise à jour incrémentale) : les octets d'origine ne sont pas réécrits, le
 * PDF/A le reste. Toute modification ultérieure du fichier est détectée. L'image de la signature manuscrite n'est que
 * l'APPARENCE de cette signature : elle est couverte par elle et n'a aucune valeur seule.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignaturePdfService
{
    private static final java.time.format.DateTimeFormatter DATE = java.time.format.DateTimeFormatter
        .ofPattern("dd/MM/yyyy 'à' HH:mm").withZone(java.time.ZoneId.systemDefault());

    private static final COSName SOUS_FILTRE_PADES = COSName.getPDFName("ETSI.CAdES.detached");

    /** Place réservée dans le PDF pour la signature et sa chaîne de certificats (environ 4 Ko en pratique). */
    private static final int TAILLE_RESERVEE = 16 * 1024;

    /** Police fournie avec PDFBox : intégrée au PDF, comme l'exige le PDF/A. */
    private static final String POLICE = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";

    private final AutoriteCertificationService autorite;

    /**
     * Où et comment dessiner la signature. Position et taille en PROPORTION de la page telle qu'elle est affichée (0 à 1),
     * depuis le coin supérieur gauche : indépendant du zoom et de l'écran.
     *
     * @param image PNG à fond transparent
     * @param page  numéro de page, à partir de 1 ; 0 ou moins = dernière page
     */
    public record Apparence(byte[] image, int page, double x, double y, double largeur, double hauteur, List<String> lignes) {}

    /** Constat sur une signature trouvée dans un PDF. */
    public record SignatureConstatee(String signataire, String sujet, String numeroSerie, Instant signeLe, boolean integre,
        boolean couvreToutLeFichier, boolean emetteurReconnu, boolean certificatValideALaDate)
    {
        public boolean valide()
        {
            return integre && couvreToutLeFichier && emetteurReconnu && certificatValideALaDate;
        }

        /** Phrase pour un rapport : qui, quand, et ce qui ne va pas s'il y a lieu. */
        public String description()
        {
            String constat = valide() ? "valide"
                : !integre || !couvreToutLeFichier ? "NON VALIDE : le fichier a été modifié après la signature"
                : !emetteurReconnu ? "certificat non reconnu par l'autorité de MadeArchive"
                : "certificat expiré ou révoqué à la date de signature";
            return signataire + (signeLe == null ? "" : ", le " + DATE.format(signeLe)) + " - " + constat;
        }
    }

    public byte[] signer(byte[] pdf, IdentiteSignature identite, String nomAffiche, String motif, Instant date, Apparence apparence)
    {
        try (PDDocument document = PDDocument.load(pdf); SignatureOptions options = new SignatureOptions())
        {
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(SOUS_FILTRE_PADES);
            signature.setName(nomAffiche);
            signature.setReason(motif);
            Calendar calendrier = Calendar.getInstance(TimeZone.getDefault());
            calendrier.setTimeInMillis(date.toEpochMilli());
            signature.setSignDate(calendrier);

            options.setPreferredSignatureSize(TAILLE_RESERVEE);
            if (apparence != null)
            {
                int index = indexPage(document, apparence.page());
                options.setPage(index);
                options.setVisualSignature(new ByteArrayInputStream(modeleVisible(document.getPage(index), apparence)));
            }
            document.addSignature(signature, options);

            ByteArrayOutputStream sortie = new ByteArrayOutputStream(pdf.length + 64 * 1024);
            ExternalSigningSupport externe = document.saveIncrementalForExternalSigning(sortie);
            try (InputStream contenu = externe.getContent())
            {
                externe.setSignature(construireCms(contenu.readAllBytes(), identite));
            }
            return sortie.toByteArray();
        }
        catch (BusinessException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            log.error("[PAdES] Signature du PDF impossible : {}", e.getMessage(), e);
            throw new BusinessException("Impossible de signer ce PDF : " + e.getMessage(), e);
        }
    }

    /** Relit et vérifie toutes les signatures d'un PDF. Liste vide si le document n'en porte aucune. */
    public List<SignatureConstatee> verifier(byte[] pdf)
    {
        try (PDDocument document = PDDocument.load(pdf))
        {
            List<SignatureConstatee> constats = new ArrayList<>();
            for (PDSignature signature : document.getSignatureDictionaries())
            {
                constats.add(examiner(pdf, signature));
            }
            return constats;
        }
        catch (Exception e)
        {
            throw new BusinessException("Lecture des signatures du PDF impossible : " + e.getMessage(), e);
        }
    }

    // ── Cryptographie ───────────────────────────────────────────────────────

    private byte[] construireCms(byte[] contenu, IdentiteSignature identite) throws Exception
    {
        // Attribut exigé par PAdES : lie la signature à CE certificat précis (empêche de lui en substituer un autre).
        ESSCertIDv2 reference = new ESSCertIDv2(
            MessageDigest.getInstance("SHA-256").digest(identite.certificat().getEncoded()));
        Hashtable<ASN1ObjectIdentifier, Attribute> attributs = new Hashtable<>();
        attributs.put(PKCSObjectIdentifiers.id_aa_signingCertificateV2, new Attribute(
            PKCSObjectIdentifiers.id_aa_signingCertificateV2, new DERSet(new SigningCertificateV2(new ESSCertIDv2[] { reference }))));

        JcaSignerInfoGeneratorBuilder signataire = new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build());
        signataire.setSignedAttributeGenerator(new DefaultSignedAttributeTableGenerator(new AttributeTable(attributs))
        {
            @Override
            @SuppressWarnings("rawtypes")
            public AttributeTable getAttributes(Map parametres)
            {
                // PAdES : la date est celle du dictionnaire PDF (/M), l'attribut CMS signing-time est interdit.
                return super.getAttributes(parametres).remove(CMSAttributes.signingTime);
            }
        });

        CMSSignedDataGenerator generateur = new CMSSignedDataGenerator();
        generateur.addSignerInfoGenerator(signataire.build(
            autorite.signataire(identite.aliasCle()), new JcaX509CertificateHolder(identite.certificat())));
        generateur.addCertificates(new JcaCertStore(List.of(identite.certificat(), identite.autorite())));
        return generateur.generate(new CMSProcessableByteArray(contenu), false).getEncoded();
    }

    @SuppressWarnings("unchecked")
    private SignatureConstatee examiner(byte[] pdf, PDSignature signature)
    {
        Instant date = signature.getSignDate() != null ? signature.getSignDate().toInstant() : null;
        int[] plage = signature.getByteRange();
        boolean couvreTout = plage != null && plage.length == 4 && plage[0] == 0 && (long) plage[2] + plage[3] == pdf.length;
        try
        {
            CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(signature.getSignedContent(pdf)), signature.getContents(pdf));
            SignerInformation info = cms.getSignerInfos().getSigners().iterator().next();
            X509CertificateHolder porteur = (X509CertificateHolder) cms.getCertificates().getMatches(info.getSID()).iterator().next();
            X509Certificate certificat = new JcaX509CertificateConverter().getCertificate(porteur);

            // Vérifié sur la clé seule : la validité du certificat À LA DATE de signature est un constat séparé.
            boolean integre = info.verify(new JcaSimpleSignerInfoVerifierBuilder().build(certificat.getPublicKey()));
            boolean reconnu = autorite.emisParAutorite(certificat);
            Instant revocation = reconnu ? autorite.revoqueLe(certificat) : null;
            boolean valideALaDate = date != null
                && !date.isBefore(certificat.getNotBefore().toInstant()) && !date.isAfter(certificat.getNotAfter().toInstant())
                && (revocation == null || date.isBefore(revocation));

            String nom = porteur.getSubject().getRDNs(BCStyle.CN).length > 0
                ? IETFUtils.valueToString(porteur.getSubject().getRDNs(BCStyle.CN)[0].getFirst().getValue()) : signature.getName();
            return new SignatureConstatee(nom, porteur.getSubject().toString(), certificat.getSerialNumber().toString(16),
                date, integre, couvreTout, reconnu, valideALaDate);
        }
        catch (Exception e)
        {
            log.warn("[PAdES] Signature non valide ou illisible : {}", e.getMessage());
            return new SignatureConstatee(signature.getName(), null, null, date, false, couvreTout, false, false);
        }
    }

    // ── Apparence ───────────────────────────────────────────────────────────

    private static int indexPage(PDDocument document, int page)
    {
        int total = document.getNumberOfPages();
        if (page > total)
        {
            throw new BusinessException("La page " + page + " n'existe pas : ce document en compte " + total);
        }
        return page <= 0 ? total - 1 : page - 1;
    }

    /** Rectangle de la signature dans le repère du PDF, en tenant compte de la rotation et du cadrage de la page. */
    static PDRectangle rectangle(PDPage page, Apparence a)
    {
        PDRectangle cadre = page.getCropBox();
        int rotation = Math.floorMod(page.getRotation(), 360);
        boolean couchee = rotation == 90 || rotation == 270;
        double largeurVue = couchee ? cadre.getHeight() : cadre.getWidth();
        double hauteurVue = couchee ? cadre.getWidth() : cadre.getHeight();
        double w = a.largeur() * largeurVue;
        double h = a.hauteur() * hauteurVue;
        double gauche = a.x() * largeurVue;
        double haut = a.y() * hauteurVue;

        double x;
        double y;
        switch (rotation)
        {
            case 90 -> { x = haut; y = gauche; }
            case 180 -> { x = cadre.getWidth() - gauche - w; y = haut; }
            case 270 -> { x = cadre.getWidth() - haut - h; y = cadre.getHeight() - gauche - w; }
            default -> { x = gauche; y = cadre.getHeight() - haut - h; }
        }
        return new PDRectangle((float) (cadre.getLowerLeftX() + x), (float) (cadre.getLowerLeftY() + y),
            (float) (couchee ? h : w), (float) (couchee ? w : h));
    }

    /** PDF d'une page dont PDFBox reprend le champ de signature et son dessin. */
    private static byte[] modeleVisible(PDPage page, Apparence a) throws Exception
    {
        PDRectangle rectangle = rectangle(page, a);
        int rotation = Math.floorMod(page.getRotation(), 360);
        boolean couchee = rotation == 90 || rotation == 270;
        float largeur = couchee ? rectangle.getHeight() : rectangle.getWidth();
        float hauteur = couchee ? rectangle.getWidth() : rectangle.getHeight();

        try (PDDocument modele = new PDDocument(); InputStream police = PDDocument.class.getResourceAsStream(POLICE))
        {
            PDPage feuille = new PDPage(page.getMediaBox());
            modele.addPage(feuille);
            PDAcroForm formulaire = new PDAcroForm(modele);
            modele.getDocumentCatalog().setAcroForm(formulaire);
            PDSignatureField champ = new PDSignatureField(formulaire);
            formulaire.setSignaturesExist(true);
            formulaire.setAppendOnly(true);
            formulaire.getCOSObject().setDirect(true);
            formulaire.getFields().add(champ);
            PDAnnotationWidget widget = champ.getWidgets().get(0);
            widget.setRectangle(rectangle);

            PDFormXObject dessin = new PDFormXObject(new PDStream(modele));
            dessin.setResources(new PDResources());
            dessin.setFormType(1);
            dessin.setBBox(new PDRectangle(largeur, hauteur));
            if (rotation != 0)
            {
                dessin.setMatrix(AffineTransform.getQuadrantRotateInstance(rotation / 90));
            }
            PDAppearanceStream flux = new PDAppearanceStream(dessin.getCOSObject());
            PDAppearanceDictionary apparences = new PDAppearanceDictionary();
            apparences.getCOSObject().setDirect(true);
            apparences.setNormalAppearance(flux);
            widget.setAppearance(apparences);

            PDFont fonte = PDType0Font.load(modele, police, true);
            try (PDPageContentStream dessinateur = new PDPageContentStream(modele, flux))
            {
                dessiner(modele, dessinateur, fonte, a, largeur, hauteur);
            }
            ByteArrayOutputStream sortie = new ByteArrayOutputStream();
            modele.save(sortie);
            return sortie.toByteArray();
        }
    }

    /** Image en haut, mentions (nom, fonction, date) dessous, le tout centré et sans fond : le document reste lisible. */
    private static void dessiner(PDDocument modele, PDPageContentStream dessin, PDFont fonte, Apparence a, float largeur, float hauteur)
        throws Exception
    {
        List<String> lignes = a.lignes() == null ? List.of() : a.lignes().stream().map(l -> affichable(fonte, l)).toList();
        float hauteurTexte = lignes.isEmpty() ? 0 : hauteur * 0.36f;
        PDImageXObject image = PDImageXObject.createFromByteArray(modele, a.image(), "signature");
        float zone = hauteur - hauteurTexte;
        float echelle = Math.min(largeur / image.getWidth(), zone / image.getHeight());
        float w = image.getWidth() * echelle;
        float h = image.getHeight() * echelle;
        dessin.drawImage(image, (largeur - w) / 2, hauteurTexte + (zone - h) / 2, w, h);

        if (lignes.isEmpty())
        {
            return;
        }
        float pas = hauteurTexte / lignes.size();
        float corps = pas * 0.82f;
        for (String ligne : lignes)
        {
            corps = Math.min(corps, largeur * 1000 / Math.max(1f, fonte.getStringWidth(ligne)));
        }
        dessin.setNonStrokingColor(new java.awt.Color(40, 40, 40));
        for (int i = 0; i < lignes.size(); i++)
        {
            float l = fonte.getStringWidth(lignes.get(i)) / 1000 * corps;
            dessin.beginText();
            dessin.setFont(fonte, corps);
            dessin.newLineAtOffset((largeur - l) / 2, hauteurTexte - pas * (i + 1) + pas * 0.22f);
            dessin.showText(lignes.get(i));
            dessin.endText();
        }
    }

    /** Remplace les caractères absents de la police : un nom rare ne doit pas empêcher de signer. */
    private static String affichable(PDFont fonte, String texte)
    {
        StringBuilder sb = new StringBuilder();
        texte.codePoints().forEach(c ->
        {
            String s = new String(Character.toChars(c));
            try
            {
                fonte.encode(s);
                sb.append(s);
            }
            catch (Exception e)
            {
                sb.append('?');
            }
        });
        return sb.toString();
    }
}
