package made.archive;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/**
 * Garde-fou de la structure en modules (un package par domaine : made.archive.&lt;module&gt;.&lt;couche&gt;).
 *
 * Les dépendances entre modules sont listées explicitement dans {@link #DEPENDANCES_AUTORISEES} : c'est la carte
 * actuelle de l'application. Toute NOUVELLE dépendance d'un module vers un autre fait échouer le test, et doit donc
 * être décidée (ajoutée ici) plutôt que subie. À l'inverse, une dépendance supprimée du code doit être retirée de la
 * carte, pour que les progrès de découplage ne soient pas perdus.
 *
 * Les modules commun, stockage, cryptographie et conversion sont des briques de base : ils ne dépendent d'aucun
 * module métier. Les cycles qui subsistent entre modules métier (document, integrite, audit, utilisateur…) sont connus
 * et visibles dans la carte ci-dessous.
 */
class ArchitectureModulesTest
{
    private static final String RACINE = "made.archive.";

    private static final Map<String, Set<String>> DEPENDANCES_AUTORISEES = Map.ofEntries(
        Map.entry("audit", Set.of("commun", "cryptographie", "document", "integrite", "organisation", "utilisateur")),
        Map.entry("classement", Set.of("audit", "commun", "document", "notification", "organisation", "recherche", "utilisateur")),
        Map.entry("commun", Set.of()),
        Map.entry("conversion", Set.of("commun")),
        Map.entry("cryptographie", Set.of("commun")),
        Map.entry("document", Set.of("audit", "classement", "commun", "conversion", "cryptographie", "importweb", "integrite", "notification", "ocr", "organisation", "recherche", "stockage", "utilisateur")),
        Map.entry("export", Set.of("audit", "classement", "commun", "cryptographie", "document", "integrite", "notification", "organisation", "stockage", "utilisateur")),
        Map.entry("importweb", Set.of("audit", "commun", "utilisateur")),
        Map.entry("integrite", Set.of("audit", "commun", "cryptographie", "document", "notification", "ocr", "organisation", "recherche", "stockage", "utilisateur")),
        Map.entry("notification", Set.of("commun", "utilisateur")),
        Map.entry("ocr", Set.of("commun", "conversion", "cryptographie", "document", "integrite", "notification", "organisation", "stockage", "utilisateur")),
        Map.entry("organisation", Set.of("audit", "commun", "document", "notification", "utilisateur")),
        Map.entry("recherche", Set.of("audit", "commun", "document", "organisation", "utilisateur")),
        Map.entry("signature", Set.of("audit", "commun", "conversion", "cryptographie", "document", "integrite", "notification", "ocr", "organisation", "stockage", "utilisateur")),
        Map.entry("stockage", Set.of()),
        Map.entry("utilisateur", Set.of("audit", "commun", "cryptographie", "document", "organisation")));

    private static JavaClasses classes;

    @BeforeAll
    static void importerLesClasses()
    {
        classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("made.archive");
    }

    private static String module(JavaClass c)
    {
        String paquet = c.getPackageName() + ".";
        if (!paquet.startsWith(RACINE))
        {
            return null;
        }
        String reste = paquet.substring(RACINE.length());
        return reste.isEmpty() ? null : reste.substring(0, reste.indexOf('.'));
    }

    @Test
    void toutesLesClassesAppartiennentAUnModuleConnu()
    {
        Set<String> inconnues = new TreeSet<>();
        for (JavaClass c : classes)
        {
            String m = module(c);
            if (m != null && !DEPENDANCES_AUTORISEES.containsKey(m))
            {
                inconnues.add(c.getName());
            }
        }
        assertThat(inconnues)
            .as("classes hors des modules déclarés (ajouter le module à la carte, ou ranger la classe)")
            .isEmpty();
    }

    @Test
    void aucuneNouvelleDependanceEntreModules()
    {
        Set<String> nouvelles = new TreeSet<>();
        for (JavaClass c : classes)
        {
            String source = module(c);
            if (source == null) continue;
            for (Dependency d : c.getDirectDependenciesFromSelf())
            {
                String cible = module(d.getTargetClass());
                if (cible != null && !cible.equals(source)
                    && !DEPENDANCES_AUTORISEES.getOrDefault(source, Set.of()).contains(cible))
                {
                    nouvelles.add(source + " -> " + cible + "   (" + c.getSimpleName() + " -> " + d.getTargetClass().getSimpleName() + ")");
                }
            }
        }
        assertThat(nouvelles)
            .as("dépendances entre modules non déclarées dans DEPENDANCES_AUTORISEES")
            .isEmpty();
    }

    @Test
    void laCarteNeContientAucuneDependanceDisparue()
    {
        Map<String, Set<String>> reelles = new java.util.HashMap<>();
        for (JavaClass c : classes)
        {
            String source = module(c);
            if (source == null) continue;
            for (Dependency d : c.getDirectDependenciesFromSelf())
            {
                String cible = module(d.getTargetClass());
                if (cible != null && !cible.equals(source))
                {
                    reelles.computeIfAbsent(source, k -> new TreeSet<>()).add(cible);
                }
            }
        }
        Set<String> disparues = new TreeSet<>();
        DEPENDANCES_AUTORISEES.forEach((source, cibles) -> cibles.forEach(cible ->
        {
            if (!reelles.getOrDefault(source, Set.of()).contains(cible))
            {
                disparues.add(source + " -> " + cible);
            }
        }));
        assertThat(disparues)
            .as("dépendances de la carte qui n'existent plus dans le code (à retirer de DEPENDANCES_AUTORISEES)")
            .isEmpty();
    }

    @Test
    void personneNeDependDesControleurs()
    {
        noClasses().that().resideOutsideOfPackage("..controller..")
            .should().dependOnClassesThat().resideInAPackage("..controller..")
            .check(classes);
    }

    @Test
    void lesEntitesNeDependentNiDesServicesNiDesControleurs()
    {
        noClasses().that().resideInAPackage("..entite..")
            .should().dependOnClassesThat().resideInAnyPackage("..service..", "..controller..", "..repository..")
            .check(classes);
    }
}
