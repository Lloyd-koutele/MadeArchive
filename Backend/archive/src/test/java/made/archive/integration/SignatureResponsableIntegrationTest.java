package made.archive.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import made.archive.audit.service.AuditLogService;
import made.archive.classement.service.DossierService;
import made.archive.classement.service.PhysicalLocationService;
import made.archive.commun.config.JacksonConfig;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.conversion.config.PdfAProperties;
import made.archive.conversion.service.PdfAConversionService;
import made.archive.cryptographie.service.AutoriteCertificationService;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.cryptographie.service.HsmKeyStoreService;
import made.archive.cryptographie.service.PkiService;
import made.archive.cryptographie.service.SignaturePdfService;
import made.archive.cryptographie.service.SignaturePdfServiceTest;
import made.archive.document.dto.DocumentUploadDto;
import made.archive.document.dto.DocumentUploadResultDto;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.document.entite.Document;
import made.archive.document.entite.EtatSignature;
import made.archive.document.entite.ExigenceSignature;
import made.archive.document.entite.ModeSignature;
import made.archive.document.entite.Retention;
import made.archive.document.entite.SortFinal;
import made.archive.document.entite.TypeAccess;
import made.archive.document.entite.TypeDocument;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.document.service.DocumentRetentionService;
import made.archive.document.service.DocumentService;
import made.archive.document.service.DocumentUploadeService;
import made.archive.document.service.TypeDocumentService;
import made.archive.integrite.entite.IntegrityLevel;
import made.archive.integrite.service.AlerteIntegriteService;
import made.archive.integrite.service.ControleClePkiService;
import made.archive.integrite.service.HashService;
import made.archive.integrite.service.HorodatageService;
import made.archive.integrite.service.HorodatageVerificationService;
import made.archive.integrite.service.ManifestePreuveService;
import made.archive.integrite.service.PreuveIntegriteService;
import made.archive.notification.service.NotificationService;
import made.archive.ocr.service.OcrService;
import made.archive.ocr.service.OcrSessionCache;
import made.archive.ocr.service.RegexGenerationService;
import made.archive.organisation.entite.MembreUniteOrganisationnelle;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.organisation.repository.MembreUORepository;
import made.archive.organisation.repository.UniteOrganisationnelleRepository;
import made.archive.organisation.service.UOTreeCacheService;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.recherche.config.MeilisearchProperties;
import made.archive.recherche.service.MeilisearchService;
import made.archive.signature.dto.SignatureDtos.DemandeSuppleance;
import made.archive.signature.dto.SignatureDtos.Detail;
import made.archive.signature.dto.SignatureDtos.Lot;
import made.archive.signature.dto.SignatureDtos.Placement;
import made.archive.signature.service.ConfirmationIdentiteService;
import made.archive.signature.service.DemandeSignatureService;
import made.archive.signature.service.DemandeSignatureService.Vue;
import made.archive.signature.service.ImageSignatureService;
import made.archive.signature.service.LotSignatureService;
import made.archive.signature.service.PerimetreSignatureService;
import made.archive.signature.service.RelanceSignatureService;
import made.archive.signature.service.SignatureManuscriteService;
import made.archive.signature.service.SignatureResponsableService;
import made.archive.signature.service.SuppleanceService;
import made.archive.signature.service.VerificationSignatureService;
import made.archive.signature.service.ZoneAttenteService;
import made.archive.stockage.service.StorageService;
import made.archive.cryptographie.entite.PkiKeyStatus;
import made.archive.utilisateur.entite.Role;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.utilisateur.repository.RoleRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.utilisateur.security.ClientIpResolver;
import made.archive.utilisateur.security.SessionInvalidationService;
import made.archive.utilisateur.service.LoginAttemptService;

/**
 * Circuit complet de la signature du responsable d'unité, sur un vrai PostgreSQL monté par les migrations Flyway : dépôt
 * masqué, signature, refus et correction, version signée, suppléance, lots, concurrence. L'archivage, la signature PAdES et
 * le contrôle veraPDF sont les vrais ; seuls le stockage (en mémoire), la recherche et l'horodatage sont simulés.
 */
@Tag("integration")
@SpringBootTest(classes = SignatureResponsableIntegrationTest.Config.class,
                 webEnvironment = SpringBootTest.WebEnvironment.NONE,
                 properties = { "spring.jpa.show-sql=false", "spring.jpa.properties.hibernate.generate_statistics=false" })
@Testcontainers
class SignatureResponsableIntegrationTest
{
    private static final String MOT_DE_PASSE = "secret-de-test";
    private static final Map<String, byte[]> STOCKAGE = new ConcurrentHashMap<>();

    @Configuration
    @EnableAutoConfiguration(exclude = {
        SecurityAutoConfiguration.class,
        UserDetailsServiceAutoConfiguration.class,
        DataRedisAutoConfiguration.class,
        DataRedisReactiveAutoConfiguration.class
    })
    @EntityScan(basePackages = "made.archive")
    @EnableJpaRepositories(basePackages = "made.archive")
    @Import({ JacksonConfig.class, PdfAProperties.class, PdfAConversionService.class, AutoriteCertificationService.class,
        PkiService.class, SignaturePdfService.class, DocumentService.class, DocumentUploadeService.class, HashService.class,
        ControleClePkiService.class, PreuveIntegriteService.class, NotificationService.class, OcrSessionCache.class,
        UOTreeCacheService.class, UniteOrganisationnelleService.class, ClientIpResolver.class,
        ConfirmationIdentiteService.class, DemandeSignatureService.class, ImageSignatureService.class,
        LotSignatureService.class, PerimetreSignatureService.class, RelanceSignatureService.class,
        SignatureManuscriteService.class, SignatureResponsableService.class, SuppleanceService.class,
        VerificationSignatureService.class, ZoneAttenteService.class })
    static class Config
    {
        @Bean HsmKeyStoreService hsm() throws Exception
        {
            return SignaturePdfServiceTest.hsmDeTest();
        }

        @Bean PasswordEncoder encodeur()
        {
            return new BCryptPasswordEncoder(4);
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @MockitoBean private StorageService stockage;
    @MockitoBean private DocumentEncryptionService chiffrement;
    @MockitoBean private AuditLogService audit;
    @MockitoBean private MeilisearchService recherche;
    @MockitoBean private MeilisearchProperties rechercheProprietes;
    @MockitoBean private HorodatageService horodatage;
    @MockitoBean private HorodatageVerificationService jetons;
    @MockitoBean private ManifestePreuveService manifestes;
    @MockitoBean private OcrService ocr;
    @MockitoBean private RegexGenerationService regex;
    @MockitoBean private DocumentRetentionService retention;
    @MockitoBean private TypeDocumentService typeDocumentService;
    @MockitoBean private PhysicalLocationService emplacements;
    @MockitoBean private DossierService dossiers;
    @MockitoBean private AlerteIntegriteService alertes;
    @MockitoBean private LoginAttemptService tentatives;
    @MockitoBean private SessionInvalidationService invalidation;
    @MockitoBean private WebClient.Builder web;

    @Autowired private DocumentUploadeService archivage;
    @Autowired private DemandeSignatureService demandes;
    @Autowired private SignatureResponsableService signature;
    @Autowired private LotSignatureService lots;
    @Autowired private SuppleanceService suppleances;
    @Autowired private RelanceSignatureService relances;
    @Autowired private SignatureManuscriteService images;
    @Autowired private ConfirmationIdentiteService identite;
    @Autowired private VerificationSignatureService verification;
    @Autowired private OcrSessionCache sessions;
    @Autowired private DocumentRepository documents;
    @Autowired private TypeDocumentRepository types;
    @Autowired private UserRepository utilisateurs;
    @Autowired private RoleRepository roles;
    @Autowired private UniteOrganisationnelleRepository unites;
    @Autowired private MembreUORepository membres;
    @Autowired private HsmKeyStoreService hsm;
    @Autowired private PkiService pki;
    @Autowired private PasswordEncoder encodeur;
    @Autowired private JdbcTemplate jdbc;

    private static int compteur;
    private UniteOrganisationnelle direction;
    private UniteOrganisationnelle service;
    private User archiviste;
    private User responsable;
    private User directeur;

    @BeforeEach
    void preparer() throws Exception
    {
        STOCKAGE.clear();
        lenient().when(stockage.uploadBytes(any(), anyString(), anyString())).thenAnswer(i ->
        {
            STOCKAGE.put(i.getArgument(1), i.getArgument(0));
            return i.getArgument(1);
        });
        lenient().when(stockage.download(anyString())).thenAnswer(i -> new ByteArrayInputStream(STOCKAGE.get(i.<String>getArgument(0))));
        lenient().doAnswer(i -> STOCKAGE.remove(i.<String>getArgument(0))).when(stockage).delete(anyString());
        // « Chiffrement » réversible et visible : un octet ajouté devant.
        lenient().when(chiffrement.encrypt(any())).thenAnswer(i ->
        {
            byte[] clair = i.getArgument(0);
            byte[] c = new byte[clair.length + 1];
            c[0] = 7;
            System.arraycopy(clair, 0, c, 1, clair.length);
            return c;
        });
        lenient().when(chiffrement.decrypt(any())).thenAnswer(i -> java.util.Arrays.copyOfRange(i.<byte[]>getArgument(0), 1, i.<byte[]>getArgument(0).length));
        lenient().when(ocr.recordExtractedText(any(), any())).thenAnswer(i -> i.getArgument(1));

        // Une organisation neuve par test : aucun nettoyage, aucun test ne dépend d'un autre.
        direction = unite("Direction " + ++compteur, null);
        service = unite("Service " + compteur, direction);
        archiviste = utilisateur("Awa", "Sarr", service, Role_Name.ARCHIVISTE);
        responsable = utilisateur("Moussa", "Diop", service, Role_Name.RESPONSABLE_UO);
        directeur = utilisateur("Fatou", "Fall", direction, Role_Name.RESPONSABLE_UO);
    }

    private UniteOrganisationnelle unite(String nom, UniteOrganisationnelle parent)
    {
        UniteOrganisationnelle u = new UniteOrganisationnelle();
        u.setNom(nom);
        u.setParent(parent);
        return unites.save(u);
    }

    private User utilisateur(String prenom, String nom, UniteOrganisationnelle uo, Role_Name... noms)
    {
        int n = ++compteur;
        User u = new User();
        u.setPrenom(prenom);
        u.setNom(nom);
        u.setEmail("u" + n + "@test.local");
        u.setTelephone("+2217" + String.format("%08d", n));
        u.setPassword(encodeur.encode(MOT_DE_PASSE));
        u.setActif(true);
        Set<Role> siens = new HashSet<>();
        for (Role_Name r : noms)
        {
            siens.add(roles.findByName(r).orElseGet(() -> roles.save(new Role(null, r))));
        }
        u.setRoles(siens);
        u = utilisateurs.save(u);
        if (List.of(noms).contains(Role_Name.ARCHIVISTE))
        {
            u.setPkiKeyAlias("editor-" + u.getId());
            u.setPkiPublicKey(pki.encodePublicKeyToPem(hsm.provisionnerCle("editor-" + u.getId())));
            u.setPkiKeyStatus(PkiKeyStatus.ACTIVE);
            u = utilisateurs.save(u);
        }
        MembreUniteOrganisationnelle m = new MembreUniteOrganisationnelle();
        m.setUser(u);
        m.setUniteOrganisationnelle(uo);
        m.setAjoutePar(u);
        m.setDateAjout(LocalDateTime.now());
        m.setActif(true);
        membres.save(m);
        return u;
    }

    private TypeDocument type(ExigenceSignature exigence, ModeSignature mode)
    {
        TypeDocument t = new TypeDocument();
        t.setNom("Decision " + ++compteur);
        t.setRetention(new Retention(null, 5L, null, LocalDateTime.now(), SortFinal.DETRUIRE));
        t.setUniteOrganisationnelle(service);
        t.setUser(archiviste);
        t.setSignatureExigence(exigence);
        t.setSignatureMode(mode);
        return types.save(t);
    }

    private OcrSessionCache.OcrSessionData session(TypeDocument type, User auteur) throws Exception
    {
        OcrSessionCache.OcrSessionData s = new OcrSessionCache.OcrSessionData();
        s.sessionId = UUID.randomUUID();
        s.proprietaireId = auteur.getId();
        s.typeDocumentId = type.getId();
        s.originalFilename = "decision.docx";
        s.originalSha256 = UUID.randomUUID().toString().replace("-", "").repeat(2);
        s.pdfABytes = SignaturePdfServiceTest.pdfA(0);
        s.pdfaSha256 = new HashService().calculateFromBytes(s.pdfABytes);
        s.extractedText = "Texte de la décision";
        s.suggestions = Map.of();
        s.sessionId = sessions.storeSession(s);
        return s;
    }

    private static FinalizeUploadRequestDto requete(UUID session, String titre, TypeAccess acces, List<UUID> groupe)
    {
        DocumentUploadDto dto = new DocumentUploadDto();
        dto.setTitre(titre);
        dto.setAccess(acces);
        dto.setIntegrityLevel(IntegrityLevel.STANDARD);
        dto.setGroupeMembresIds(groupe);
        return new FinalizeUploadRequestDto(session == null ? null : session.toString(), dto, new ArrayList<>());
    }

    private static UserDetails connexion(User u)
    {
        return org.springframework.security.core.userdetails.User.withUsername(u.getEmail()).password("x").authorities("ROLE_USER").build();
    }

    private DocumentUploadResultDto deposer(TypeDocument type, User auteur, String titre) throws Exception
    {
        return archivage.finalizeUpload(requete(session(type, auteur).sessionId, titre, TypeAccess.PUBLIC, null), connexion(auteur));
    }

    private long documentsDe(TypeDocument type)
    {
        return jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE type_document_id = ?", Long.class, type.getId());
    }

    private Document document(UUID id)
    {
        return documents.findById(id).orElseThrow();
    }

    private List<UUID> aSigner(User u, Vue vue)
    {
        return demandes.lister(u, vue, null, null, 0, 200).content().stream().map(d -> d.id()).toList();
    }

    // ── Signature obligatoire ───────────────────────────────────────────────────────────────

    @Test
    void obligatoire_resteMasqueJusquaLaSignature_puisEntreAuxArchivesDejaSigne() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        OcrSessionCache.OcrSessionData depot = session(type, archiviste);
        DocumentUploadResultDto resultat = archivage.finalizeUpload(
            requete(depot.sessionId, "Décision 12", TypeAccess.PUBLIC, null), connexion(archiviste));

        assertThat(resultat.getDocumentId()).isNull();
        UUID demande = resultat.getDemandeSignatureId();
        assertThat(demande).isNotNull();
        assertThat(documentsDe(type)).as("aucune ligne dans les archives : invisible partout").isZero();
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).containsExactly(demande);
        assertThat(aSigner(directeur, Vue.OBLIGATOIRES)).as("l'unité a son responsable : le directeur n'est pas sollicité").isEmpty();
        assertThat(aSigner(archiviste, Vue.OBLIGATOIRES)).isEmpty();
        assertThat(aSigner(archiviste, Vue.MES_DEPOTS)).containsExactly(demande);
        assertThat(demandes.compteurs(responsable).obligatoires()).isEqualTo(1);
        assertThatThrownBy(() -> demandes.lirePdf(demande, directeur)).isInstanceOf(AccessDeniedException.class);
        assertThat(new HashService().calculateFromBytes(demandes.lirePdf(demande, responsable))).isEqualTo(depot.pdfaSha256);

        UUID id = signature.signer(demande, responsable, null, false);

        Document archive = document(id);
        assertThat(archive.getEtatSignature()).isEqualTo(EtatSignature.SIGNE);
        assertThat(archive.getVersion()).isEqualTo(1L);
        assertThat(archive.getOriginalSha256()).isEqualTo(depot.originalSha256);
        assertThat(archive.getPdfaSha256()).isNotEqualTo(depot.pdfaSha256);
        assertThat(archive.getUploadedBy().getId()).isEqualTo(archiviste.getId());
        assertThat(archive.getRetentionUntil()).isEqualTo(LocalDate.now().plusYears(5));
        assertThat(STOCKAGE.keySet()).filteredOn(c -> c.startsWith("attente/")).isEmpty();
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT texte_chiffre IS NULL AND requete_json IS NULL FROM demandes_signature WHERE id = ?",
            Boolean.class, demande)).isTrue();

        var signatures = verification.signatures(id, connexion(archiviste));
        assertThat(signatures.signatures()).singleElement().satisfies(s ->
        {
            assertThat(s.valide()).isTrue();
            assertThat(s.signataire()).isEqualTo("Moussa Diop");
            assertThat(s.fonction()).isEqualTo("Responsable de l'unité " + service.getNom());
        });
        assertThat(signatures.historique()).extracting(e -> e.genre()).containsExactly("SOUMISSION", "SIGNATURE");
    }

    @Test
    void memeFichier_nePeutPasAttendreDeuxFois() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        OcrSessionCache.OcrSessionData depot = session(type, archiviste);
        archivage.finalizeUpload(requete(depot.sessionId, "A", TypeAccess.PUBLIC, null), connexion(archiviste));
        OcrSessionCache.OcrSessionData bis = session(type, archiviste);
        bis.originalSha256 = depot.originalSha256;

        assertThatThrownBy(() -> archivage.finalizeUpload(requete(bis.sessionId, "B", TypeAccess.PUBLIC, null), connexion(archiviste)))
            .isInstanceOf(BusinessException.class).hasMessageContaining("déjà été déposé");
    }

    @Test
    void deuxSignaturesSimultanees_unSeulDocumentArchive() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        UUID demande = deposer(type, archiviste, "Concurrence").getDemandeSignatureId();
        var fils = Executors.newFixedThreadPool(4);
        try
        {
            Callable<Boolean> signer = () ->
            {
                try
                {
                    signature.signer(demande, responsable, null, false);
                    return true;
                }
                catch (BusinessException e)
                {
                    return false;
                }
            };
            List<Future<Boolean>> essais = fils.invokeAll(List.of(signer, signer, signer, signer));
            long reussites = essais.stream().filter(f ->
            {
                try
                {
                    return f.get();
                }
                catch (Exception e)
                {
                    throw new IllegalStateException(e);
                }
            }).count();
            assertThat(reussites).isEqualTo(1);
        }
        finally
        {
            fils.shutdownNow();
        }
        assertThat(documentsDe(type)).isEqualTo(1);
    }

    @Test
    void fichierEnAttenteAltere_laSignatureEstRefuseeEtLaDemandeResteOuverte() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        UUID demande = deposer(type, archiviste, "Altéré").getDemandeSignatureId();
        String cle = jdbc.queryForObject("SELECT cle_stockage FROM demandes_signature WHERE id = ?", String.class, demande);
        STOCKAGE.get(cle)[500] ^= 1;

        assertThatThrownBy(() -> signature.signer(demande, responsable, null, false)).hasMessageContaining("plus identique");
        assertThat(documentsDe(type)).isZero();
        assertThat(demandes.lister(responsable, Vue.OBLIGATOIRES, null, null, 0, 10).content()).singleElement()
            .satisfies(d -> assertThat(d.derniereErreur()).contains("plus identique"));
        STOCKAGE.get(cle)[500] ^= 1;
        assertThat(signature.signer(demande, responsable, null, false)).isNotNull();
    }

    // ── Refus et correction ─────────────────────────────────────────────────────────────────

    @Test
    void refus_motifObligatoire_correctionPuisSignature_historiqueComplet() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        UUID demande = deposer(type, archiviste, "Décision à corriger").getDemandeSignatureId();

        for (String vide : new String[] { null, "", "   non    " })
        {
            assertThatThrownBy(() -> demandes.refuser(demande, responsable, vide)).hasMessageContaining("motif est obligatoire");
        }
        assertThatThrownBy(() -> demandes.refuser(demande, directeur, "Je ne suis pas concerné"))
            .isInstanceOf(AccessDeniedException.class);

        demandes.refuser(demande, responsable, "Il manque la page des annexes");

        assertThat(documentsDe(type)).isZero();
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).isEmpty();
        assertThatThrownBy(() -> signature.signer(demande, responsable, null, false)).hasMessageContaining("refusé");
        assertThat(demandes.compteurs(archiviste).aCorriger()).isEqualTo(1);
        Detail detail = demandes.detail(demande, archiviste);
        assertThat(detail.demande().motifRefus()).isEqualTo("Il manque la page des annexes");
        assertThat(detail.peutCorriger()).isTrue();
        assertThat(detail.saisie().getDocumentUploadDto().getTitre()).isEqualTo("Décision à corriger");

        // Fichier remplacé et titre corrigé.
        String ancienneCle = jdbc.queryForObject("SELECT cle_stockage FROM demandes_signature WHERE id = ?", String.class, demande);
        OcrSessionCache.OcrSessionData corrige = session(type, archiviste);
        demandes.corriger(demande, archiviste, requete(corrige.sessionId, "Décision avec annexes", TypeAccess.PUBLIC, null));
        assertThat(STOCKAGE).doesNotContainKey(ancienneCle);

        // Le responsable revoit le motif de son refus, puis signe.
        assertThat(demandes.detail(demande, responsable).demande().motifRefus()).contains("annexes");
        Document archive = document(signature.signer(demande, responsable, null, false));
        assertThat(archive.getTitre()).isEqualTo("Décision avec annexes");
        assertThat(archive.getOriginalSha256()).isEqualTo(corrige.originalSha256);

        assertThat(jdbc.queryForList("SELECT genre FROM evenements_signature WHERE demande_id = ? ORDER BY id", String.class, demande))
            .containsExactly("SOUMISSION", "REFUS", "CORRECTION", "SIGNATURE");
        assertThatThrownBy(() -> jdbc.update("UPDATE evenements_signature SET motif = 'autre' WHERE demande_id = ?", demande))
            .hasMessageContaining("Modification interdite");
    }

    @Test
    void correctionDesInformationsSeules_gardeLeFichier() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        OcrSessionCache.OcrSessionData depot = session(type, archiviste);
        UUID demande = archivage.finalizeUpload(requete(depot.sessionId, "Titre faux", TypeAccess.PUBLIC, null), connexion(archiviste))
            .getDemandeSignatureId();
        demandes.refuser(demande, responsable, "Le titre ne correspond pas au contenu");
        demandes.corriger(demande, archiviste, requete(null, "Titre juste", TypeAccess.PUBLIC, null));

        Document archive = document(signature.signer(demande, responsable, null, false));
        assertThat(archive.getTitre()).isEqualTo("Titre juste");
        assertThat(archive.getOriginalSha256()).isEqualTo(depot.originalSha256);
    }

    @Test
    void repriseParUnCollegue_seulementSiLArchivisteEstParti() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        User collegue = utilisateur("Ibou", "Ndiaye", service, Role_Name.ARCHIVISTE);
        UUID demande = deposer(type, archiviste, "Orphelin").getDemandeSignatureId();
        demandes.refuser(demande, responsable, "Mauvais exercice budgétaire");

        assertThat(aSigner(collegue, Vue.MES_DEPOTS)).isEmpty();
        assertThatThrownBy(() -> demandes.reprendre(demande, collegue)).isInstanceOf(AccessDeniedException.class);

        archiviste.setActif(false);
        utilisateurs.save(archiviste);
        assertThat(aSigner(collegue, Vue.MES_DEPOTS)).containsExactly(demande);
        demandes.reprendre(demande, collegue);
        demandes.abandonner(demande, collegue, "Document en double, déjà archivé ailleurs");
        assertThat(aSigner(collegue, Vue.MES_DEPOTS)).isEmpty();
        assertThat(documentsDe(type)).isZero();
        assertThat(STOCKAGE.keySet()).filteredOn(c -> c.startsWith("attente/")).isEmpty();
    }

    @Test
    void archivisteSupprimeEntreLeDepotEtLaSignature_leDocumentSArchiveQuandMeme() throws Exception
    {
        hsm.provisionnerCle(PreuveIntegriteService.ALIAS_SYSTEME);
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        UUID demande = deposer(type, archiviste, "Départ").getDemandeSignatureId();
        archiviste.setActif(false);
        archiviste.setPkiKeyStatus(PkiKeyStatus.REVOKED);
        utilisateurs.save(archiviste);
        jdbc.update("UPDATE membres_uo SET actif = false WHERE user_id = ?", archiviste.getId());

        Document archive = document(signature.signer(demande, responsable, null, false));
        assertThat(archive.getSignatureEnregistrementAlias()).isEqualTo(PreuveIntegriteService.ALIAS_SYSTEME);
    }

    // ── Signature facultative ───────────────────────────────────────────────────────────────

    @Test
    void facultative_visibleToutDeSuite_laVersionSigneeDevientLaVersion2() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.FACULTATIVE, ModeSignature.NUMERIQUE_IMAGE);
        User lecteur = utilisateur("Lamine", "Ba", service, Role_Name.USER);
        UUID v1 = archivage.finalizeUpload(requete(session(type, archiviste).sessionId, "Note interne", TypeAccess.PRIVE,
            List.of(lecteur.getId())), connexion(archiviste)).getDocumentId();
        assertThat(document(v1).getEtatSignature()).isEqualTo(EtatSignature.NON_SIGNE);
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).isEmpty();
        UUID demande = aSigner(responsable, Vue.FACULTATIVES).get(0);
        assertThatThrownBy(() -> demandes.refuser(demande, responsable, "Motif assez long")).hasMessageContaining("facultative");

        // Mode avec image : il faut d'abord l'avoir enregistrée.
        assertThatThrownBy(() -> signature.signer(demande, responsable, null, false)).hasMessageContaining("signature manuscrite");
        images.enregistrer(responsable, SignaturePdfServiceTest.trait(), 50);
        assertThatThrownBy(() -> signature.signer(demande, responsable, new Placement(1, 0.9, 0.9, 0.3, 0.2), false))
            .hasMessageContaining("sort de la page");
        UUID v2 = signature.signer(demande, responsable, new Placement(1, 0.1, 0.5, 0.3, 0.1), false);

        Document signe = document(v2);
        assertThat(signe.getVersion()).isEqualTo(2L);
        assertThat(signe.getEtatSignature()).isEqualTo(EtatSignature.SIGNE);
        assertThat(signe.isDerniereVersion()).isTrue();
        assertThat(document(v1).isDerniereVersion()).isFalse();
        assertThat(jdbc.queryForList("SELECT gm.user_id FROM documents d JOIN groupe_membres gm ON gm.groupe_id = d.groupe_id WHERE d.id = ?",
            UUID.class, v2)).containsExactlyInAnyOrder(archiviste.getId(), lecteur.getId());
        assertThat(verification.signatures(v2, connexion(lecteur)).signatures()).singleElement()
            .satisfies(s -> assertThat(s.valide() && s.avecImage()).isTrue());
        assertThat(aSigner(responsable, Vue.FACULTATIVES)).isEmpty();
    }

    @Test
    void facultativeEcartee_quitteLaListeEtResteNonSignee() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.FACULTATIVE, ModeSignature.NUMERIQUE);
        UUID id = deposer(type, archiviste, "Sans suite").getDocumentId();
        demandes.ecarter(aSigner(responsable, Vue.FACULTATIVES).get(0), responsable);
        assertThat(aSigner(responsable, Vue.FACULTATIVES)).isEmpty();
        assertThat(document(id).getEtatSignature()).isEqualTo(EtatSignature.NON_SIGNE);
    }

    @Test
    void aucune_leResponsableNeVoitRien() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.AUCUNE, ModeSignature.NUMERIQUE);
        UUID id = deposer(type, archiviste, "Ordinaire").getDocumentId();
        assertThat(document(id).getEtatSignature()).isNull();
        assertThat(demandes.compteurs(responsable).facultatives()).isZero();
    }

    // ── Qui signe ───────────────────────────────────────────────────────────────────────────

    @Test
    void personneNeSigneCeQuIlADepose_onRemonteAuParent() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        User double_ = utilisateur("Khady", "Sy", unite("Antenne " + ++compteur, service), Role_Name.ARCHIVISTE, Role_Name.RESPONSABLE_UO);
        type.setUniteOrganisationnelle(membres.findByUserIdAndActifTrue(double_.getId()).orElseThrow().getUniteOrganisationnelle());
        types.save(type);
        UUID demande = deposer(type, double_, "Mon propre dépôt").getDemandeSignatureId();

        assertThat(aSigner(double_, Vue.OBLIGATOIRES)).isEmpty();
        assertThatThrownBy(() -> signature.signer(demande, double_, null, false))
            .isInstanceOf(AccessDeniedException.class).hasMessageContaining("quelqu'un d'autre");
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).containsExactly(demande);
        assertThat(signature.signer(demande, responsable, null, false)).isNotNull();
    }

    @Test
    void suppleant_signeEnSaQualite_seulementPendantLaPeriode() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        User suppleant = utilisateur("Oumar", "Kane", service, Role_Name.USER);
        UUID demande = deposer(type, archiviste, "Pendant les congés").getDemandeSignatureId();
        assertThat(demandes.compteurs(suppleant).signataire()).isFalse();
        assertThatThrownBy(() -> suppleances.creer(new DemandeSuppleance(responsable.getId(), suppleant.getId(),
            LocalDate.now(), LocalDate.now().plusDays(3)), archiviste)).isInstanceOf(AccessDeniedException.class);

        var future = suppleances.creer(new DemandeSuppleance(responsable.getId(), suppleant.getId(),
            LocalDate.now().plusDays(2), LocalDate.now().plusDays(3)), responsable);
        assertThat(aSigner(suppleant, Vue.OBLIGATOIRES)).isEmpty();
        suppleances.annuler(future.id(), responsable);

        suppleances.creer(new DemandeSuppleance(responsable.getId(), suppleant.getId(), LocalDate.now(), LocalDate.now().plusDays(3)), responsable);
        assertThat(aSigner(suppleant, Vue.OBLIGATOIRES)).containsExactly(demande);
        UUID id = signature.signer(demande, suppleant, null, false);
        assertThat(verification.signatures(id, connexion(archiviste)).signatures()).singleElement().satisfies(s ->
        {
            assertThat(s.signataire()).isEqualTo("Oumar Kane");
            assertThat(s.fonction()).startsWith("Suppléant de Moussa Diop");
        });
    }

    @Test
    void motDePasse_verifieEnBase_echecCompte()
    {
        identite.verifier(responsable, MOT_DE_PASSE);
        assertThatThrownBy(() -> identite.verifier(responsable, "faux")).hasMessageContaining("Mot de passe incorrect");
        verify(tentatives).enregistrerEchec(eq(responsable.getEmail()), any());
    }

    // ── Lots et relances ────────────────────────────────────────────────────────────────────

    private static void attendre(BooleanSupplier condition) throws Exception
    {
        for (int i = 0; i < 300 && !condition.getAsBoolean(); i++)
        {
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("terminé en moins de 30 s").isTrue();
    }

    @Test
    void lot_chaqueDocumentSeparement_unEchecNArretePasLesAutres_etLaRepriseNeSigneJamaisDeuxFois() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++)
        {
            ids.add(deposer(type, archiviste, "Lot " + i).getDemandeSignatureId());
        }
        String cle = jdbc.queryForObject("SELECT cle_stockage FROM demandes_signature WHERE id = ?", String.class, ids.get(2));
        STOCKAGE.remove(cle);

        Lot lance = lots.lancer(responsable, ids);
        attendre(() -> lots.lot(lance.id(), responsable).termine());

        Lot bilan = lots.lot(lance.id(), responsable);
        assertThat(bilan.signes()).isEqualTo(4);
        assertThat(bilan.details()).singleElement().satisfies(e -> assertThat(e.demandeId()).isEqualTo(ids.get(2)));
        assertThat(documentsDe(type)).isEqualTo(4);
        assertThat(aSigner(responsable, Vue.OBLIGATOIRES)).containsExactly(ids.get(2));

        // Arrêt brutal juste après une signature : l'élément est encore « en cours », le document déjà signé.
        jdbc.update("UPDATE lots_signature_elements SET statut = 'EN_COURS' WHERE lot_id = ? AND demande_id = ?", lance.id(), ids.get(0));
        lots.reprendreApresDemarrage();
        attendre(() -> lots.lot(lance.id(), responsable).signes() == 4);
        assertThat(documentsDe(type)).isEqualTo(4);
        assertThatThrownBy(() -> lots.lot(lance.id(), directeur)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void lot_refuseSiUnTypeLInterditOuSiUnDocumentNeConcernePasLeSignataire() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        type.setSignatureLotAutorise(false);
        types.save(type);
        UUID demande = deposer(type, archiviste, "Un par un").getDemandeSignatureId();
        assertThatThrownBy(() -> lots.lancer(responsable, List.of(demande))).hasMessageContaining("un par un");
        assertThatThrownBy(() -> lots.lancer(directeur, List.of(demande))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> lots.lancer(responsable, List.of())).hasMessageContaining("Aucun document");
    }

    @Test
    void relance_apresCinqJours_pasTousLesJours() throws Exception
    {
        TypeDocument type = type(ExigenceSignature.OBLIGATOIRE, ModeSignature.NUMERIQUE);
        UUID demande = deposer(type, archiviste, "Oublié").getDemandeSignatureId();
        deposer(type, archiviste, "Récent");
        jdbc.update("UPDATE demandes_signature SET soumise_le = ? WHERE id = ?",
            java.sql.Timestamp.from(Instant.now().minus(6, ChronoUnit.DAYS)), demande);

        assertThat(relances.relancer()).isEqualTo(1);
        assertThat(relances.relancer()).as("déjà relancé").isZero();
        assertThat(demandes.compteurs(responsable).enRetard()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT type FROM notifications WHERE user_id = ?", String.class, responsable.getId()))
            .contains("SIGNATURE_RELANCE");
        assertThat(Stream.of(demandes.lister(responsable, Vue.OBLIGATOIRES, null, null, 0, 1).content().get(0).id()).toList())
            .as("le plus ancien d'abord").containsExactly(demande);
    }
}
