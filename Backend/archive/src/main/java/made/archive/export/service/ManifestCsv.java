package made.archive.export.service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.List;

import made.archive.document.dto.DocumentExportRow;
import made.archive.document.entite.DocumentStatus;

/**
 * manifest.csv du ZIP d'export : une ligne par document DEMANDÉ — y compris ceux qui n'ont pas pu être exportés
 * (intégrité « NON_EXPORTE », chemin vide), pour que le manifeste ne laisse jamais croire que tout y est.
 *
 * Les colonnes historiques gardent leur position ; les nouvelles (activité, emplacement physique, empreinte du
 * fichier réellement exporté, verdict d'intégrité) sont ajoutées à la fin.
 */
final class ManifestCsv
{
    static final String INTEGRITE_OK = "OK";
    static final String INTEGRITE_ECART = "ECART";
    static final String INTEGRITE_NON_VERIFIE = "NON_VERIFIE";
    static final String INTEGRITE_NON_EXPORTE = "NON_EXPORTE";

    private static final DateTimeFormatter JOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    static final List<String> ENTETE = List.of(
        "document_id", "titre", "uo", "dossier", "type", "statut", "acces", "archive_le", "chemin_dans_zip",
        "sha256_pdfa", "sha256_original", "format", "echeance_conservation", "duree_conservation_annees",
        "sort_final", "horodatage_rfc3161", "jeton_tsr", "signature_pki", "metadonnees_json",
        "activite", "emplacement_physique", "sha256_fichier_exporte", "integrite");

    /** Ce qu'il faut savoir d'un document pour écrire sa ligne (les chemins sont déjà calculés par l'appelant). */
    record Ligne(DocumentExportRow doc, String cheminUO, String dossier, String activite, String emplacement,
                 String cheminDansZip, String sha256Exporte, String integrite, String metadonneesJson) {}

    private ManifestCsv() {}

    static byte[] ecrire(List<Ligne> lignes)
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF }); // BOM UTF-8 : Excel affiche sinon mal les accents
        out.writeBytes((String.join(",", ENTETE) + "\n").getBytes(StandardCharsets.UTF_8));

        for (Ligne l : lignes)
        {
            String[] v = valeurs(l);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < v.length; i++)
            {
                if (i > 0) sb.append(',');
                sb.append(echapper(v[i]));
            }
            sb.append('\n');
            out.writeBytes(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    static String[] valeurs(Ligne l)
    {
        DocumentExportRow d = l.doc();
        boolean token = d.horodatageToken() != null && d.horodatageToken().length > 0;
        boolean signature = d.pkiSignature() != null && !d.pkiSignature().isBlank();
        return new String[] {
            d.id().toString(),
            texte(d.titre()),
            texte(l.cheminUO()),
            texte(l.dossier()),
            texte(d.typeDocumentNom()),
            statut(d.status()),
            d.access() != null ? d.access().name() : "",
            d.createAt() != null ? d.createAt().format(JOUR) : "",
            l.cheminDansZip() != null ? l.cheminDansZip() : "",
            nullSafe(d.pdfaSha256()),
            nullSafe(d.originalSha256()),
            "application/pdf (PDF/A)",
            d.retentionUntil() != null ? d.retentionUntil().format(JOUR) : "",
            d.retentionYears() != null ? d.retentionYears().toString() : "",
            d.sortFinal() != null ? d.sortFinal().name() : "",
            d.horodatageDate() != null ? d.horodatageDate().toString() : "",
            token ? "OUI" : "NON",
            signature ? "OUI" : "NON",
            nullSafe(l.metadonneesJson()),
            texte(l.activite()),
            texte(l.emplacement()),
            nullSafe(l.sha256Exporte()),
            l.integrite(),
        };
    }

    /** Statut réel du document (un document corrompu n'est pas « actif »). */
    static String statut(DocumentStatus s)
    {
        if (s == null) return "";
        return switch (s)
        {
            case CORBEILLE -> "CORBEILLE";
            case CORRUPTED -> "CORROMPU";
            case MISSING -> "INTROUVABLE";
            case DELETED -> "SUPPRIME";
            case PENDING -> "EN_ATTENTE";
            case ACTIVE, ACTIVE_WARNING -> "ACTIF";
        };
    }

    /** Compare l'empreinte archivée à celle des octets réellement écrits dans le ZIP. */
    static String integrite(String attendu, String reel)
    {
        if (attendu == null || attendu.isBlank() || reel == null) return INTEGRITE_NON_VERIFIE;
        return attendu.equalsIgnoreCase(reel) ? INTEGRITE_OK : INTEGRITE_ECART;
    }

    /**
     * Champs de texte libre (titre, noms…) : un tableur interprète comme une FORMULE toute cellule qui commence par
     * = + - @ (ou tabulation / retour chariot) — un titre malveillant pourrait ainsi exécuter du code à l'ouverture
     * du manifeste. On préfixe d'une apostrophe, comme le recommande l'OWASP.
     */
    static String texte(String valeur)
    {
        if (valeur == null || valeur.isEmpty()) return "";
        char c = valeur.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + valeur : valeur;
    }

    static String echapper(String valeur)
    {
        if (valeur == null || valeur.isEmpty()) return "";
        if (valeur.contains(",") || valeur.contains("\"") || valeur.contains("\n") || valeur.contains("\r"))
        {
            return "\"" + valeur.replace("\"", "\"\"") + "\"";
        }
        return valeur;
    }

    private static String nullSafe(String v)
    {
        return v != null ? v : "";
    }
}
