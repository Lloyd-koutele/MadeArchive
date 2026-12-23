package made.archive.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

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
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import made.archive.cryptographie.config.HsmProperties;
import made.archive.audit.dto.ChaineAuditVerificationDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.entite.AuditChainSeal;
import made.archive.audit.entite.JournalAudit;
import made.archive.audit.exception.CleChaineAuditException;
import made.archive.audit.repository.AuditChainConfigRepository;
import made.archive.audit.repository.AuditChainSealRepository;
import made.archive.audit.repository.JournalAuditRepository;
import made.archive.cryptographie.service.HsmKeyStoreService;
import made.archive.cryptographie.service.PkiService;
import made.archive.audit.service.AuditChainService;
import made.archive.audit.service.RegistreScellementsService;
import made.archive.integrite.service.HashService;
import made.archive.integrite.service.HorodatageService;
import made.archive.integrite.service.PreuveIntegriteService;

/**
 * Chaînage en continu (ordre = position attribuée au chaînage, pas l'id) et scellement RFC 3161
 * seulement en cas d'activité — sur un vrai PostgreSQL (verrou consultatif, index unique), TSA simulée.
 */
@Tag("integration")
@SpringBootTest(classes = AuditChainIntegrationTest.Config.class,
                 webEnvironment = SpringBootTest.WebEnvironment.NONE,
                 properties = {
                     "spring.jpa.hibernate.ddl-auto=create-drop",
                     "spring.flyway.enabled=false",
                     "spring.sql.init.mode=never"
                 })
@Testcontainers
class AuditChainIntegrationTest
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
    @Import({ AuditChainService.class, HashService.class, HsmKeyStoreService.class, HsmProperties.class,
              RegistreScellementsService.class, PkiService.class, made.archive.integrite.config.DossierPreuves.class })
    static class Config {}

    /** HSM fichier réel (KeyStore PKCS12 temporaire) : la chaîne est testée avec une vraie clé HMAC et de vraies signatures. */
    private static final Path DOSSIER_HSM = creerDossierHsm();

    private static Path creerDossierHsm()
    {
        try
        {
            return Files.createTempDirectory("hsm-audit-test");
        }
        catch (IOException e)
        {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void hsm(DynamicPropertyRegistry registre)
    {
        // Fichier keystore temporaire : ces tests n'exigent pas SoftHSM (le mode PKCS11 est testé par HsmKeyStoreServicePkcs11Test).
        registre.add("hsm.type", () -> "PKCS12");
        registre.add("preuves.dossier", () -> DOSSIER_HSM.toString());
        registre.add("hsm.keystore-path", () -> DOSSIER_HSM.resolve("hsm.p12").toString());
        registre.add("hsm.keystore-password", () -> "mot-de-passe-de-test");
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired private AuditChainService        service;
    @Autowired private JournalAuditRepository   journal;
    @Autowired private AuditChainSealRepository sceaux;
    @Autowired private JdbcTemplate             jdbc;
    @Autowired private AuditChainConfigRepository configuration;
    @Autowired private HsmKeyStoreService       hsm;
    @Autowired private PkiService               pki;
    @Autowired private made.archive.audit.service.RegistreScellementsService registre;

    @MockitoBean private HorodatageService horodatage;
    @MockitoBean private made.archive.integrite.service.HorodatageVerificationService jetons;

    private int compteur;

    @BeforeEach
    void viderEtSimulerTsa() throws Exception
    {
        sceaux.deleteAll();
        journal.deleteAll();
        configuration.deleteAll();
        Files.deleteIfExists(DOSSIER_HSM.resolve("audit-scellements.registre"));
        if (!hsm.hasKey(PreuveIntegriteService.ALIAS_SYSTEME))
        {
            hsm.storePrivateKey(PreuveIntegriteService.ALIAS_SYSTEME, pki.generateNativeKeyPair());
        }
        reset(horodatage);
        when(horodatage.horodater(anyString()))
            .thenAnswer(i -> new HorodatageService.HorodatageResult(new byte[] { 1, 2, 3 }, Instant.now()));
    }

    private JournalAudit entree()
    {
        compteur++;
        return journal.save(JournalAudit.builder()
            .horodatage(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(compteur))
            .action(AuditAction.DOCUMENT_CONSULTE).cibleType(AuditCible.DOCUMENT).cibleId("doc-" + compteur)
            .description("consultation " + compteur).succes(true).build());
    }

    @Test
    void chainage_attribueDesPositionsConsecutives_etLaChaineEstIntacte()
    {
        entree(); entree(); entree();

        assertThat(service.calculerChainage()).isEqualTo(3);
        assertThat(service.calculerChainage()).isZero(); // idempotent

        List<JournalAudit> chaine = journal.findByPositionChaineIsNotNullOrderByPositionChaineAsc();
        assertThat(chaine).extracting(JournalAudit::getPositionChaine).containsExactly(1L, 2L, 3L);
        assertThat(service.verifierChaine(null).isChaineIntacte()).isTrue();
    }

    @Test
    void entreeValideeEnRetard_avecUnIdInferieur_estChaineeALaSuite_sansFausseRupture()
    {
        // Simule une transaction lente : une entrée d'id ÉLEVÉ est déjà chaînée quand une entrée
        // d'id INFÉRIEUR devient visible. Avec l'ancien ordre (par id), la vérification aurait
        // signalé une rupture qui n'en est pas une.
        jdbc.update("""
            INSERT INTO journal_audit (id, horodatage, action, cible_type, cible_id, description, succes)
            VALUES (1000000, now(), 'DOCUMENT_CONSULTE', 'DOCUMENT', 'doc-rapide', 'transaction rapide', true)
            """);
        service.calculerChainage();

        JournalAudit lente = entree(); // id issu de la séquence, très inférieur à 1 000 000
        assertThat(lente.getId()).isLessThan(1_000_000L);
        service.calculerChainage();

        List<JournalAudit> chaine = journal.findByPositionChaineIsNotNullOrderByPositionChaineAsc();
        assertThat(chaine).extracting(JournalAudit::getId).containsExactly(1_000_000L, lente.getId());
        assertThat(service.verifierChaine(null).isChaineIntacte()).isTrue();
    }

    @Test
    void entreeAlteree_estDetectee()
    {
        entree(); JournalAudit cible = entree(); entree();
        service.calculerChainage();

        jdbc.update("UPDATE journal_audit SET description = 'falsifié' WHERE id = ?", cible.getId());

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures()).extracting(r -> r.getId()).containsExactly(cible.getId());
    }

    @Test
    void scellement_seulementSIlYAEuDeLActivite()
    {
        assertThat(service.scellerSiNecessaire()).isFalse(); // chaîne vide
        verify(horodatage, never()).horodater(anyString());

        entree();
        service.calculerChainage();
        assertThat(service.scellerSiNecessaire()).isTrue();
        assertThat(service.scellerSiNecessaire()).isFalse(); // rien de nouveau : aucun appel TSA
        verify(horodatage, times(1)).horodater(anyString());

        entree();
        service.calculerChainage();
        assertThat(service.scellerSiNecessaire()).isTrue();
        verify(horodatage, times(2)).horodater(anyString());
        assertThat(sceaux.count()).isEqualTo(2);
    }

    @Test
    void echecDeLaTsa_rienNEstEnregistre_etLePassageSuivantReessaie()
    {
        entree();
        service.calculerChainage();

        when(horodatage.horodater(anyString())).thenReturn(null);
        assertThat(service.scellerSiNecessaire()).isFalse();
        assertThat(sceaux.count()).isZero();

        when(horodatage.horodater(anyString()))
            .thenReturn(new HorodatageService.HorodatageResult(new byte[] { 9 }, Instant.now()));
        assertThat(service.scellerSiNecessaire()).isTrue();
        assertThat(sceaux.count()).isEqualTo(1);
    }

    // ═══════════════════════════════════════════════════════════════════════════════════════════════════════
    // Chaînage HMAC (clé du HSM), scellements signés, registre hors base
    // ═══════════════════════════════════════════════════════════════════════════════════════════════════════

    private String canonique(JournalAudit e)
    {
        return ReflectionTestUtils.invokeMethod(service, "serialiserCanonique", e);
    }

    private static String sha256(String texte)
    {
        try
        {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(texte.getBytes(StandardCharsets.UTF_8)));
        }
        catch (Exception e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static final char SEP = '\u001F';

    /** Ce que ferait un attaquant qui ne connaît PAS la clé : refaire la chaîne avec l'ancien SHA-256 public. */
    private void reecrireEnSha256Simple(long positionDepart, long positionFin)
    {
        List<JournalAudit> chaine = journal.findByPositionChaineIsNotNullOrderByPositionChaineAsc();
        String precedent = sha256("GENESE-CHAINE-AUDIT-MADEARCHIVE");
        for (JournalAudit e : chaine)
        {
            if (e.getPositionChaine() >= positionDepart && e.getPositionChaine() <= positionFin)
            {
                String hash = sha256(precedent + SEP + canonique(e));
                jdbc.update("UPDATE journal_audit SET chain_hash = ? WHERE id = ?", hash, e.getId());
                precedent = hash;
            }
            else
            {
                precedent = e.getChainHash();
            }
        }
    }

    @Test
    void chainageHmac_uneReecritureCompleteSansLaCleEstDetectee()
    {
        entree(); JournalAudit cible = entree(); entree(); entree();
        service.calculerChainage();
        assertThat(configuration.findById(1L)).isPresent();
        assertThat(configuration.findById(1L).get().getHmacDepuisPosition()).isEqualTo(1L);

        // L'attaquant modifie une entrée puis recalcule TOUTE la suite avec l'algorithme public (SHA-256)
        jdbc.update("UPDATE journal_audit SET description = 'falsifié' WHERE id = ?", cible.getId());
        reecrireEnSha256Simple(2L, Long.MAX_VALUE);

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures()).isNotEmpty();
    }

    /**
     * Pire cas pour la chaîne : l'attaquant a la main sur le serveur — il écrit librement dans PostgreSQL, possède la clé
     * HMAC et la clé du système (HSM compromis) et peut réécrire le registre des scellements. Il modifie une entrée,
     * recalcule TOUTE la suite avec de vrais HMAC, réécrit l'empreinte scellée, re-signe le scellement et refait le
     * registre : base, chaînage, signature et registre sont cohérents entre eux, la vérification ne voit plus rien.
     * Seul le jeton RFC 3161 du scellement — émis par un tiers, qui atteste l'empreinte d'origine — ne peut pas être
     * réécrit : il révèle la falsification.
     */
    @Test
    void reecritureCompleteAvecLesCles_estRevelee_parLHorodatageDuScellement()
    {
        entree(); JournalAudit cible = entree(); entree();
        service.calculerChainage();
        service.scellerSiNecessaire();
        AuditChainSeal sceau = sceaux.findTopByOrderByIdDesc();
        String empreinteHorodatee = sceau.getDernierChainHash();

        // Le TSA ne reconnaît (et n'atteste) que l'empreinte d'origine : il n'a jamais vu la nouvelle.
        when(jetons.verifier(any(), anyString())).thenAnswer(i ->
            empreinteHorodatee.equals(i.getArgument(1))
                ? made.archive.integrite.service.HorodatageVerificationService.Etat.ATTESTE_ANCRE
                : made.archive.integrite.service.HorodatageVerificationService.Etat.EMPREINTE_DIFFERENTE);
        assertThat(service.verifierChaine(null).isChaineIntacte()).as("avant l'attaque").isTrue();

        String nouveauBout = falsifierToutLeJournalAvecLesCles(cible, sceau);
        assertThat(nouveauBout).isNotEqualTo(empreinteHorodatee);

        // Sans le contrôle des jetons RFC 3161, la falsification est parfaitement cohérente : indétectable.
        when(jetons.verifier(any(), anyString())).thenReturn(null);
        assertThat(service.verifierChaine(null).isChaineIntacte()).as("sans le contrôle de l'horodatage").isTrue();

        // Avec lui, le jeton du tiers atteste toujours l'empreinte d'origine : la falsification est révélée.
        when(jetons.verifier(any(), anyString())).thenAnswer(i ->
            empreinteHorodatee.equals(i.getArgument(1))
                ? made.archive.integrite.service.HorodatageVerificationService.Etat.ATTESTE_ANCRE
                : made.archive.integrite.service.HorodatageVerificationService.Etat.EMPREINTE_DIFFERENTE);
        ChaineAuditVerificationDto resultat = service.verifierChaine(null);

        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures())
            .anyMatch(r -> r.getDescription().contains("jeton d'horodatage") && r.getDescription().contains("atteste une autre empreinte"));
    }

    /**
     * L'attaque du pire cas : modification d'une entrée + recalcul complet de la chaîne avec la vraie clé HMAC, réécriture
     * de l'empreinte scellée, re-signature du scellement avec la clé du système et refonte du registre hors base.
     * @return la nouvelle empreinte du bout de la chaîne
     */
    private String falsifierToutLeJournalAvecLesCles(JournalAudit cible, AuditChainSeal sceau)
    {
        // ── L'attaque : modification + recalcul complet de la chaîne avec la vraie clé HMAC ──
        jdbc.update("UPDATE journal_audit SET description = 'falsifié' WHERE id = ?", cible.getId());
        long debutHmac = configuration.findById(1L).orElseThrow().getHmacDepuisPosition();
        String cle = configuration.findById(1L).orElseThrow().getCleAlias();
        String nouveauBout = hsm.avecHmac(cle, calcul ->
        {
            String precedent = sha256("GENESE-CHAINE-AUDIT-MADEARCHIVE");
            for (JournalAudit e : journal.findByPositionChaineIsNotNullOrderByPositionChaineAsc())
            {
                String hash = ReflectionTestUtils.invokeMethod(service, "maillon", e.getPositionChaine(), debutHmac, calcul,
                    precedent, canonique(journal.findById(e.getId()).orElseThrow()));
                jdbc.update("UPDATE journal_audit SET chain_hash = ? WHERE id = ?", hash, e.getId());
                precedent = hash;
            }
            return precedent;
        });
        // … puis réécriture de l'empreinte scellée et re-signature du scellement avec la clé du système
        jdbc.update("UPDATE audit_chain_seals SET dernier_chain_hash = ? WHERE id = ?", nouveauBout, sceau.getId());
        AuditChainSeal reecrit = sceaux.findById(sceau.getId()).orElseThrow();
        String signature = hsm.sign(PreuveIntegriteService.ALIAS_SYSTEME,
            ReflectionTestUtils.invokeMethod(service, "empreinteScellement", reecrit));
        jdbc.update("UPDATE audit_chain_seals SET signature = ? WHERE id = ?", signature, sceau.getId());

        // … et du registre hors base (accès au serveur) : il le refait avec le scellement réécrit.
        try { Files.deleteIfExists(DOSSIER_HSM.resolve("audit-scellements.registre")); }
        catch (IOException e) { throw new IllegalStateException(e); }
        registre.ajouter(sceaux.findById(sceau.getId()).orElseThrow());
        return nouveauBout;
    }

    /**
     * ATTAQUE NON DÉTECTÉE (scénario 9) : même attaque que celle du scénario 5 (chaîne, base, signatures et registre
     * réécrits avec les clés), mais l'attaquant obtient en plus, auprès de l'autorité d'horodatage, un jeton valide pour
     * la NOUVELLE empreinte du scellement (elle signe pour n'importe qui) et le range à la place de l'ancien. Toutes
     * les preuves internes redeviennent cohérentes : le système rend « chaîne intacte », la falsification passe
     * inaperçue. Seule une trace hors du serveur (ancrage externe, copie du registre) pourrait la révéler.
     * Le test affirme ce résultat (détecté : non) pour qu'il reste documenté et suivi.
     */
    @Test
    void attaquantQuiObtientUnHorodatageValideDuNouveauScellement_n_est_pas_detecte()
    {
        entree(); JournalAudit cible = entree(); entree();
        service.calculerChainage();
        service.scellerSiNecessaire();
        AuditChainSeal sceau = sceaux.findTopByOrderByIdDesc();
        String empreinteHorodatee = sceau.getDernierChainHash();
        when(jetons.verifier(any(), anyString())).thenAnswer(i ->
            empreinteHorodatee.equals(i.getArgument(1))
                ? made.archive.integrite.service.HorodatageVerificationService.Etat.ATTESTE_ANCRE
                : made.archive.integrite.service.HorodatageVerificationService.Etat.EMPREINTE_DIFFERENTE);
        assertThat(service.verifierChaine(null).isChaineIntacte()).as("avant l'attaque").isTrue();

        String nouveauBout = falsifierToutLeJournalAvecLesCles(cible, sceau);
        when(jetons.verifier(any(), anyString())).thenAnswer(i ->
            nouveauBout.equals(i.getArgument(1))
                ? made.archive.integrite.service.HorodatageVerificationService.Etat.ATTESTE_ANCRE
                : made.archive.integrite.service.HorodatageVerificationService.Etat.EMPREINTE_DIFFERENTE);

        assertThat(service.verifierChaine(null).isChaineIntacte())
            .as("falsification complète avec un horodatage valide de la nouvelle empreinte : non détectée").isTrue();
    }

    @Test
    void historiqueEnSha256_estVerrouilleParLePremierMaillonHmac()
    {
        // Historique d'avant l'évolution : deux entrées chaînées en SHA-256 simple, avant toute configuration HMAC.
        JournalAudit a = entree(); JournalAudit b = entree();
        String h0 = sha256("GENESE-CHAINE-AUDIT-MADEARCHIVE");
        String h1 = sha256(h0 + SEP + canonique(a));
        String h2 = sha256(h1 + SEP + canonique(b));
        jdbc.update("UPDATE journal_audit SET chain_hash = ?, position_chaine = 1 WHERE id = ?", h1, a.getId());
        jdbc.update("UPDATE journal_audit SET chain_hash = ?, position_chaine = 2 WHERE id = ?", h2, b.getId());

        entree();
        service.calculerChainage();
        assertThat(configuration.findById(1L).get().getHmacDepuisPosition()).isEqualTo(3L);
        assertThat(service.verifierChaine(null).isChaineIntacte()).isTrue();

        // Réécrire l'historique SHA-256 (entrées 1 et 2) sans toucher au maillon HMAC : le maillon 3 le trahit.
        jdbc.update("UPDATE journal_audit SET description = 'ancienne entrée falsifiée' WHERE id = ?", a.getId());
        reecrireEnSha256Simple(1L, 2L);
        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures()).hasSize(1);          // le maillon HMAC n°3, calculé sur l'ancien historique
    }

    @Test
    void cleDeChainageDifferente_neJugePasLesMaillons_etSuspendLeChainage()
    {
        entree(); entree();
        service.calculerChainage();
        jdbc.update("UPDATE audit_chain_config SET cle_empreinte = 'autre-empreinte'");

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.getRuptures()).isEmpty();                 // pas de fausse falsification
        assertThat(resultat.getAnomaliesGlobales()).hasSize(1);
        assertThat(resultat.isChaineIntacte()).isFalse();

        entree();
        assertThatThrownBy(() -> service.calculerChainage()).isInstanceOf(CleChaineAuditException.class);
        assertThat(journal.findByChainHashIsNullOrderByIdAsc()).hasSize(1);   // l'entrée attend, rien n'est chaîné de travers
    }

    @Test
    void cleDeChainageAbsenteDuHsm_estUneAnomalieGlobale_pasUneFalsification()
    {
        entree(); entree();
        service.calculerChainage();
        jdbc.update("UPDATE audit_chain_config SET cle_alias = 'alias-inexistant'");

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.getRuptures()).isEmpty();
        assertThat(resultat.getAnomaliesGlobales()).hasSize(1);
    }

    @Test
    void scellementsSignes_etChaines_leRegistreEstTenuHorsBase()
    {
        entree(); service.calculerChainage(); assertThat(service.scellerSiNecessaire()).isTrue();
        entree(); service.calculerChainage(); assertThat(service.scellerSiNecessaire()).isTrue();

        List<AuditChainSeal> liste = sceaux.findAllByOrderByIdAsc();
        assertThat(liste).hasSize(2);
        assertThat(liste).allSatisfy(s ->
        {
            assertThat(s.getSignature()).isNotBlank();
            assertThat(s.getSignatureAlias()).isEqualTo(PreuveIntegriteService.ALIAS_SYSTEME);
            assertThat(s.getDernierPositionChaine()).isNotNull();
        });
        assertThat(liste.get(0).getEmpreintePrecedente()).isNull();
        assertThat(liste.get(1).getEmpreintePrecedente()).isNotBlank();
        assertThat(service.verifierChaine(null).isChaineIntacte()).isTrue();
        assertThat(registreLignes()).isEqualTo(2);
    }

    private long registreLignes()
    {
        try
        {
            return Files.readAllLines(DOSSIER_HSM.resolve("audit-scellements.registre")).stream().filter(l -> !l.isBlank()).count();
        }
        catch (IOException e)
        {
            return -1;
        }
    }

    @Test
    void scellementSupprime_estDetecteGraceAuRegistre()
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        Long dernier = sceaux.findTopByOrderByIdDesc().getId();

        jdbc.update("DELETE FROM audit_chain_seals WHERE id = ?", dernier);     // l'attaquant efface le dernier scellement

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getAnomaliesGlobales()).anyMatch(a -> a.contains("DISPARU") && a.contains(String.valueOf(dernier)));
    }

    @Test
    void scellementDuMilieuSupprime_rompLeLien()
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        Long milieu = sceaux.findAllByOrderByIdAsc().get(1).getId();

        jdbc.update("DELETE FROM audit_chain_seals WHERE id = ?", milieu);

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures()).anyMatch(r -> r.getDescription().contains("lien avec le scellement précédent"));
        assertThat(resultat.getAnomaliesGlobales()).anyMatch(a -> a.contains("DISPARU"));
    }

    @Test
    void signatureRetireeOuFalsifiee_dUnScellement_estDetectee()
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        Long id = sceaux.findTopByOrderByIdDesc().getId();

        jdbc.update("UPDATE audit_chain_seals SET signature = NULL WHERE id = ?", id);
        assertThat(service.verifierChaine(null).getRuptures())
            .anyMatch(r -> r.getDescription().contains("signature du système a été retirée"));

        jdbc.update("UPDATE audit_chain_seals SET signature = ? WHERE id = ?", "00".repeat(256), id);
        assertThat(service.verifierChaine(null).getRuptures())
            .anyMatch(r -> r.getDescription().contains("signature du système invalide"));
    }

    @Test
    void scellementFabriqueSansLaCleDuSysteme_estDetecte()
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        JournalAudit bout = journal.findTopByPositionChaineIsNotNullOrderByPositionChaineDesc();

        // Un faux scellement qui reprend exactement le bout de chaîne, avec une signature inventée
        AuditChainSeal faux = new AuditChainSeal();
        faux.setDernierEntryId(bout.getId());
        faux.setDernierPositionChaine(bout.getPositionChaine());
        faux.setDernierChainHash(bout.getChainHash());
        faux.setEmpreintePrecedente("0".repeat(64));
        faux.setSignatureAlias(PreuveIntegriteService.ALIAS_SYSTEME);
        faux.setSignature("ab".repeat(256));
        sceaux.save(faux);

        ChaineAuditVerificationDto resultat = service.verifierChaine(null);
        assertThat(resultat.isChaineIntacte()).isFalse();
        assertThat(resultat.getRuptures()).anyMatch(r -> r.getDescription().contains("signature du système invalide"));
        assertThat(resultat.getAnomaliesGlobales()).anyMatch(a -> a.contains("absent(s) du registre"));
    }

    @Test
    void registreIntrouvable_alorsQueDesScellementsSignesExistent_estSignale() throws Exception
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        Files.deleteIfExists(DOSSIER_HSM.resolve("audit-scellements.registre"));

        assertThat(service.verifierChaine(null).getAnomaliesGlobales()).anyMatch(a -> a.contains("introuvable"));
    }

    @Test
    void anomaliesGlobales_nonDetailleesAUnAdminUo()
    {
        entree(); service.calculerChainage(); service.scellerSiNecessaire();
        jdbc.update("DELETE FROM audit_chain_seals");

        ChaineAuditVerificationDto vueAdminUo = service.verifierChaine(java.util.Set.of(42L));
        assertThat(vueAdminUo.getAnomaliesGlobales()).isEmpty();
        assertThat(vueAdminUo.isRupturesHorsPerimetre()).isTrue();
        assertThat(vueAdminUo.isChaineIntacte()).isFalse();
    }
}
