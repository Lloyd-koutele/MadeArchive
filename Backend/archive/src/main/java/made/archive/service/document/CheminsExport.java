package made.archive.service.document;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Chemins des fichiers dans le ZIP d'export : {@code <unités>/<dossiers réels>/<type>/[Corbeille/]<titre>.pdf}.
 * Les unités organisationnelles ET les dossiers (toute la lignée, du plus haut au plus bas) sont reproduits ; un
 * document sans dossier reste directement sous {@code <unités>/<type>/}.
 *
 * Collisions : sous le répertoire d'une unité cohabitent les premiers niveaux de SES documents (son premier
 * dossier, ou son type s'il n'a pas de dossier) et ses unités enfants. Quand une unité enfant porte le même nom
 * qu'un de ces éléments (insensible à la casse, comme sur macOS/Windows), son répertoire est préfixé de
 * « [UO] » — {@code Esp/[UO] DGI/} pour l'unité, {@code Esp/DGI/} pour le dossier. Sans collision, aucun préfixe.
 *
 * Usage en deux temps : {@link #enregistrer} pour tous les documents, puis {@link #cheminDocument} pour chacun.
 */
final class CheminsExport
{
    static final String PREFIXE_UO = "[UO] ";
    private static final int LONGUEUR_MAX_SEGMENT = 120;
    private static final int LONGUEUR_MAX_DOSSIER = 80;

    /** Chemin d'une unité (tel que fourni par l'export, avant nettoyage) -> premiers niveaux de ses documents (minuscules). */
    private final Map<String, Set<String>> contenuParUnite = new HashMap<>();

    /** Premier passage : mémorise ce que contient directement le répertoire de l'unité de ce document. */
    void enregistrer(String cheminUO, List<String> chaineDossier, String typeNom)
    {
        contenuParUnite
            .computeIfAbsent(cheminUO == null ? "" : cheminUO, k -> new HashSet<>())
            .add(cle(premierNiveau(chaineDossier, typeNom)));
    }

    /** Chemin complet dans le ZIP, sans déduplication (voir DocumentExportGenerationService). */
    String cheminDocument(String cheminUO, List<String> chaineDossier, String typeNom,
                          boolean corbeille, String titre, String repliTitre)
    {
        StringBuilder chemin = new StringBuilder(cheminUnites(cheminUO)).append('/');

        // Toute la lignée des dossiers réels. Un document sans dossier n'a aucun niveau « Sans_dossier » :
        // il est directement sous son type.
        if (chaineDossier != null)
        {
            for (String nom : chaineDossier)
            {
                chemin.append(nettoyerDossier(nom)).append('/');
            }
        }

        chemin.append(nettoyer(typeNom, "Sans_type")).append('/');
        if (corbeille)
        {
            chemin.append("Corbeille/");
        }

        // Le titre archivé inclut déjà ".pdf" — retiré avant d'ajouter l'extension (évite ".pdf.pdf").
        chemin.append(nettoyer(titre, repliTitre).replaceAll("(?i)\\.pdf$", "")).append(".pdf");
        return chemin.toString();
    }

    /** Répertoires des unités ("Esp/DGI/GLSI"), chaque segment préfixé de « [UO] » s'il est en collision. */
    String cheminUnites(String cheminUO)
    {
        if (cheminUO == null || cheminUO.isBlank())
        {
            return "UO";
        }
        String[] segments = cheminUO.split("/");
        StringBuilder resultat = new StringBuilder();
        for (int i = 0; i < segments.length; i++)
        {
            String propre = nettoyer(segments[i], "UO");
            if (i > 0)
            {
                String parent = String.join("/", Arrays.copyOfRange(segments, 0, i));
                Set<String> contenuParent = contenuParUnite.get(parent);
                if (contenuParent != null && contenuParent.contains(cle(propre)))
                {
                    propre = PREFIXE_UO + propre;
                }
                resultat.append('/');
            }
            resultat.append(propre);
        }
        return resultat.toString();
    }

    /** Premier répertoire sous celui de l'unité : le plus haut dossier, sinon le type. */
    private static String premierNiveau(List<String> chaineDossier, String typeNom)
    {
        return chaineDossier != null && !chaineDossier.isEmpty()
            ? nettoyerDossier(chaineDossier.get(0))
            : nettoyer(typeNom, "Sans_type");
    }

    private static String cle(String nom)
    {
        return nom.toLowerCase(Locale.ROOT);
    }

    static String nettoyerDossier(String nom)
    {
        String propre = nettoyer(nom, "Sans_nom");
        return propre.length() > LONGUEUR_MAX_DOSSIER ? propre.substring(0, LONGUEUR_MAX_DOSSIER).trim() : propre;
    }

    static String nettoyer(String nom, String repli)
    {
        if (nom == null)
        {
            return repli;
        }
        String propre = nom.replaceAll("[^\\p{L}\\p{N}_\\-. ]", "_").trim();   // lettres accentuées conservées ; "/", ":", etc. remplacés
        if (propre.isEmpty())
        {
            return repli;
        }
        return propre.length() > LONGUEUR_MAX_SEGMENT ? propre.substring(0, LONGUEUR_MAX_SEGMENT) : propre;
    }

    /** « A / B / C » pour le manifeste ; vide si le document n'a pas de dossier. */
    static String cheminLisible(List<String> chaineDossier)
    {
        return chaineDossier == null ? "" : chaineDossier.stream().collect(Collectors.joining(" / "));
    }
}
