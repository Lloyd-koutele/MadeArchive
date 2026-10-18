package made.archive.service.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Arborescence du ZIP d'export : unités + lignée des dossiers réels + type, avec préfixe « [UO] » en cas de collision. */
@Tag("unit")
class CheminsExportTest
{
    private static final List<String> M1 = List.of("Année 2025 - 2026", "DGI", "GLSI", "M1");

    @Test
    void laLigneeComplete_desDossiers_estReproduite_avantLeType()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", M1, "Bulletin");

        assertThat(c.cheminDocument("Esp", M1, "Bulletin", false, "bulletin_dieng.pdf", "id"))
            .isEqualTo("Esp/Année 2025 - 2026/DGI/GLSI/M1/Bulletin/bulletin_dieng.pdf");
    }

    @Test
    void lesCaracteresInterditsSontRemplaces_maisPasLesAccents()
    {
        assertThat(CheminsExport.nettoyer("Relevé: 2025/2026?", "x")).isEqualTo("Relevé_ 2025_2026_");
    }

    @Test
    void unDocumentSansDossier_restedirectementSousSonType()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", List.of(), "Facture");

        assertThat(c.cheminDocument("Esp", List.of(), "Facture", false, "facture.pdf", "id"))
            .isEqualTo("Esp/Facture/facture.pdf");
    }

    @Test
    void lesUnitesEnfants_sontImbriqueesSousLeurParent_avecLeursPropresDossiers()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", List.of("Archives"), "Note");
        c.enregistrer("Esp/DGI/GLSI", List.of("Promo 1"), "Note");

        assertThat(c.cheminDocument("Esp/DGI/GLSI", List.of("Promo 1"), "Note", false, "n.pdf", "id"))
            .isEqualTo("Esp/DGI/GLSI/Promo 1/Note/n.pdf");
    }

    @Test
    void uneUniteEnfantDeMemeNomQuUnDossier_estPrefixee_pasLeDossier()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", List.of("DGI", "L1"), "Bulletin");      // dossier « DGI » dans Esp
        c.enregistrer("Esp/DGI", List.of(), "Bulletin");              // unité enfant « DGI »

        assertThat(c.cheminDocument("Esp", List.of("DGI", "L1"), "Bulletin", false, "a.pdf", "id"))
            .isEqualTo("Esp/DGI/L1/Bulletin/a.pdf");
        assertThat(c.cheminDocument("Esp/DGI", List.of(), "Bulletin", false, "b.pdf", "id"))
            .isEqualTo("Esp/[UO] DGI/Bulletin/b.pdf");
    }

    @Test
    void lacollisionEstInsensibleALaCasse_etCouvreAussiUnTypeSansDossier()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", List.of(), "Facture");                   // type « Facture » directement sous Esp
        c.enregistrer("Esp/facture", List.of(), "Note");              // unité enfant « facture »

        assertThat(c.cheminUnites("Esp/facture")).isEqualTo("Esp/[UO] facture");
    }

    @Test
    void sansCollision_aucunPrefixe_etUnDocumentDeLaCorbeilleVaDansSonSousDossier()
    {
        CheminsExport c = new CheminsExport();
        c.enregistrer("Esp", List.of("Archives"), "Note");
        c.enregistrer("Esp/DGI", List.of(), "Note");

        assertThat(c.cheminUnites("Esp/DGI")).isEqualTo("Esp/DGI");
        assertThat(c.cheminDocument("Esp/DGI", List.of(), "Note", true, "n.pdf", "id"))
            .isEqualTo("Esp/DGI/Note/Corbeille/n.pdf");
    }

    @Test
    void lesNomsDeDossierTropLongs_sontTronques_etLeManifesteGardeLeCheminComplet()
    {
        String long100 = "x".repeat(100);
        assertThat(CheminsExport.nettoyerDossier(long100)).hasSize(80);
        assertThat(CheminsExport.cheminLisible(M1)).isEqualTo("Année 2025 - 2026 / DGI / GLSI / M1");
        assertThat(CheminsExport.cheminLisible(List.of())).isEmpty();
    }
}
