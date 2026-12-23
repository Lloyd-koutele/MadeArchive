package made.archive.export.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import made.archive.document.dto.DocumentExportRow;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.TypeAccess;

/** manifest.csv : colonnes alignées, statut réel, verdict d'intégrité, documents non exportés, protection des formules. */
@Tag("unit")
class ManifestCsvTest
{
    private static final String SHA = "a".repeat(64);

    private DocumentExportRow doc(String titre, DocumentStatus statut)
    {
        return new DocumentExportRow(UUID.randomUUID(), titre, "k", TypeAccess.PUBLIC, statut,
            LocalDateTime.of(2026, 1, 15, 10, 0), 1L, "Esp", "Bulletin", "M1", 5L, null,
            SHA, SHA, "sig", new byte[] { 1 }, null, null, 3L, null, null);
    }

    @Test
    void chaqueLigneAAutantDeValeursQueDEntetes()
    {
        ManifestCsv.Ligne l = new ManifestCsv.Ligne(doc("a.pdf", DocumentStatus.ACTIVE), "Esp",
            "Année 2025 - 2026 / DGI / GLSI / M1", "03 Finances", "Bâtiment A / Salle 2 / Carton A",
            "Esp/x/a.pdf", SHA, ManifestCsv.INTEGRITE_OK, "{}");

        assertThat(ManifestCsv.valeurs(l)).hasSameSizeAs(ManifestCsv.ENTETE);
    }

    @Test
    void lesNouvellesInformationsSontAjouteesALaFin_sansDeplacerLesColonnesHistoriques()
    {
        assertThat(ManifestCsv.ENTETE.subList(0, 4)).containsExactly("document_id", "titre", "uo", "dossier");
        assertThat(ManifestCsv.ENTETE.subList(19, 23))
            .containsExactly("activite", "emplacement_physique", "sha256_fichier_exporte", "integrite");
    }

    @Test
    void leStatutEstCeluiDuDocument_unDocumentCorrompuNEstPasActif()
    {
        assertThat(ManifestCsv.statut(DocumentStatus.ACTIVE)).isEqualTo("ACTIF");
        assertThat(ManifestCsv.statut(DocumentStatus.ACTIVE_WARNING)).isEqualTo("ACTIF");
        assertThat(ManifestCsv.statut(DocumentStatus.CORRUPTED)).isEqualTo("CORROMPU");
        assertThat(ManifestCsv.statut(DocumentStatus.CORBEILLE)).isEqualTo("CORBEILLE");
    }

    @Test
    void lIntegriteComparaisonEmpreinteArchiveEtFichierExporte()
    {
        assertThat(ManifestCsv.integrite(SHA, SHA.toUpperCase())).isEqualTo("OK");
        assertThat(ManifestCsv.integrite(SHA, "b".repeat(64))).isEqualTo("ECART");
        assertThat(ManifestCsv.integrite(null, SHA)).isEqualTo("NON_VERIFIE");
    }

    @Test
    void unDocumentNonExporte_figureQuandMemeDansLeManifeste_avecUnCheminVide()
    {
        ManifestCsv.Ligne l = new ManifestCsv.Ligne(doc("perdu.pdf", DocumentStatus.ACTIVE), "Esp", "", "", "",
            "", "", ManifestCsv.INTEGRITE_NON_EXPORTE, "");
        String csv = new String(ManifestCsv.ecrire(List.of(l)), StandardCharsets.UTF_8);

        assertThat(csv.lines().count()).isEqualTo(2);   // en-tête + la ligne
        assertThat(csv).contains("NON_EXPORTE").contains("perdu.pdf");
    }

    @Test
    void uneCelluleQuiCommenceParUnSigneDeFormuleEstNeutralisee_etLesVirgulesEchappees()
    {
        assertThat(ManifestCsv.texte("=HYPERLINK(\"x\")")).startsWith("'=");
        assertThat(ManifestCsv.texte("+221778370157")).startsWith("'+");
        assertThat(ManifestCsv.texte("Bulletin")).isEqualTo("Bulletin");
        assertThat(ManifestCsv.echapper("a,b")).isEqualTo("\"a,b\"");
        assertThat(ManifestCsv.echapper("dit \"oui\"")).isEqualTo("\"dit \"\"oui\"\"\"");
    }
}
