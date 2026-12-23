package made.archive.cryptographie.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import made.archive.commun.exception.BusinessException;
import made.archive.conversion.config.PdfAProperties;
import made.archive.conversion.service.PdfAConversionService;
import made.archive.cryptographie.config.HsmProperties;
import made.archive.cryptographie.entite.CertificatSignature;
import made.archive.cryptographie.entite.CertificatSignature.Genre;
import made.archive.cryptographie.repository.CertificatSignatureRepository;
import made.archive.cryptographie.service.AutoriteCertificationService.IdentiteSignature;
import made.archive.cryptographie.service.SignaturePdfService.Apparence;
import made.archive.cryptographie.service.SignaturePdfService.SignatureConstatee;

/** Signature PAdES réelle (clé dans un keystore de test), contrôlée par veraPDF : le PDF/A doit le rester une fois signé. */
public class SignaturePdfServiceTest
{
    private static final UUID AWA = UUID.randomUUID();
    private static final List<CertificatSignature> BASE = new ArrayList<>();

    private static HsmKeyStoreService hsm;
    private static AutoriteCertificationService autorite;
    private static SignaturePdfService service;
    private static PdfAConversionService pdfa;

    @BeforeAll
    static void preparer() throws Exception
    {
        hsm = hsmDeTest();
        autorite = new AutoriteCertificationService(hsm, certificatsEnMemoire(BASE));
        service = new SignaturePdfService(autorite);
        pdfa = new PdfAConversionService(new PdfAProperties());
        ReflectionTestUtils.invokeMethod(pdfa, "initialiser");
    }

    public static HsmKeyStoreService hsmDeTest() throws Exception
    {
        Path dossier = Files.createTempDirectory("hsm-pades");
        HsmProperties props = new HsmProperties();
        props.setType("PKCS12");
        props.setKeystorePath(dossier.resolve("hsm.p12").toString());
        props.setKeystorePassword("mot-de-passe-de-test");
        HsmKeyStoreService h = new HsmKeyStoreService(props);
        h.init();
        return h;
    }

    static CertificatSignatureRepository certificatsEnMemoire(List<CertificatSignature> base)
    {
        CertificatSignatureRepository r = mock(CertificatSignatureRepository.class);
        when(r.save(any())).thenAnswer(i ->
        {
            CertificatSignature c = i.getArgument(0);
            if (c.getId() == null)
            {
                c.setId((long) base.size() + 1);
                base.add(c);
            }
            return c;
        });
        when(r.findFirstByGenreOrderByIdDesc(any())).thenAnswer(i -> base.stream()
            .filter(c -> c.getGenre() == i.<Genre>getArgument(0)).reduce((a, b) -> b));
        when(r.findFirstByUtilisateurIdAndRevoqueLeIsNullOrderByIdDesc(any())).thenAnswer(i -> base.stream()
            .filter(c -> i.getArgument(0).equals(c.getUtilisateurId()) && c.getRevoqueLe() == null).reduce((a, b) -> b));
        when(r.findByUtilisateurIdAndRevoqueLeIsNull(any())).thenAnswer(i -> base.stream()
            .filter(c -> i.getArgument(0).equals(c.getUtilisateurId()) && c.getRevoqueLe() == null).toList());
        when(r.findByNumeroSerie(anyString())).thenAnswer(i -> base.stream()
            .filter(c -> c.getNumeroSerie().equals(i.getArgument(0))).findFirst());
        return r;
    }

    private static IdentiteSignature awa()
    {
        return autorite.identiteDe(AWA, "Awa", "Diop", "Direction financière");
    }

    /** PDF/A-2b minimal fabriqué sans Ghostscript : police intégrée, profil sRGB, XMP. */
    public static byte[] pdfA(int rotation) throws Exception
    {
        try (PDDocument d = new PDDocument())
        {
            PDPage page = new PDPage(PDRectangle.A4);
            page.setRotation(rotation);
            d.addPage(page);
            PDType0Font police = PDType0Font.load(d,
                PDDocument.class.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf"));
            try (PDPageContentStream c = new PDPageContentStream(d, page))
            {
                c.beginText();
                c.setFont(police, 12);
                c.newLineAtOffset(60, 760);
                c.showText("Décision numéro 12 du conseil");
                c.endText();
            }
            PDOutputIntent sortie = new PDOutputIntent(d,
                new ByteArrayInputStream(ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData()));
            sortie.setInfo("sRGB");
            sortie.setOutputCondition("sRGB");
            sortie.setOutputConditionIdentifier("sRGB");
            d.getDocumentCatalog().addOutputIntent(sortie);
            String xmp = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?><x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"><rdf:Description rdf:about=\"\" "
                + "xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\"><pdfaid:part>2</pdfaid:part><pdfaid:conformance>B</pdfaid:conformance>"
                + "</rdf:Description></rdf:RDF></x:xmpmeta><?xpacket end=\"w\"?>";
            PDMetadata meta = new PDMetadata(d);
            meta.importXMPMetadata(xmp.getBytes(StandardCharsets.UTF_8));
            d.getDocumentCatalog().setMetadata(meta);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            d.save(out);
            return out.toByteArray();
        }
    }

    /** Trait bleu sur fond transparent. */
    public static byte[] trait() throws Exception
    {
        BufferedImage img = new BufferedImage(400, 160, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0, 0, 200));
        g.setStroke(new BasicStroke(14));
        g.drawLine(10, 140, 200, 20);
        g.drawLine(200, 20, 390, 140);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static Apparence enBasADroite() throws Exception
    {
        return new Apparence(trait(), 0, 0.65, 0.80, 0.30, 0.12,
            List.of("Signé par Awa Diop", "Responsable — Direction financière", "23/12/2026 10:15"));
    }

    @Test
    void lePdfDeDepartEstBienUnPdfA() throws Exception
    {
        pdfa.verifierToujoursConforme(pdfA(0), "source.pdf");
    }

    @Test
    void signatureInvisible_valide_etPdfAToujoursConforme() throws Exception
    {
        byte[] signe = service.signer(pdfA(0), awa(), "Awa Diop", "Approbation", Instant.now(), null);

        pdfa.verifierToujoursConforme(signe, "signe.pdf");
        List<SignatureConstatee> s = service.verifier(signe);
        assertThat(s).hasSize(1);
        assertThat(s.get(0).valide()).isTrue();
        assertThat(s.get(0).signataire()).isEqualTo("Awa Diop");
        assertThat(s.get(0).sujet()).contains("Direction financière");
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 90, 180, 270 })
    void signatureVisible_auBonEndroit_quelleQueSoitLaRotation(int rotation) throws Exception
    {
        byte[] signe = service.signer(pdfA(rotation), awa(), "Awa Diop", "Approbation", Instant.now(), enBasADroite());

        pdfa.verifierToujoursConforme(signe, "signe.pdf");
        assertThat(service.verifier(signe)).singleElement().matches(SignatureConstatee::valide);

        // Rendu réel de la page : le trait bleu est dans la zone demandée, à l'endroit (sommet du « V » inversé en haut).
        try (PDDocument d = PDDocument.load(signe))
        {
            BufferedImage vue = new PDFRenderer(d).renderImageWithDPI(0, 72);
            double minX = 1, maxX = 0, minY = 1, maxY = 0;
            double xDuSommet = 0;
            for (int y = 0; y < vue.getHeight(); y++)
            {
                for (int x = 0; x < vue.getWidth(); x++)
                {
                    Color c = new Color(vue.getRGB(x, y));
                    if (c.getBlue() > 150 && c.getRed() < 90)
                    {
                        double px = (double) x / vue.getWidth(), py = (double) y / vue.getHeight();
                        if (py < minY) { minY = py; xDuSommet = px; }
                        minX = Math.min(minX, px); maxX = Math.max(maxX, px); maxY = Math.max(maxY, py);
                    }
                }
            }
            assertThat(minX).isGreaterThanOrEqualTo(0.64);
            assertThat(maxX).isLessThanOrEqualTo(0.96);
            assertThat(minY).isGreaterThanOrEqualTo(0.79);
            assertThat(maxY).isLessThanOrEqualTo(0.93);
            assertThat(xDuSommet).isCloseTo((minX + maxX) / 2, within(0.03));
        }
    }

    @Test
    void lesOctetsDOrigineNeSontPasReecrits() throws Exception
    {
        byte[] source = pdfA(0);
        byte[] signe = service.signer(source, awa(), "Awa Diop", "Approbation", Instant.now(), enBasADroite());
        assertThat(java.util.Arrays.copyOf(signe, source.length)).isEqualTo(source);
    }

    @Test
    void toutOctetModifieEstDetecte() throws Exception
    {
        byte[] signe = service.signer(pdfA(0), awa(), "Awa Diop", "Approbation", Instant.now(), enBasADroite());
        String texte = new String(signe, StandardCharsets.ISO_8859_1);
        signe[texte.indexOf("/MediaBox") + 12]++;
        assertThat(service.verifier(signe)).singleElement().matches(s -> !s.integre() && !s.valide());
    }

    @Test
    void ajoutApresLaSignature_nestPlusCouvert() throws Exception
    {
        byte[] signe = service.signer(pdfA(0), awa(), "Awa Diop", "Approbation", Instant.now(), null);
        byte[] allonge = java.util.Arrays.copyOf(signe, signe.length + 5);
        java.util.Arrays.fill(allonge, signe.length, allonge.length, (byte) '\n');
        assertThat(service.verifier(allonge)).singleElement().matches(s -> !s.couvreToutLeFichier() && !s.valide());
    }

    @Test
    void certificatDUneAutreAutorite_nonReconnu() throws Exception
    {
        AutoriteCertificationService autre = new AutoriteCertificationService(hsmDeTest(), certificatsEnMemoire(new ArrayList<>()));
        byte[] signe = new SignaturePdfService(autre).signer(pdfA(0),
            autre.identiteDe(AWA, "Awa", "Diop", "Direction financière"), "Awa Diop", "Approbation", Instant.now(), null);
        assertThat(service.verifier(signe)).singleElement()
            .matches(s -> s.integre() && !s.emetteurReconnu() && !s.valide());
    }

    @Test
    void certificatReemisSiLUniteChange_memeCle()
    {
        IdentiteSignature a = awa();
        assertThat(awa().certificatId()).isEqualTo(a.certificatId());
        IdentiteSignature b = autorite.identiteDe(AWA, "Awa", "Diop", "Direction générale");
        assertThat(b.certificatId()).isNotEqualTo(a.certificatId());
        assertThat(b.certificat().getPublicKey()).isEqualTo(a.certificat().getPublicKey());
    }

    @Test
    void compteRevoque_nePeutPlusSigner_maisSesSignaturesRestentValides() throws Exception
    {
        UUID parti = UUID.randomUUID();
        IdentiteSignature i = autorite.identiteDe(parti, "Moussa", "Fall", "RH");
        byte[] signe = service.signer(pdfA(0), i, "Moussa Fall", "Approbation", Instant.now().minusSeconds(5), null);
        autorite.revoquer(parti);

        assertThat(service.verifier(signe)).singleElement().matches(SignatureConstatee::valide);
        assertThatThrownBy(() -> service.signer(pdfA(0), i, "Moussa Fall", "Approbation", Instant.now(), null))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void pageInexistante_refusee()
    {
        assertThatThrownBy(() -> service.signer(pdfA(0), awa(), "Awa Diop", "x", Instant.now(),
            new Apparence(trait(), 7, 0.1, 0.1, 0.2, 0.1, List.of()))).hasMessageContaining("page 7");
    }

    @Test
    void nomHorsPolice_nEmpechePasDeSigner()
    {
        assertThatCode(() -> service.signer(pdfA(0), awa(), "Awa Diop", "x", Instant.now(),
            new Apparence(trait(), 1, 0.1, 0.1, 0.3, 0.1, List.of("Signé 签名")))).doesNotThrowAnyException();
    }
}
