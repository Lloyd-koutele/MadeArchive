package made.archive.signature.service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.exif.ExifIFD0Directory;
import org.springframework.stereotype.Service;

import made.archive.commun.exception.BusinessException;

/**
 * Prépare l'image d'une signature manuscrite : quel que soit ce qui est fourni (dessin, scan, photo prise au téléphone), le
 * résultat est un PNG SANS FOND, recadré sur le trait, dans la couleur de l'encre.
 *
 * Le papier n'est pas « tout ce qui est presque blanc » : sur une photo il est gris, jaune ou à moitié dans l'ombre. On estime
 * donc la couleur du papier en chaque point, puis on garde ce qui s'en écarte. Les bords du trait restent progressifs.
 *
 * Rien ne sort du serveur, et l'image est réécrite : ses informations cachées (lieu, date, appareil) disparaissent.
 */
@Service
public class ImageSignatureService
{
    public static final int INTENSITE_PAR_DEFAUT = 50;

    private static final int TAILLE_MAX_OCTETS = 8 * 1024 * 1024;
    private static final long PIXELS_MAX = 40_000_000L;
    private static final int COTE_MIN_SOURCE = 80;
    private static final int COTE_TRAVAIL = 1600;
    private static final int LARGEUR_FINALE_MAX = 1200;

    /** Image nettoyée et ses dimensions (pour garder les proportions au placement). */
    public record ImageSignature(byte[] png, int largeur, int hauteur) {}

    /**
     * @param intensite 0 (garde les traits les plus pâles) à 100 (ne garde que l'encre franche)
     * @throws BusinessException si le fichier n'est pas une image exploitable, ou si le fond ne peut pas être retiré proprement
     */
    public ImageSignature nettoyer(byte[] fichier, int intensite)
    {
        BufferedImage source = lire(fichier);
        boolean dejaSansFond = sansFond(source);
        BufferedImage trait = dejaSansFond ? source : retirerLePapier(source, borner(intensite, 0, 100) / 100.0);
        BufferedImage recadree = recadrer(trait);
        try (ByteArrayOutputStream sortie = new ByteArrayOutputStream())
        {
            ImageIO.write(recadree, "png", sortie);
            return new ImageSignature(sortie.toByteArray(), recadree.getWidth(), recadree.getHeight());
        }
        catch (IOException e)
        {
            throw new BusinessException("L'image n'a pas pu être enregistrée", e);
        }
    }

    // ── Lecture ─────────────────────────────────────────────────────────────────────────────

    private static BufferedImage lire(byte[] fichier)
    {
        if (fichier == null || fichier.length == 0)
        {
            throw new BusinessException("Aucune image reçue");
        }
        if (fichier.length > TAILLE_MAX_OCTETS)
        {
            throw new BusinessException("Image trop lourde : 8 Mo au maximum");
        }
        // Le type se lit dans le contenu, jamais dans le nom du fichier.
        boolean png = commencePar(fichier, 0x89, 'P', 'N', 'G');
        boolean jpeg = commencePar(fichier, 0xFF, 0xD8, 0xFF);
        if (!png && !jpeg)
        {
            throw new BusinessException("Format non accepté : importez une image PNG ou JPEG");
        }
        try (ImageInputStream flux = ImageIO.createImageInputStream(new ByteArrayInputStream(fichier)))
        {
            Iterator<ImageReader> lecteurs = ImageIO.getImageReadersByFormatName(png ? "png" : "jpeg");
            ImageReader lecteur = lecteurs.next();
            try
            {
                lecteur.setInput(flux, true, true);
                int l = lecteur.getWidth(0);
                int h = lecteur.getHeight(0);
                // Dimensions vérifiées avant de décoder : un petit fichier peut annoncer une image énorme.
                if ((long) l * h > PIXELS_MAX)
                {
                    throw new BusinessException("Image trop grande : 40 millions de pixels au maximum");
                }
                if (Math.max(l, h) < COTE_MIN_SOURCE * 2 || Math.min(l, h) < COTE_MIN_SOURCE / 2)
                {
                    throw new BusinessException("Image trop petite : la signature serait floue une fois posée sur le document");
                }
                return redresser(lecteur.read(0), jpeg ? orientation(fichier) : 1);
            }
            finally
            {
                lecteur.dispose();
            }
        }
        catch (IOException | RuntimeException e)
        {
            if (e instanceof BusinessException metier)
            {
                throw metier;
            }
            throw new BusinessException("Image illisible : enregistrez-la à nouveau en PNG ou en JPEG", e);
        }
    }

    private static boolean commencePar(byte[] octets, int... attendu)
    {
        for (int i = 0; i < attendu.length; i++)
        {
            if (octets.length <= i || (octets[i] & 0xFF) != attendu[i])
            {
                return false;
            }
        }
        return true;
    }

    /** Une photo de téléphone est souvent enregistrée couchée, avec une consigne de rotation à côté. */
    private static int orientation(byte[] jpeg)
    {
        try
        {
            ExifIFD0Directory exif = ImageMetadataReader.readMetadata(new ByteArrayInputStream(jpeg))
                .getFirstDirectoryOfType(ExifIFD0Directory.class);
            Integer valeur = exif == null ? null : exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
            return valeur == null ? 1 : valeur;
        }
        catch (Exception e)
        {
            return 1;
        }
    }

    /** Remet l'image à l'endroit et la réduit à une taille de travail raisonnable. */
    private static BufferedImage redresser(BufferedImage image, int orientation)
    {
        double echelle = Math.min(1.0, (double) COTE_TRAVAIL / Math.max(image.getWidth(), image.getHeight()));
        int l = Math.max(1, (int) Math.round(image.getWidth() * echelle));
        int h = Math.max(1, (int) Math.round(image.getHeight() * echelle));
        int quarts = switch (orientation)
        {
            case 3 -> 2;
            case 6 -> 1;
            case 8 -> 3;
            default -> 0;
        };
        boolean couchee = quarts % 2 == 1;
        BufferedImage sortie = new BufferedImage(couchee ? h : l, couchee ? l : h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sortie.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        AffineTransform t = new AffineTransform();
        t.translate(sortie.getWidth() / 2.0, sortie.getHeight() / 2.0);
        t.quadrantRotate(quarts);
        t.translate(-l / 2.0, -h / 2.0);
        t.scale((double) l / image.getWidth(), (double) h / image.getHeight());
        g.drawImage(image, t, null);
        g.dispose();
        return sortie;
    }

    /** Dessin fait à l'écran, ou image déjà détourée : l'essentiel de la surface est transparent. */
    private static boolean sansFond(BufferedImage image)
    {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        long transparents = Arrays.stream(pixels).filter(p -> (p >>> 24) < 16).count();
        return transparents > pixels.length * 0.4;
    }

    // ── Retrait du papier ───────────────────────────────────────────────────────────────────

    private static BufferedImage retirerLePapier(BufferedImage image, double intensite)
    {
        int l = image.getWidth();
        int h = image.getHeight();
        int[] pixels = image.getRGB(0, 0, l, h, null, 0, l);
        float[][] couleurs = new float[3][l * h];
        for (int i = 0; i < pixels.length; i++)
        {
            float a = (pixels[i] >>> 24) / 255f;
            for (int c = 0; c < 3; c++)
            {
                // Une transparence partielle dans une image qui a un fond : on la pose sur du blanc.
                couleurs[c][i] = ((pixels[i] >> (16 - 8 * c)) & 0xFF) * a + 255f * (1 - a);
            }
        }

        // 0 = couleur du papier à cet endroit, 1 = noir. On retient le canal qui s'écarte le plus : une encre bleue claire
        // se voit surtout dans le rouge.
        float[] ecart = new float[l * h];
        float[][] rapport = new float[3][];
        for (int c = 0; c < 3; c++)
        {
            float[] papier = papier(couleurs[c], l, h);
            rapport[c] = new float[l * h];
            for (int i = 0; i < ecart.length; i++)
            {
                float r = Math.min(1f, couleurs[c][i] / Math.max(1f, papier[i]));
                rapport[c][i] = r;
                ecart[i] = Math.max(ecart[i], 1f - r);
            }
        }

        double encre = quantile(ecart, 0.997);
        if (encre < 0.18)
        {
            throw new BusinessException("Aucun trait net n'a été trouvé. Signez au stylo noir ou bleu foncé sur une feuille "
                + "blanche, dans un endroit bien éclairé, puis recommencez");
        }
        double bas = encre * (0.12 + 0.55 * intensite);
        double haut = bas + encre * 0.22;

        float[] alpha = new float[l * h];
        long gardes = 0;
        for (int i = 0; i < alpha.length; i++)
        {
            double t = borner((ecart[i] - bas) / (haut - bas), 0.0, 1.0);
            alpha[i] = (float) (t * t * (3 - 2 * t));
            gardes += alpha[i] > 0.5f ? 1 : 0;
        }
        gardes -= retirerLesPoussieres(alpha, l, h);

        double couverture = (double) gardes / alpha.length;
        if (couverture > 0.22)
        {
            throw new BusinessException("Le fond n'a pas pu être retiré proprement (feuille à motifs, ombre forte ou image trop "
                + "chargée). Augmentez l'intensité du nettoyage, ou reprenez la photo sur une feuille blanche bien éclairée");
        }

        BufferedImage sortie = new BufferedImage(l, h, BufferedImage.TYPE_INT_ARGB);
        for (int i = 0; i < alpha.length; i++)
        {
            float a = alpha[i];
            if (a <= 0.02f)
            {
                continue;
            }
            int argb = Math.round(a * 255) << 24;
            for (int c = 0; c < 3; c++)
            {
                // Couleur de l'encre seule : on retire la part de blanc du papier mélangée au bord du trait.
                double couleur = borner((rapport[c][i] - (1 - a)) / a, 0, 1);
                argb |= (int) Math.round(couleur * 255) << (16 - 8 * c);
            }
            sortie.setRGB(i % l, i / l, argb);
        }
        return sortie;
    }

    /**
     * Couleur du papier en chaque point : par carreaux, la valeur claire dominante (le trait y est toujours minoritaire),
     * lissée puis interpolée pour suivre les ombres.
     */
    private static float[] papier(float[] canal, int l, int h)
    {
        int carreau = Math.max(16, Math.max(l, h) / 24);
        int nx = (l + carreau - 1) / carreau;
        int ny = (h + carreau - 1) / carreau;
        float[][] grille = new float[ny][nx];
        for (int j = 0; j < ny; j++)
        {
            for (int i = 0; i < nx; i++)
            {
                int[] histogramme = new int[256];
                int total = 0;
                for (int y = j * carreau; y < Math.min(h, (j + 1) * carreau); y++)
                {
                    for (int x = i * carreau; x < Math.min(l, (i + 1) * carreau); x++)
                    {
                        histogramme[Math.min(255, (int) canal[y * l + x])]++;
                        total++;
                    }
                }
                int cumul = 0;
                int valeur = 255;
                while (valeur > 0 && (cumul += histogramme[valeur]) < total * 0.3)
                {
                    valeur--;
                }
                grille[j][i] = valeur;
            }
        }
        // Un carreau plein d'encre prendrait l'encre pour le papier : il reprend la valeur claire de ses voisins.
        float[][] clair = new float[ny][nx];
        for (int j = 0; j < ny; j++)
        {
            for (int i = 0; i < nx; i++)
            {
                float max = 0;
                float somme = 0;
                int n = 0;
                for (int dj = -1; dj <= 1; dj++)
                {
                    for (int di = -1; di <= 1; di++)
                    {
                        if (j + dj >= 0 && j + dj < ny && i + di >= 0 && i + di < nx)
                        {
                            max = Math.max(max, grille[j + dj][i + di]);
                            somme += grille[j + dj][i + di];
                            n++;
                        }
                    }
                }
                clair[j][i] = grille[j][i] < max * 0.75f ? max : Math.max(grille[j][i], somme / n);
            }
        }
        float[] papier = new float[l * h];
        for (int y = 0; y < h; y++)
        {
            float fy = (float) borner((y + 0.5f) / carreau - 0.5f, 0, ny - 1);
            int j = Math.min(ny - 1, (int) fy);
            int j2 = Math.min(ny - 1, j + 1);
            float py = fy - j;
            for (int x = 0; x < l; x++)
            {
                float fx = (float) borner((x + 0.5f) / carreau - 0.5f, 0, nx - 1);
                int i = Math.min(nx - 1, (int) fx);
                int i2 = Math.min(nx - 1, i + 1);
                float px = fx - i;
                papier[y * l + x] = (clair[j][i] * (1 - px) + clair[j][i2] * px) * (1 - py)
                    + (clair[j2][i] * (1 - px) + clair[j2][i2] * px) * py;
            }
        }
        return papier;
    }

    private static double borner(double v, double min, double max)
    {
        return Math.max(min, Math.min(max, v));
    }

    private static double quantile(float[] valeurs, double q)
    {
        int[] histogramme = new int[1001];
        for (float v : valeurs)
        {
            histogramme[Math.round(v * 1000)]++;
        }
        long seuil = (long) (valeurs.length * q);
        long cumul = 0;
        for (int i = 0; i < histogramme.length; i++)
        {
            cumul += histogramme[i];
            if (cumul >= seuil)
            {
                return i / 1000.0;
            }
        }
        return 1;
    }

    /** Efface les taches isolées (grain du papier, poussières) trop petites pour être un trait. Rend le nombre de points retirés. */
    private static long retirerLesPoussieres(float[] alpha, int l, int h)
    {
        int tailleMin = Math.max(12, alpha.length / 40_000);
        boolean[] vu = new boolean[alpha.length];
        int[] pile = new int[alpha.length];
        long retires = 0;
        for (int depart = 0; depart < alpha.length; depart++)
        {
            if (vu[depart] || alpha[depart] <= 0.02f)
            {
                continue;
            }
            int debut = 0;
            int fin = 0;
            int pleins = 0;
            pile[fin++] = depart;
            vu[depart] = true;
            while (debut < fin)
            {
                int p = pile[debut++];
                pleins += alpha[p] > 0.5f ? 1 : 0;
                int px = p % l;
                int py = p / l;
                for (int dy = -1; dy <= 1; dy++)
                {
                    for (int dx = -1; dx <= 1; dx++)
                    {
                        int x = px + dx;
                        int y = py + dy;
                        if (x < 0 || y < 0 || x >= l || y >= h)
                        {
                            continue;
                        }
                        int v = y * l + x;
                        if (!vu[v] && alpha[v] > 0.02f)
                        {
                            vu[v] = true;
                            pile[fin++] = v;
                        }
                    }
                }
            }
            if (pleins < tailleMin)
            {
                for (int i = 0; i < fin; i++)
                {
                    alpha[pile[i]] = 0;
                }
                retires += pleins;
            }
        }
        return retires;
    }

    // ── Recadrage ───────────────────────────────────────────────────────────────────────────

    private static BufferedImage recadrer(BufferedImage image)
    {
        int l = image.getWidth();
        int h = image.getHeight();
        int[] pixels = image.getRGB(0, 0, l, h, null, 0, l);
        int x1 = l;
        int y1 = h;
        int x2 = -1;
        int y2 = -1;
        for (int i = 0; i < pixels.length; i++)
        {
            if ((pixels[i] >>> 24) > 24)
            {
                x1 = Math.min(x1, i % l);
                x2 = Math.max(x2, i % l);
                y1 = Math.min(y1, i / l);
                y2 = Math.max(y2, i / l);
            }
        }
        if (x2 - x1 < 40 || y2 - y1 < 8)
        {
            throw new BusinessException("La signature est vide ou trop petite : agrandissez-la et recommencez");
        }
        int marge = 4;
        x1 = Math.max(0, x1 - marge);
        y1 = Math.max(0, y1 - marge);
        x2 = Math.min(l - 1, x2 + marge);
        y2 = Math.min(h - 1, y2 + marge);
        int lr = x2 - x1 + 1;
        int hr = y2 - y1 + 1;
        double echelle = Math.min(1.0, (double) LARGEUR_FINALE_MAX / lr);
        BufferedImage sortie = new BufferedImage((int) Math.max(1, Math.round(lr * echelle)),
            (int) Math.max(1, Math.round(hr * echelle)), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sortie.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(image, 0, 0, sortie.getWidth(), sortie.getHeight(), x1, y1, x2 + 1, y2 + 1, null);
        g.dispose();
        return sortie;
    }
}
