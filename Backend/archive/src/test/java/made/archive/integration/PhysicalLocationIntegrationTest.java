package made.archive.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import made.archive.classement.dto.PhysicalLocationArborescenceRequestDto;
import made.archive.classement.dto.PhysicalLocationNodeDto;
import made.archive.classement.dto.PhysicalLocationTreeNodeDto;
import made.archive.organisation.dto.UniteOrganisationnelleDto;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.classement.entite.Dossier;
import made.archive.integrite.entite.IntegrityLevel;
import made.archive.document.entite.Retention;
import made.archive.document.entite.SortFinal;
import made.archive.document.entite.TypeAccess;
import made.archive.document.entite.TypeDocument;
import made.archive.classement.entite.PhysicalLocation;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.document.repository.DocumentRepository;
import made.archive.classement.repository.DossierRepository;
import made.archive.classement.repository.PhysicalLocationRepository;
import made.archive.utilisateur.repository.RoleRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.organisation.repository.UniteOrganisationnelleRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;
import made.archive.classement.service.PhysicalLocationService;
import made.archive.organisation.service.UniteOrganisationnelleService;

/**
 * Emplacements physiques : un nœud devenu "chemin" ne garde ni capacité ni contrainte (jamais une erreur pour une valeur
 * résiduelle), et une racine de l'UO ne devient jamais point de stockage.
 */
@Tag("integration")
@SpringBootTest(classes = PhysicalLocationIntegrationTest.Config.class,
                 webEnvironment = SpringBootTest.WebEnvironment.NONE,
                 properties = {
                     "spring.jpa.hibernate.ddl-auto=create-drop",
                     "spring.flyway.enabled=false",
                     "spring.sql.init.mode=never"
                 })
@Testcontainers
class PhysicalLocationIntegrationTest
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
    static class Config
    {
        @Bean UniteOrganisationnelleService uniteOrganisationnelleService() { return mock(UniteOrganisationnelleService.class); }

        @Bean
        PhysicalLocationService physicalLocationService(
            PhysicalLocationRepository locationRepository, UniteOrganisationnelleRepository uoRepository,
            DocumentRepository documentRepository, UniteOrganisationnelleService uoService,
            TypeDocumentRepository typeDocumentRepository, DossierRepository dossierRepository)
        {
            return new PhysicalLocationService(locationRepository, uoRepository, documentRepository, uoService,
                mock(AuditLogService.class), typeDocumentRepository, dossierRepository);
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired private PhysicalLocationService service;
    @Autowired private PhysicalLocationRepository locationRepository;
    @Autowired private UniteOrganisationnelleRepository uoRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UniteOrganisationnelleService uoServiceMock;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private TypeDocumentRepository typeDocumentRepository;
    @Autowired private DossierRepository dossierRepository;

    private User archiviste(UniteOrganisationnelle uo)
    {
        Role role = roleRepository.save(new Role(null, Role_Name.ARCHIVISTE));
        User u = new User();
        u.setNom("Nom"); u.setPrenom("Prenom"); u.setEmail("emp@test.local"); u.setPassword("x"); u.setActif(true);
        u.setTelephone("+221700000042");
        Set<Role> roles = new HashSet<>();
        roles.add(role);
        u.setRoles(roles);
        u = userRepository.save(u);
        UniteOrganisationnelleDto dto = new UniteOrganisationnelleDto();
        dto.setId(uo.getId());
        when(uoServiceMock.getUOActuelleUser(any())).thenReturn(Optional.of(dto));
        return u;
    }

    private PhysicalLocationTreeNodeDto noeud(String nom, boolean stockage, Integer capacite, PhysicalLocationTreeNodeDto... enfants)
    {
        PhysicalLocationTreeNodeDto n = new PhysicalLocationTreeNodeDto();
        n.setName(nom);
        n.setStoragePoint(stockage);
        n.setCapaciteMax(capacite);
        n.setModeContrainte("LIBRE");
        n.setChildren(new java.util.ArrayList<>(List.of(enfants)));
        return n;
    }

    private PhysicalLocationNodeDto creer(UniteOrganisationnelle uo, User ed, PhysicalLocationTreeNodeDto racine)
    {
        PhysicalLocationArborescenceRequestDto r = new PhysicalLocationArborescenceRequestDto();
        r.setUniteOrganisationnelleId(uo.getId());
        r.setNode(racine);
        return service.creerArborescence(r, ed);
    }

    @Test
    @Transactional
    void unNoeudCheminAvecUneCapaciteResiduelleNEstPasUneErreur_laCapaciteEstIgnoree()
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom("UO-Emplacements");
        uo = uoRepository.save(uo);
        User ed = archiviste(uo);

        // Scénario : "Cartons A" créé en point de stockage avec une capacité, puis repassé en chemin avant "Créer"
        PhysicalLocationNodeDto racine = creer(uo, ed, noeud("Batiment B", false, null,
            noeud("Cartons A", false, 50)));

        assertThat(racine.getChildren()).hasSize(1);
        PhysicalLocation cartons = locationRepository.findById(racine.getChildren().get(0).getId()).orElseThrow();
        assertThat(cartons.isStoragePoint()).isFalse();
        assertThat(cartons.getCapaciteMax()).isNull();      // la capacité résiduelle a disparu
    }

    @Test
    @Transactional
    void repasserUnPointDeStockageEnCheminEfface_capaciteEtContrainte()
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom("UO-Conversion");
        uo = uoRepository.save(uo);
        User ed = archiviste(uo);

        PhysicalLocationNodeDto racine = creer(uo, ed, noeud("Batiment", false, null,
            noeud("Boite", true, 10)));
        var boiteId = racine.getChildren().get(0).getId();
        assertThat(locationRepository.findById(boiteId).orElseThrow().getCapaciteMax()).isEqualTo(10);

        service.changerTypeStockage(boiteId, false, null, ed);

        PhysicalLocation boite = locationRepository.findById(boiteId).orElseThrow();
        assertThat(boite.isStoragePoint()).isFalse();
        assertThat(boite.getCapaciteMax()).isNull();
        assertThat(boite.getModeContrainte()).isEqualTo(made.archive.classement.entite.LocationModeContrainte.LIBRE);

        // Un nœud qui n'est pas une racine peut redevenir un point de stockage... à condition de donner sa capacité
        assertThatThrownBy(() -> service.changerTypeStockage(boiteId, true, null, ed))
            .isInstanceOf(BusinessException.class).hasMessageContaining("obligatoire");
        assertThat(locationRepository.findById(boiteId).orElseThrow().isStoragePoint()).isFalse();   // rien n'a été modifié

        var converti = service.changerTypeStockage(boiteId, true, 25, ed);
        assertThat(converti.isStoragePoint()).isTrue();
        assertThat(locationRepository.findById(boiteId).orElseThrow().getCapaciteMax()).isEqualTo(25);
    }

    @Test
    @Transactional
    void uneCapaciteEstObligatoire_pasDEmplacementIllimite()
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom("UO-Capacite");
        uo = uoRepository.save(uo);
        final UniteOrganisationnelle uoFinale = uo;
        User ed = archiviste(uo);

        // Création : un point de stockage sans capacité, ou avec une capacité nulle, est refusé
        assertThatThrownBy(() -> creer(uoFinale, ed, noeud("Batiment", false, null, noeud("Boite", true, null))))
            .isInstanceOf(BusinessException.class).hasMessageContaining("obligatoire");
        assertThatThrownBy(() -> creer(uoFinale, ed, noeud("Batiment 2", false, null, noeud("Boite", true, 0))))
            .isInstanceOf(BusinessException.class).hasMessageContaining("au moins 1");

        // Modification : la capacité ne peut pas être retirée
        PhysicalLocationNodeDto racine = creer(uoFinale, ed, noeud("Batiment 3", false, null, noeud("Boite", true, 10)));
        var boiteId = racine.getChildren().get(0).getId();
        assertThatThrownBy(() -> service.definirCapacite(boiteId, null, ed))
            .isInstanceOf(BusinessException.class).hasMessageContaining("obligatoire");
        assertThat(locationRepository.findById(boiteId).orElseThrow().getCapaciteMax()).isEqualTo(10);

        assertThat(service.definirCapacite(boiteId, 40, ed).getCapaciteMax()).isEqualTo(40);
    }

    @Test
    @Transactional
    void uneRacineDeLUONeDevientJamaisUnPointDeStockage()
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom("UO-Racine");
        uo = uoRepository.save(uo);
        User ed = archiviste(uo);

        PhysicalLocationNodeDto racine = creer(uo, ed, noeud("Batiment A", false, null));

        assertThatThrownBy(() -> service.changerTypeStockage(racine.getId(), true, 10, ed))
            .isInstanceOf(BusinessException.class).hasMessageContaining("racine");
    }

    private Document document(UniteOrganisationnelle uo, TypeDocument type, User auteur, PhysicalLocation lieu, Dossier dossier, DocumentStatus statut)
    {
        Document d = new Document();
        d.setTitre("Doc " + java.util.UUID.randomUUID());
        d.setAccess(TypeAccess.PUBLIC);
        d.setOriginalSha256(java.util.UUID.randomUUID().toString().replace("-", "").repeat(2).substring(0, 64));
        d.setPdfaSha256(java.util.UUID.randomUUID().toString().replace("-", "").repeat(2).substring(0, 64));
        d.setStorageKey("pdfa/" + java.util.UUID.randomUUID() + ".pdf");
        d.setStatus(statut);
        d.setIntegrityLevel(IntegrityLevel.STANDARD);
        d.setUniteOrganisationnelle(uo);
        d.setTypeDocument(type);
        d.setUploadedBy(auteur);
        d.setCreateAt(LocalDateTime.of(2026, 1, 15, 10, 0));
        d.setVersion(1L);
        d.setDerniereVersion(true);
        d.setPhysicalLocation(lieu);
        d.setDossier(dossier);
        return documentRepository.save(d);
    }

    @Test
    @Transactional
    void leContenuReelEstCompteParTypeEtParDossier_sansLesDocumentsSupprimes()
    {
        UniteOrganisationnelle uo = new UniteOrganisationnelle();
        uo.setNom("UO-Contenu");
        uo = uoRepository.save(uo);
        User ed = archiviste(uo);
        when(uoServiceMock.getUoIdsVisiblesPourLecture(any())).thenReturn(null);

        PhysicalLocationNodeDto racine = creer(uo, ed, noeud("Batiment", false, null, noeud("Boite", true, 10)));
        PhysicalLocation boite = locationRepository.findById(racine.getChildren().get(0).getId()).orElseThrow();

        Retention retention = new Retention(null, 5L, null, LocalDateTime.now(), SortFinal.DETRUIRE);
        TypeDocument bulletin = new TypeDocument();
        bulletin.setNom("Bulletin"); bulletin.setRetention(retention); bulletin.setUniteOrganisationnelle(uo); bulletin.setUser(ed);
        bulletin = typeDocumentRepository.save(bulletin);
        TypeDocument facture = new TypeDocument();
        facture.setNom("Facture"); facture.setRetention(new Retention(null, 5L, null, LocalDateTime.now(), SortFinal.DETRUIRE));
        facture.setUniteOrganisationnelle(uo); facture.setUser(ed);
        facture = typeDocumentRepository.save(facture);

        Dossier dossier = new Dossier();
        dossier.setNom("M1"); dossier.setUniteOrganisationnelle(uo); dossier.setCreateAt(LocalDateTime.now()); dossier.setCreePar(ed);
        dossier = dossierRepository.save(dossier);

        document(uo, bulletin, ed, boite, dossier, DocumentStatus.ACTIVE);
        document(uo, bulletin, ed, boite, dossier, DocumentStatus.ACTIVE);
        document(uo, facture, ed, boite, null, DocumentStatus.ACTIVE);
        document(uo, facture, ed, boite, null, DocumentStatus.DELETED);   // une pierre tombale ne compte pas

        var contenu = service.getContenu(boite.getId(), ed);

        assertThat(contenu.getTotal()).isEqualTo(3);
        assertThat(contenu.getParType()).extracting(t -> t.type() + ":" + t.nombre()).containsExactly("Bulletin:2", "Facture:1");
        assertThat(contenu.getParDossier()).hasSize(1);
        assertThat(contenu.getParDossier().get(0).dossierId()).isEqualTo(dossier.getId());
        assertThat(contenu.getParDossier().get(0).nombre()).isEqualTo(2);

        // Un emplacement vide : rien
        var vide = service.getContenu(racine.getId(), ed);
        assertThat(vide.getTotal()).isZero();
        assertThat(vide.getParType()).isEmpty();
    }
}
