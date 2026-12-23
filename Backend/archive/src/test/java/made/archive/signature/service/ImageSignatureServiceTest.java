package made.archive.signature.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.CubicCurve2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import made.archive.commun.exception.BusinessException;
import made.archive.cryptographie.service.SignaturePdfServiceTest;
import made.archive.signature.service.ImageSignatureService.ImageSignature;

/** Retrait du fond d'une signature : quelle que soit la source, il ne reste que le trait. */
class ImageSignatureServiceTest
{
    private final ImageSignatureService service = new ImageSignatureService();

    /** Photo : papier jaunâtre, ombre forte d'un côté, grain, et une signature à l'encre bleue. */
    private static byte[] photo(String format, boolean signee) throws Exception
    {
        int l = 1400;
        int h = 900;
        BufferedImage image = new BufferedImage(l, h, BufferedImage.TYPE_INT_RGB);
        Random alea = new Random(7);
        for (int y = 0; y < h; y++)
        {
            for (int x = 0; x < l; x++)
            {
                double lumiere = 0.45 + 0.5 * x / l;
                int grain = alea.nextInt(9) - 4;
                image.setRGB(x, y, new Color(borne(250 * lumiere + grain), borne(242 * lumiere + grain), borne(215 * lumiere + grain)).getRGB());
            }
        }
        if (signee)
        {
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(25, 35, 120));
            g.setStroke(new BasicStroke(7, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new CubicCurve2D.Double(300, 600, 450, 200, 600, 700, 760, 380));
            g.draw(new CubicCurve2D.Double(760, 380, 860, 250, 900, 650, 1100, 420));
            g.dispose();
        }
        return octets(image, format);
    }

    private static int borne(double v)
    {
        return (int) Math.max(0, Math.min(255, v));
    }

    private static byte[] octets(BufferedImage image, String format) throws Exception
    {
        ByteArrayOutputStream sortie = new ByteArrayOutputStream();
        ImageIO.write(image, format, sortie);
        return sortie.toByteArray();
    }

    private static BufferedImage lire(ImageSignature s) throws Exception
    {
        return ImageIO.read(new ByteArrayInputStream(s.png()));
    }

    private static double partOpaque(BufferedImage image)
    {
        long n = 0;
        for (int y = 0; y < image.getHeight(); y++)
        {
            for (int x = 0; x < image.getWidth(); x++)
            {
                n += (image.getRGB(x, y) >>> 24) > 24 ? 1 : 0;
            }
        }
        return (double) n / (image.getWidth() * image.getHeight());
    }

    @ParameterizedTest
    @ValueSource(strings = { "png", "jpg" })
    void photoAvecOmbreEtPapierJauni_ilNeResteQueLeTraitDansSaCouleur(String format) throws Exception
    {
        ImageSignature resultat = service.nettoyer(photo(format, true), ImageSignatureService.INTENSITE_PAR_DEFAUT);
        BufferedImage image = lire(resultat);

        assertThat(image.getColorModel().hasAlpha()).isTrue();
        // Recadrée sur le trait (300 à 1100, soit 800 points de large), donc plus petite que la photo.
        assertThat(image.getWidth()).isBetween(780, 840);
        assertThat(image.getHeight()).isLessThan(500);
        assertThat(image.getRGB(0, 0) >>> 24).isZero();
        assertThat(image.getRGB(image.getWidth() - 1, image.getHeight() - 1) >>> 24).isZero();
        assertThat(partOpaque(image)).isBetween(0.01, 0.10);

        // Le cœur du trait reste opaque et bleu, y compris du côté sombre de la photo.
        for (int debut : new int[] { 10, image.getWidth() / 2 })
        {
            int[] plein = null;
            for (int x = debut; x < debut + 200 && plein == null; x++)
            {
                for (int y = 0; y < image.getHeight(); y++)
                {
                    int p = image.getRGB(x, y);
                    if ((p >>> 24) > 240)
                    {
                        plein = new int[] { (p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF };
                        break;
                    }
                }
            }
            assertThat(plein).isNotNull();
            assertThat(plein[2]).as("bleu dominant").isGreaterThan(plein[0] + 30);
        }
    }

    @Test
    void dessinDejaSansFond_estSeulementRecadre() throws Exception
    {
        ImageSignature resultat = service.nettoyer(SignaturePdfServiceTest.trait(), 50);

        BufferedImage image = lire(resultat);
        assertThat(image.getRGB(0, 0) >>> 24).isZero();
        assertThat(image.getWidth()).isBetween(300, 400);
        assertThat(resultat.largeur()).isEqualTo(image.getWidth());
    }

    @Test
    void feuilleVide_estRefuseeAvecUnConseil() throws Exception
    {
        assertThatThrownBy(() -> service.nettoyer(photo("png", false), 50))
            .isInstanceOf(BusinessException.class).hasMessageContaining("Aucun trait net");
    }

    @Test
    void photoQuiNEstPasUneSignature_estRefusee() throws Exception
    {
        // Damier : impossible de dire où est le papier et où est le trait.
        BufferedImage damier = new BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 600; y++)
        {
            for (int x = 0; x < 800; x++)
            {
                damier.setRGB(x, y, (x / 12 + y / 12) % 2 == 0 ? 0xFFFFFF : 0x202020);
            }
        }
        assertThatThrownBy(() -> service.nettoyer(octets(damier, "png"), 50))
            .isInstanceOf(BusinessException.class).hasMessageContaining("fond");
    }

    @Test
    void mauvaisFichiers_sontRefuses() throws Exception
    {
        assertThatThrownBy(() -> service.nettoyer("<svg onload='x'/>".getBytes(), 50)).hasMessageContaining("PNG ou JPEG");
        assertThatThrownBy(() -> service.nettoyer(new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3 }, 50)).hasMessageContaining("illisible");
        assertThatThrownBy(() -> service.nettoyer(octets(new BufferedImage(60, 20, BufferedImage.TYPE_INT_RGB), "png"), 50))
            .hasMessageContaining("trop petite");
        assertThatThrownBy(() -> service.nettoyer(new byte[0], 50)).hasMessageContaining("Aucune image");
        assertThatThrownBy(() -> service.nettoyer(new byte[9 * 1024 * 1024], 50)).hasMessageContaining("trop lourde");
    }

    @Test
    void resultatPoseDansLApercu_pourControleVisuel() throws Exception
    {
        // Écrit dans build/ : utile pour regarder le résultat, sans effet sur l'application.
        BufferedImage image = lire(service.nettoyer(photo("jpg", true), 50));
        BufferedImage fond = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = fond.createGraphics();
        g.setColor(new Color(200, 235, 200));
        g.fillRect(0, 0, fond.getWidth(), fond.getHeight());
        g.drawImage(image, 0, 0, null);
        g.dispose();
        java.nio.file.Path dossier = java.nio.file.Path.of("build", "apercus");
        java.nio.file.Files.createDirectories(dossier);
        java.nio.file.Files.write(dossier.resolve("signature-photo.jpg"), photo("jpg", true));
        assertThat(ImageIO.write(fond, "png", dossier.resolve("signature-nettoyee.png").toFile())).isTrue();
    }
}
