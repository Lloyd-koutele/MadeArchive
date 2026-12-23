package made.archive.integrite.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.integrite.config.HorodatageProperties;
import made.archive.utilisateur.config.RedisCacheConfig;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.notification.entite.NotificationType;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.document.repository.DocumentRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;
import made.archive.notification.service.NotificationService;
import org.bouncycastle.asn1.cmp.PKIStatus;
import org.bouncycastle.tsp.TSPAlgorithms;
import org.bouncycastle.tsp.TimeStampRequest;
import org.bouncycastle.tsp.TimeStampRequestGenerator;
import org.bouncycastle.tsp.TimeStampResponse;
import org.bouncycastle.tsp.TimeStampToken;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Horodatage RFC 3161 (TSA) du hash PDF/A d'un document — voir
 * HorodatageProperties pour l'autorité utilisée (gratuit FreeTSA.org par
 * défaut, payant optionnel et prioritaire si configuré — jamais de repli
 * silencieux de l'un vers l'autre, voir sa Javadoc) et
 * alerterAdminHorodatageInvalide pour l'alerte admin (avec cooldown) en cas
 * de panne persistante du TSA configuré (ex. abonnement payant coupé).
 *
 * Complète pkiSignature (DocumentUploadeService, HSM) sans s'y substituer :
 * la signature PKI prouve QUI a archivé et QUE le contenu n'a pas changé
 * depuis ; le jeton d'horodatage prouve QUAND, via un tiers indépendant de
 * cette application — quelqu'un qui ne fait pas confiance à cette base de
 * données peut vérifier le jeton contre le certificat public du TSA.
 *
 * Toujours best-effort et TOUJOURS après coup : le document est déjà
 * archivé et enregistré avant que l'horodatage soit seulement tenté (voir
 * horodaterApresUpload) — même principe que RegexGenerationService, un TSA
 * lent ou injoignable ne doit jamais faire attendre l'archivage lui-même.
 * horodater(...) elle-même ne lève jamais d'exception, elle retourne null
 * en cas d'échec. Jamais d'abandon : un document sans horodatage reste
 * repris indéfiniment par HorodatageRetryScheduler, tant qu'il n'a pas
 * fini par réussir.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HorodatageService
{
    private final HorodatageProperties properties;
    private final WebClient.Builder webClientBuilder;
    private final DocumentRepository documentRepository;
    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final CacheManager cacheManager;
    private final AuditLogService auditLogService;
    private final TsaAncreService tsaAncreService;
    private final PreuveIntegriteService preuveIntegriteService;

    private static final List<DocumentStatus> STATUTS_EXCLUS =
        List.of(DocumentStatus.DELETED, DocumentStatus.CORBEILLE);

    /** Le TSA doit répondre vite ou pas du tout — jamais retarder autre chose derrière lui. */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** Clé fixe unique dans CACHE_HORODATAGE_INVALIDE_COOLDOWN — le cooldown est
     *  GLOBAL, pas par document (voir alerterAdminHorodatageInvalide). */
    private static final String CLE_COOLDOWN_HORODATAGE_INVALIDE = "horodatage-invalide";

    /** Date du premier échec de connexion à la TSA non encore suivi d'un succès (null = la TSA répond). */
    private final AtomicReference<Instant> premierEchecConnexion = new AtomicReference<>();

    public record HorodatageResult(byte[] token, Instant date) {}

    /**
     * @param pdfaSha256Hex le hash SHA-256 du PDF/A, en hexadécimal (même
     *                       valeur que Document.pdfaSha256) — jamais le
     *                       fichier lui-même, seul le hash part vers le TSA.
     * @return le jeton + l'heure certifiée, ou null si l'horodatage a échoué
     *         (TSA injoignable, timeout de 5s dépassé, réponse invalide...).
     */
    public HorodatageResult horodater(String pdfaSha256Hex)
    {
        try
        {
            byte[] digest = HexFormat.of().parseHex(pdfaSha256Hex);

            TimeStampRequestGenerator requestGenerator = new TimeStampRequestGenerator();
            requestGenerator.setCertReq(true);
            BigInteger nonce = BigInteger.valueOf(new SecureRandom().nextLong());
            TimeStampRequest tsRequest = requestGenerator.generate(TSPAlgorithms.SHA256, digest, nonce);

            byte[] requestBytes = tsRequest.getEncoded();
            String urlActive = properties.urlActive();
            byte[] responseBytes = webClientBuilder.build()
                .post()
                .uri(urlActive)
                .headers(h -> {
                    if (properties.authentificationConfiguree())
                    {
                        h.setBasicAuth(properties.getUsername(), properties.getPassword());
                    }
                })
                .contentType(MediaType.valueOf("application/timestamp-query"))
                .bodyValue(requestBytes)
                .retrieve()
                .bodyToMono(byte[].class)
                .timeout(TIMEOUT)
                .block();

            TimeStampResponse tsResponse = new TimeStampResponse(responseBytes);
            tsResponse.validate(tsRequest);

            if (tsResponse.getStatus() != PKIStatus.GRANTED && tsResponse.getStatus() != PKIStatus.GRANTED_WITH_MODS)
            {
                // Rejet explicite du TSA (pas une panne réseau) — couvre notamment un
                // abonnement payant coupé (impayé, quota dépassé) quand le fournisseur
                // répond quand même, plutôt que de simplement devenir injoignable.
                log.warn("[Horodatage] TSA a refusé la requête ({}) : {}", urlActive, tsResponse.getStatusString());
                alerterAdminHorodatageInvalide(urlActive, tsResponse.getStatusString());
                return null;
            }

            TimeStampToken token = tsResponse.getTimeStampToken();
            Instant genTime = token.getTimeStampInfo().getGenTime().toInstant();

            // Réponse EN DIRECT du TSA configuré : son certificat devient une ancre de confiance (hors base) pour
            // la vérification ultérieure des jetons stockés.
            tsaAncreService.memoriser(token);

            if (premierEchecConnexion.getAndSet(null) != null)
            {
                log.info("[Horodatage] La TSA répond de nouveau");
            }
            log.info("[Horodatage] Jeton RFC 3161 obtenu, généré le {}", genTime);
            return new HorodatageResult(token.getEncoded(), genTime);
        }
        catch (Exception e)
        {
            // best-effort par nature — voir le javadoc de la classe. Ne
            // jamais faire remonter cette exception à l'appelant. Couvre
            // aussi le dépassement du timeout ci-dessus (TimeoutException),
            // ainsi qu'une source coupée par le fournisseur (abonnement payant
            // impayé, ex. connexion refusée ou 401/403).
            log.warn("[Horodatage] Échec de l'horodatage RFC 3161 (non bloquant) : {}", e.getMessage());
            signalerEchecConnexion(properties.urlActive(), libelleRaison(e));
            return null;
        }
    }

    /**
     * Premier échec de connexion : on le note seulement et on réessaiera (reprise planifiée toutes les 2 minutes ou
     * prochain archivage). Les administrateurs ne sont prévenus que si une tentative ultérieure échoue encore
     * au moins {@code horodatage.delai-alerte-ms} après le premier échec — voir HorodatageProperties.
     */
    private void signalerEchecConnexion(String urlActive, String raison)
    {
        Instant maintenant = Instant.now();
        Instant premier = premierEchecConnexion.updateAndGet(p -> p == null ? maintenant : p);
        if (Duration.between(premier, maintenant).toMillis() < properties.getDelaiAlerteMs())
        {
            log.info("[Horodatage] Premier échec de connexion à la TSA ({}) : nouvelle tentative avant d'alerter l'administration",
                urlActive);
            return;
        }
        alerterAdminHorodatageInvalide(urlActive, raison);
    }

    /** Raison lisible par un administrateur — jamais une trace Java brute (le détail reste dans les journaux). */
    static String libelleRaison(Throwable e)
    {
        for (Throwable t = e; t != null; t = t.getCause())
        {
            if (t instanceof TimeoutException)
            {
                return "délai de " + TIMEOUT.toSeconds() + " secondes dépassé";
            }
            if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException)
            {
                return "connexion impossible";
            }
            if (t instanceof org.springframework.web.reactive.function.client.WebClientResponseException r)
            {
                return "réponse HTTP " + r.getStatusCode().value();
            }
        }
        return "erreur technique";
    }

    /**
     * Alerte best-effort à tous les ADMIN globaux — jamais plus d'une fois par
     * cooldown (voir RedisCacheConfig.CACHE_HORODATAGE_INVALIDE_COOLDOWN, 8h),
     * même si plusieurs documents échouent dans la même fenêtre. Couvre
     * notamment le scénario d'un abonnement payant coupé par le fournisseur
     * (impayé, quota dépassé...) : un seul message suffit, l'admin n'a pas
     * besoin d'un par document pour comprendre que c'est LE LIEN vers le TSA
     * qui est cassé, pas tel ou tel document.
     */
    private void alerterAdminHorodatageInvalide(String urlActive, String raison)
    {
        try
        {
            Cache cache = cacheManager.getCache(RedisCacheConfig.CACHE_HORODATAGE_INVALIDE_COOLDOWN);
            if (cache != null && cache.get(CLE_COOLDOWN_HORODATAGE_INVALIDE) != null)
            {
                return;
            }

            List<User> admins = userRepository.findByRoleName(Role_Name.ADMIN);
            notificationService.notifier(admins, NotificationType.HORODATAGE_INDISPONIBLE,
                "L'horodatage automatique des documents (RFC 3161) est actuellement indisponible : "
                    + urlActive + " n'est pas joignable ou a refusé la connexion"
                    + (raison != null ? " (" + raison + ")" : "") + ", y compris après une nouvelle tentative. "
                    + "Aucun document n'est bloqué — l'horodatage sera retenté automatiquement — "
                    + "mais vérifiez la configuration TSA (et un éventuel abonnement payant impayé) dans le fichier .env du serveur.");

            if (cache != null)
            {
                cache.put(CLE_COOLDOWN_HORODATAGE_INVALIDE, Instant.now());
            }
        }
        catch (Exception e)
        {
            // Best-effort — une alerte manquée ne doit jamais faire échouer
            // l'horodatage lui-même, déjà en cours d'échec pour une tout autre raison.
            log.warn("[Horodatage] Échec de la notification d'indisponibilité (best-effort) : {}", e.getMessage());
        }
    }

    /**
     * Premier essai, juste après l'archivage — voir DocumentUploadeService.
     * Bean séparé (pas une méthode privée de DocumentUploadeService) :
     * @Async repose sur un proxy AOP, un auto-appel (this.xxx()) le
     * contournerait silencieusement — même piège que RegexGenerationService
     * (voir sa Javadoc). Recharge le document par id plutôt que de réutiliser
     * l'entité de l'appelant, pour la même raison : elle peut être détachée
     * une fois la transaction d'origine terminée.
     *
     * Un succès ici reste silencieux — c'est le cas normal, attendu, pas la
     * peine de notifier pour ce qui a marché du premier coup. Un échec, en
     * revanche, prévient l'archiviste qui a archivé : le document existe et
     * reste consultable, seul l'horodatage manque pour l'instant, et
     * HorodatageRetryScheduler le complètera automatiquement plus tard.
     *
     * VOLONTAIREMENT PAS @Transactional (retiré le 09/2026 — même raisonnement
     * que RegexGenerationService, voir sa Javadoc) : garder une connexion JDBC
     * ouverte pendant l'appel TSA (jusqu'à 5s, voir horodater ci-dessus) pour un
     * traitement qui peut tourner en parallèle sur CHAQUE document archivé
     * (contrairement à RegexGenerationService, une seule fois par type) — un
     * risque de contention sur le pool HikariCP bien réel sous charge, même si
     * individuellement plus court que l'appel Ollama qui a motivé ce même
     * correctif là-bas. findByIdWithUploadedBy charge uploadedBy en EAGER : sans
     * ça, y accéder plus bas (notification d'échec) après la fermeture de la
     * session lèverait une LazyInitializationException (uploadedBy est
     * FetchType.LAZY sur Document, à la différence de metaData déjà EAGER pour
     * RegexGenerationService).
     */
    @Async
    public void horodaterApresUpload(UUID documentId)
    {
        Document doc = documentRepository.findByIdWithUploadedBy(documentId).orElse(null);
        if (doc == null)
        {
            log.warn("[Horodatage] Document {} introuvable, horodatage ignoré", documentId);
            return;
        }

        HorodatageResult resultat = horodater(doc.getPdfaSha256());
        if (resultat != null)
        {
            doc.setHorodatageToken(resultat.token());
            doc.setHorodatageDate(resultat.date());
            documentRepository.save(doc);
            journaliserHorodatage(doc, resultat.date(), false);
            return;
        }

        try
        {
            notificationService.notifier(
                List.of(doc.getUploadedBy()),
                NotificationType.DOCUMENT_HORODATAGE_ECHEC,
                "Le document \"" + doc.getTitre() + "\" est enregistré, mais son horodatage n'a pas pu être "
                    + "obtenu pour l'instant (service d'horodatage injoignable). Il sera complété "
                    + "automatiquement dès que possible — aucune action de votre part n'est nécessaire.");
        }
        catch (Exception e)
        {
            log.warn("[Horodatage] Notification d'échec (best-effort) non envoyée pour {} : {}",
                documentId, e.getMessage());
        }
    }

    /** Trace dans le journal (donc dans le journal de cycle de vie du document) l'obtention du jeton. */
    private void journaliserHorodatage(Document doc, Instant date, boolean repriseDifferee)
    {
        auditLogService.log(null, AuditAction.DOCUMENT_HORODATE, AuditCible.DOCUMENT,
            doc.getId().toString(),
            doc.getUniteOrganisationnelle() != null ? doc.getUniteOrganisationnelle().getId() : null,
            "Jeton d'horodatage RFC 3161 obtenu (heure certifiée " + date + ")"
                + (repriseDifferee ? " — reprise différée après un échec initial" : ""),
            true);
    }

    /**
     * Reprise différée — voir HorodatageRetryScheduler. Aucun abandon : un
     * document sans horodatage reste candidat indéfiniment, tant qu'il n'a
     * pas fini par réussir. Chaque document est traité indépendamment ;
     * l'échec de l'un n'empêche jamais les suivants. Contrairement à un
     * échec initial (silencieux ici, pas de notification répétée à chaque
     * passage — voir horodaterApresUpload pour la seule alerte d'échec), un
     * SUCCÈS ici notifie l'archiviste : il avait été prévenu que ça manquait,
     * il mérite de savoir que c'est réglé.
     *
     * VOLONTAIREMENT PAS @Transactional (retiré le 09/2026 — même raisonnement
     * que horodaterApresUpload/RegexGenerationService, voir leurs Javadoc) :
     * cette méthode BOUCLE sur potentiellement plusieurs documents, chacun avec
     * son propre appel TSA (jusqu'à 5s) — tenir UNE SEULE connexion JDBC ouverte
     * pour tout le lot aurait été pire que le cas à un seul document. Chaque
     * documentRepository.save(doc) dans la boucle ouvre désormais sa propre
     * transaction courte, libérant la connexion entre deux documents.
     */
    public void retenterEchecs()
    {
        List<Document> aReessayer = documentRepository.findByHorodatageTokenIsNullAndStatusNotIn(STATUTS_EXCLUS);
        if (aReessayer.isEmpty())
        {
            return;
        }

        log.info("[Horodatage] Reprise différée : {} document(s) sans horodatage à traiter", aReessayer.size());
        int reussis = 0;
        for (Document doc : aReessayer)
        {
            // Ne jamais faire certifier par un tiers une empreinte lue en base sans s'être assuré qu'elle est
            // authentique : un attaquant qui réécrit le hash et efface le jeton obtiendrait sinon un jeton valide
            // sur sa fausse valeur. Seule une signature valide sur CETTE empreinte autorise l'horodatage.
            if (!preuveIntegriteService.empreinteAuthentique(doc))
            {
                log.error("[Horodatage] Document {} NON horodaté : son empreinte en base ne correspond à aucune "
                    + "signature de confiance (preuves altérées ou clé de vérification indisponible)", doc.getId());
                continue;
            }
            HorodatageResult resultat = horodater(doc.getPdfaSha256());
            if (resultat == null)
            {
                continue;
            }

            doc.setHorodatageToken(resultat.token());
            doc.setHorodatageDate(resultat.date());
            documentRepository.save(doc);
            journaliserHorodatage(doc, resultat.date(), true);
            reussis++;

            try
            {
                notificationService.notifier(
                    List.of(doc.getUploadedBy()),
                    NotificationType.DOCUMENT_HORODATAGE_REUSSI,
                    "Le document \"" + doc.getTitre() + "\" est maintenant horodaté.");
            }
            catch (Exception e)
            {
                log.warn("[Horodatage] Notification de succès (best-effort) non envoyée pour {} : {}",
                    doc.getId(), e.getMessage());
            }
        }
        log.info("[Horodatage] Reprise différée terminée : {}/{} document(s) horodaté(s)", reussis, aReessayer.size());
    }
}
