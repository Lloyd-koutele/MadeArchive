package made.archive.integration;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
// Spring Boot 4 a éclaté spring-boot-autoconfigure en modules par domaine —
// ces classes ne sont plus dans spring-boot-autoconfigure (vérifié dans les
// jars, pas supposé) : sécurité -> spring-boot-security, Redis ->
// spring-boot-data-redis, @EntityScan -> spring-boot-persistence.
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import made.archive.export.config.DocumentExportProperties;
import made.archive.export.dto.ExportApercuDocumentDto;
import made.archive.export.dto.ExportApercuRequestDto;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.GroupeAccess;
import made.archive.document.entite.Retention;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.document.entite.TypeAccess;
import made.archive.document.entite.TypeDocument;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.GroupeAccessRepository;
import made.archive.utilisateur.repository.RoleRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.organisation.repository.UniteOrganisationnelleRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.export.service.DocumentExportService;
import made.archive.notification.service.NotificationService;
import made.archive.audit.service.AuditLogService;
import made.archive.organisation.service.UniteOrganisationnelleService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Test d'intégration — voir 5.9 et 5.10 du mémoire : exerce la VRAIE requête
 * JPQL (DocumentRepository.findForExport) contre une VRAIE PostgreSQL
 * éphémère (Testcontainers), pas une base H2 de substitution ni des mocks
 * sur les requêtes. Seules les dépendances SANS rapport avec la couche
 * données (autorité UO, notifications, audit, génération asynchrone) sont
 * simulées — le but est de vérifier la jointure UO/status réelle, exactement
 * le genre de régression qu'un mock de repository ne peut pas détecter.
 *
 * Contexte MINIMAL fait à la main (TestJpaConfig ci-dessous), pas
 * l'application complète (qui échouerait à démarrer sans MinIO/Ollama/
 * Meilisearch/HSM réellement disponibles) — @DataJpaTest aurait fait
 * exactement ça, mais Spring Boot 4 a supprimé cette tranche de test
 * (org.springframework.boot.test.autoconfigure.orm.jpa n'existe plus dans
 * spring-boot-test-autoconfigure:4.0.6 — vérifié directement dans le jar).
 */
@Tag("integration")
@SpringBootTest(classes = DocumentExportIntegrationTest.TestJpaConfig.class,
                 webEnvironment = SpringBootTest.WebEnvironment.NONE,
                 // Base Testcontainers VIDE : Hibernate crée le schéma (les migrations
                 // Flyway V2+ supposent un schéma de production déjà baseliné), et
                 // schema.sql (contraintes CHECK de prod) n'a pas à être rejoué ici.
                 properties = {
                     "spring.jpa.hibernate.ddl-auto=create-drop",
                     "spring.flyway.enabled=false",
                     "spring.sql.init.mode=never"
                 })
@Testcontainers
class DocumentExportIntegrationTest
{
    @Configuration
    @EnableAutoConfiguration(exclude = {
        SecurityAutoConfiguration.class,
        UserDetailsServiceAutoConfiguration.class,
        DataRedisAutoConfiguration.class,
        DataRedisReactiveAutoConfiguration.class
    })
    @EntityScan(basePackages = "made.archive")
    @EnableJpaRepositories(basePackages = "made.archive")
    static class TestJpaConfig
    {
        // DocumentExportService DOIT être un vrai bean Spring, pas construit à
        // la main (new DocumentExportService(...)) : son @Transactional(readOnly)
        // ne s'applique qu'à travers le proxy Spring — sans lui, la session
        // Hibernate se referme dès le retour de documentRepository.findForExport(),
        // et l'accès lazy à groupe.getMembres() dans estMembre() lève
        // LazyInitializationException. Repéré via ce troisième run CI (5.10.3).
        @Bean
        UniteOrganisationnelleService uniteOrganisationnelleService()
        {
            return org.mockito.Mockito.mock(UniteOrganisationnelleService.class);
        }

        @Bean
        DocumentExportService documentExportService(
            DocumentRepository documentRepository,
            UniteOrganisationnelleService uniteOrganisationnelleService)
        {
            return new DocumentExportService(
                documentRepository,
                org.mockito.Mockito.mock(made.archive.export.repository.ExportJobRepository.class),
                uniteOrganisationnelleService,
                org.mockito.Mockito.mock(NotificationService.class),
                org.mockito.Mockito.mock(AuditLogService.class),
                new DocumentExportProperties());
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired private DocumentRepository documentRepository;
    @Autowired private UniteOrganisationnelleRepository uoRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private TypeDocumentRepository typeDocumentRepository;
    @Autowired private GroupeAccessRepository groupeAccessRepository;
    @Autowired private made.archive.classement.repository.DossierRepository dossierRepository;
    @Autowired private made.archive.classement.repository.PhysicalLocationRepository physicalLocationRepository;
    @Autowired private made.archive.classement.repository.PlanClassementNoeudRepository planClassementNoeudRepository;
    @Autowired private DocumentExportService documentExportService;
    @Autowired private UniteOrganisationnelleService uniteOrganisationnelleServiceMock;

    @Test
    void lApercuNeRenvoieQueLesDocumentsDuPerimetreVisiblesEtVivants()
    {
        // ── Fixture : deux UO, un type de document, un admin ────────────────
        UniteOrganisationnelle uo1 = uoRepository.save(nouvelleUo("UO-Une"));
        UniteOrganisationnelle uo2 = uoRepository.save(nouvelleUo("UO-Deux")); // hors périmètre demandé

        Role roleAdmin = roleRepository.save(new Role(null, Role_Name.ADMIN));
        Role roleArchiviste = roleRepository.save(new Role(null, Role_Name.ARCHIVISTE));

        User admin = userRepository.save(nouvelUtilisateur("admin@test.local", roleAdmin));
        User autreArchiviste = userRepository.save(nouvelUtilisateur("autre@test.local", roleArchiviste));

        TypeDocument type = typeDocumentRepository.save(nouveauTypeDocument(uo1, admin));

        GroupeAccess groupePrive = groupeAccessRepository.save(nouveauGroupe(List.of(autreArchiviste)));

        // ── Documents : public (UO1), privé sans l'admin comme membre (UO1),
        //    supprimé (UO1, doit être exclu), et dans une AUTRE UO (UO2, hors
        //    périmètre demandé) ──────────────────────────────────────────────
        Document docPublicUo1  = documentRepository.save(
            nouveauDocument("Public UO1", TypeAccess.PUBLIC, uo1, type, admin, null, DocumentStatus.ACTIVE));
        Document docPriveUo1   = documentRepository.save(
            nouveauDocument("Privé UO1", TypeAccess.PRIVE, uo1, type, admin, groupePrive, DocumentStatus.ACTIVE));
        documentRepository.save(
            nouveauDocument("Supprimé UO1", TypeAccess.PUBLIC, uo1, type, admin, null, DocumentStatus.DELETED));
        documentRepository.save(
            nouveauDocument("Public UO2", TypeAccess.PUBLIC, uo2, type, admin, null, DocumentStatus.ACTIVE));

        // ── Service RÉEL (bean Spring, voir TestJpaConfig) — son @Transactional
        //    doit passer par le proxy Spring pour garder la session Hibernate
        //    ouverte jusqu'à l'accès lazy à groupe.getMembres() ──────────────
        when(uniteOrganisationnelleServiceMock.getUoIdsSousAutorite(admin)).thenReturn(null); // ADMIN global

        ExportApercuRequestDto requete = new ExportApercuRequestDto();
        requete.setUoIds(List.of(uo1.getId()));
        requete.setExcludeCorbeille(false);

        List<ExportApercuDocumentDto> resultat = documentExportService.apercu(requete, admin);

        // Public UO1 visible ; privé UO1 EXCLU (admin n'en est pas membre,
        // pas d'élévation demandée) ; supprimé EXCLU ; UO2 EXCLU (hors périmètre).
        assertThat(resultat)
            .extracting(ExportApercuDocumentDto::getId)
            .containsExactly(docPublicUo1.getId());

        assertThat(resultat)
            .extracting(ExportApercuDocumentDto::getId)
            .doesNotContain(docPriveUo1.getId());
    }

    @Test
    void lExportEnrichiRemonteEmpreintesJetonEtSortFinal()
    {
        UniteOrganisationnelle uo = uoRepository.save(nouvelleUo("UO-Enrichi"));
        Role roleAdmin = roleRepository.save(new Role(null, Role_Name.ADMIN));
        User admin = userRepository.save(nouvelUtilisateur("enrichi@test.local", roleAdmin));

        TypeDocument type = nouveauTypeDocument(uo, admin);
        type.getRetention().setSortFinal(made.archive.document.entite.SortFinal.DETRUIRE);
        type = typeDocumentRepository.save(type);

        Document doc = nouveauDocument("Avec preuves", TypeAccess.PUBLIC, uo, type, admin, null, DocumentStatus.ACTIVE);
        doc.setHorodatageToken(new byte[] { 1, 2, 3 });
        doc.setHorodatageDate(java.time.Instant.parse("2026-01-01T00:00:00Z"));
        doc.setPkiSignature("c2lnbmF0dXJl");
        final Document docAvec = documentRepository.save(doc);
        // Sans dossier, sans jeton : doit quand même remonter (LEFT JOIN dossier, pas d'INNER JOIN caché).
        Document nu = documentRepository.save(
            nouveauDocument("Sans preuves", TypeAccess.PUBLIC, uo, type, admin, null, DocumentStatus.ACTIVE));

        List<made.archive.document.dto.DocumentExportRow> rows =
            documentRepository.findAllByIdPourExport(List.of(docAvec.getId(), nu.getId()));

        assertThat(rows).hasSize(2);
        made.archive.document.dto.DocumentExportRow avec = rows.stream()
            .filter(r -> r.id().equals(docAvec.getId())).findFirst().orElseThrow();
        assertThat(avec.pdfaSha256()).isEqualTo(docAvec.getPdfaSha256());
        assertThat(avec.originalSha256()).isEqualTo(docAvec.getOriginalSha256());
        assertThat(avec.horodatageToken()).containsExactly(1, 2, 3);
        assertThat(avec.pkiSignature()).isEqualTo("c2lnbmF0dXJl");
        assertThat(avec.retentionYears()).isEqualTo(10L);
        assertThat(avec.sortFinal()).isEqualTo(made.archive.document.entite.SortFinal.DETRUIRE);

        made.archive.document.dto.DocumentExportRow sans = rows.stream()
            .filter(r -> r.id().equals(nu.getId())).findFirst().orElseThrow();
        assertThat(sans.horodatageToken()).isNull();
        assertThat(sans.pkiSignature()).isNull();
    }

    @Test
    void lesRequetesDExportRemontentLaLigneeDesDossiersEtDeLEmplacementPhysique()
    {
        UniteOrganisationnelle uo = uoRepository.save(nouvelleUo("UO-Lignee"));
        Role roleAdmin = roleRepository.save(new Role(null, Role_Name.ADMIN));
        User admin = userRepository.save(nouvelUtilisateur("lignee@test.local", roleAdmin));
        TypeDocument type = typeDocumentRepository.save(nouveauTypeDocument(uo, admin));

        // Dossiers imbriqués : Année 2025 - 2026 > DGI > M1
        made.archive.classement.entite.Dossier annee = dossierRepository.save(nouveauDossier("Année 2025 - 2026", null, uo, admin));
        made.archive.classement.entite.Dossier dgi = dossierRepository.save(nouveauDossier("DGI", annee, uo, admin));
        made.archive.classement.entite.Dossier m1 = dossierRepository.save(nouveauDossier("M1", dgi, uo, admin));

        // Emplacement physique : Bâtiment A > Carton A
        made.archive.classement.entite.PhysicalLocation batiment = physicalLocationRepository.save(nouvelEmplacement("Bâtiment A", null, uo, admin));
        made.archive.classement.entite.PhysicalLocation carton = physicalLocationRepository.save(nouvelEmplacement("Carton A", batiment, uo, admin));

        Document doc = nouveauDocument("Bulletin", TypeAccess.PUBLIC, uo, type, admin, null, DocumentStatus.ACTIVE);
        doc.setDossier(m1);
        doc.setPhysicalLocation(carton);
        final Document saved = documentRepository.save(doc);

        made.archive.document.dto.DocumentExportRow row = documentRepository.findAllByIdPourExport(List.of(saved.getId())).get(0);
        assertThat(row.dossierId()).isEqualTo(m1.getId());
        assertThat(row.physicalLocationId()).isEqualTo(carton.getId());

        // Projections plates utilisées pour reconstruire les chemins complets (hors session Hibernate).
        List<Object[]> dossiers = dossierRepository.findDossiersPourExport(List.of(uo.getId()));
        assertThat(dossiers).extracting(r -> (String) r[1]).contains("Année 2025 - 2026", "DGI", "M1");
        assertThat(dossiers.stream().filter(r -> r[0].equals(m1.getId())).findFirst().orElseThrow()[2]).isEqualTo(dgi.getId());

        List<Object[]> emplacements = physicalLocationRepository.findEmplacementsPourExport(List.of(uo.getId()));
        assertThat(emplacements).extracting(r -> (String) r[1]).contains("Bâtiment A", "Carton A");
        assertThat(emplacements.stream().filter(r -> r[0].equals(carton.getId())).findFirst().orElseThrow()[2]).isEqualTo(batiment.getId());

        // Le plan de classement répond aussi (aucun nœud ici : la requête doit simplement s'exécuter).
        assertThat(planClassementNoeudRepository.findNoeudsPourExport(List.of(uo.getId()))).isEmpty();
    }

    // ── Fixtures ─────────────────────────────────────────────────────────

    private made.archive.classement.entite.Dossier nouveauDossier(String nom, made.archive.classement.entite.Dossier parent,
                                                       UniteOrganisationnelle uo, User createur)
    {
        made.archive.classement.entite.Dossier d = new made.archive.classement.entite.Dossier();
        d.setNom(nom);
        d.setParent(parent);
        d.setUniteOrganisationnelle(uo);
        d.setCreePar(createur);
        d.setCreateAt(LocalDateTime.now());
        return d;
    }

    private made.archive.classement.entite.PhysicalLocation nouvelEmplacement(String nom, made.archive.classement.entite.PhysicalLocation parent,
                                                                   UniteOrganisationnelle uo, User createur)
    {
        made.archive.classement.entite.PhysicalLocation l = new made.archive.classement.entite.PhysicalLocation();
        l.setName(nom);
        l.setParent(parent);
        l.setUniteOrganisationnelle(uo);
        l.setCreatedBy(createur);
        l.setStoragePoint(parent != null);
        if (parent != null) l.setCapaciteMax(100);
        return l;
    }

    private UniteOrganisationnelle nouvelleUo(String nom)
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom(nom);
        return uo;
    }

    private User nouvelUtilisateur(String email, Role role)
    {
        User u = new User();
        u.setNom("Nom");
        u.setPrenom("Prenom");
        u.setEmail(email);
        u.setPassword("hash-de-test");
        u.setActif(true);
        // @NotBlank ET unique sur User.telephone — oublié à l'écriture initiale
        // de cette fixture, cause réelle d'un ConstraintViolationException
        // détecté en CI (voir 5.10.3) : dérivé de l'email pour rester unique
        // sans dépendre de l'ordre d'appel.
        u.setTelephone("+221" + Math.abs(email.hashCode() % 100000000));
        Set<Role> roles = new HashSet<>();
        roles.add(role);
        u.setRoles(roles);
        return u;
    }

    private TypeDocument nouveauTypeDocument(UniteOrganisationnelle uo, User createur)
    {
        TypeDocument type = new TypeDocument();
        type.setNom("Type de test");
        // Retention.createAt est @NotNull — l'initialisateur par défaut du champ
        // (LocalDateTime.now()) est écrasé par ce constructeur @AllArgsConstructor
        // dès qu'on lui passe explicitement les arguments, null y compris.
        type.setRetention(new Retention(null, 10L, 0L, LocalDateTime.now(), made.archive.document.entite.SortFinal.CONSERVER));
        type.setUniteOrganisationnelle(uo);
        type.setUser(createur); // @NotNull — oublié à l'écriture initiale, voir 5.10.3
        return type;
    }

    private GroupeAccess nouveauGroupe(List<User> membres)
    {
        GroupeAccess groupe = new GroupeAccess();
        groupe.setMembres(membres);
        // NOT NULL en base mais sans annotation Bean Validation (@NotNull) —
        // ne remonte donc pas en ConstraintViolationException comme les
        // autres oublis (User.telephone, TypeDocument.user) mais directement
        // en DataIntegrityViolationException au flush SQL. Repéré via ce
        // deuxième run CI (voir 5.10.3).
        groupe.setCreateAt(LocalDate.now());
        return groupe;
    }

    private Document nouveauDocument(String titre, TypeAccess access, UniteOrganisationnelle uo,
                                      TypeDocument type, User uploadedBy, GroupeAccess groupe,
                                      DocumentStatus status)
    {
        Document d = new Document();
        d.setTitre(titre);
        d.setAccess(access);
        d.setOriginalSha256(UUID.randomUUID().toString().replace("-", "").repeat(2).substring(0, 64));
        d.setPdfaSha256(UUID.randomUUID().toString().replace("-", "").repeat(2).substring(0, 64));
        d.setStorageKey("pdfa/test/" + UUID.randomUUID() + ".pdf");
        d.setStatus(status);
        d.setIntegrityLevel(made.archive.integrite.entite.IntegrityLevel.STANDARD);
        d.setUniteOrganisationnelle(uo);
        d.setTypeDocument(type);
        d.setUploadedBy(uploadedBy);
        d.setGroupe(groupe);
        d.setCreateAt(LocalDateTime.now());
        d.setVersion(1L);
        d.setDerniereVersion(true);
        return d;
    }
}
