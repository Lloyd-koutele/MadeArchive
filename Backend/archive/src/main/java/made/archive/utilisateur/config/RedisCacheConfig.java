package made.archive.utilisateur.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import made.archive.organisation.dto.UOParentIdPair;
import made.archive.utilisateur.security.CachedUserAuth;

/**
 * Cache Redis — voir utilisateur.security.AuthCacheService (résolution utilisateur pour le
 * filtre JWT, appelée à CHAQUE requête authentifiée) et
 * organisation.UOTreeCacheService (arbre des UO, lu à quasi chaque listing de
 * documents/dossiers, écrit seulement à la création/déplacement/suppression
 * d'une UO).
 *
 * Un sérialiseur JSON FORTEMENT TYPÉ par cache (pas un sérialiseur générique
 * partagé) : chaque cache ne contient jamais qu'une seule forme de valeur
 * connue à l'avance (CachedUserAuth, List&lt;UOParentIdPair&gt;), donc pas
 * besoin d'information de type polymorphe embarquée dans le JSON (le
 * mécanisme "@class" des sérialiseurs génériques, qui a aussi une surface de
 * sécurité à surveiller côté désérialisation) — plus simple et plus sûr ici.
 *
 * Volontairement PAS de cache par défaut illimité : chaque cache nommé a son
 * propre TTL, adapté à la fréquence de changement réelle de sa donnée — un
 * cache sans expiration sur de la donnée d'autorisation serait dangereux (voir
 * la Javadoc d'AuthCacheService sur l'éviction précise déjà en place ; le TTL
 * n'est qu'un filet de sécurité en plus, pas le mécanisme principal).
 *
 * TTL du cache d'authentification volontairement COURT (2 min, pas les 30 min
 * de l'arbre UO ci-dessous) : c'est de la donnée d'autorisation, pas un simple
 * confort de navigation — l'éviction explicite (AuthCacheService) couvre déjà
 * les changements faits PAR l'appli (blocage, rôle, mot de passe), ce TTL ne
 * borne que le cas résiduel d'un changement fait EN DEHORS d'elle (édition
 * manuelle en base, réinitialisation de la base...), que rien ne peut évincer
 * explicitement puisque l'appli n'en a jamais connaissance.
 */
@Configuration
@EnableCaching
public class RedisCacheConfig
{
    /** Résolution utilisateur pour le filtre JWT — voir AuthCacheService. */
    public static final String CACHE_USER_AUTH = "userAuthCache";

    /** Liaisons UO→parent — voir UOTreeCacheService. */
    public static final String CACHE_UO_ARBRE = "uoArbreCache";

    /** Anti-rafale pour le déclenchement MANUEL du contrôle d'intégrité (fixity
     *  check) — voir FixityCheckTriggerService. Une entrée par périmètre
     *  individuel ("type:{id}", "uo:{id}", ou "tout") ; sa seule PRÉSENCE
     *  signifie "en cooldown", sa valeur (l'instant du dernier déclenchement)
     *  ne sert qu'à composer un message d'erreur précis ("réessayez après
     *  HH:mm"). Le TTL Redis EST le mécanisme de cooldown lui-même — pas
     *  besoin de comparer des dates en code, l'entrée disparaît d'elle-même
     *  quand la fenêtre est passée. */
    public static final String CACHE_FIXITY_COOLDOWN = "fixityCheckCooldownCache";

    /** Anti-spam pour l'alerte "LLM indisponible" (voir OllamaService.alerterAdminLlmInvalide) —
     *  une seule entrée fixe ("llm-invalide"), présente = déjà alerté récemment. Même
     *  principe que CACHE_FIXITY_COOLDOWN : le TTL Redis est le mécanisme de cooldown
     *  lui-même. 8h, alignée sur la fréquence de RegexGenerationRetryScheduler — au
     *  pire, une alerte par cycle de reprise tant que le LLM configuré reste injoignable,
     *  jamais une par type de document en échec. */
    public static final String CACHE_LLM_INVALIDE_COOLDOWN = "llmInvalideCooldownCache";

    /** Anti-spam pour l'alerte "horodatage indisponible" (voir
     *  HorodatageService.alerterAdminHorodatageInvalide) — même principe que
     *  CACHE_LLM_INVALIDE_COOLDOWN : une seule entrée fixe, présente = déjà
     *  alerté récemment. 8h malgré la reprise HORAIRE de HorodatageRetryScheduler
     *  (bien plus fréquente que les 8h du LLM) : au pire une alerte toutes les
     *  ~8 tentatives ratées consécutives tant que le TSA configuré reste
     *  injoignable, jamais une par heure ni une par document en échec. */
    public static final String CACHE_HORODATAGE_INVALIDE_COOLDOWN = "horodatageInvalideCooldownCache";

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory)
    {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

        RedisCacheConfiguration userAuthConfig = baseConfig()
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new Jackson2JsonRedisSerializer<>(mapper, CachedUserAuth.class)))
            .entryTtl(Duration.ofMinutes(2));

        JavaType listeLiaisons = mapper.getTypeFactory()
            .constructCollectionType(List.class, UOParentIdPair.class);
        RedisCacheConfiguration uoArbreConfig = baseConfig()
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new Jackson2JsonRedisSerializer<List<UOParentIdPair>>(mapper, listeLiaisons)))
            .entryTtl(Duration.ofMinutes(30));

        RedisCacheConfiguration fixityCooldownConfig = baseConfig()
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new Jackson2JsonRedisSerializer<>(mapper, java.time.Instant.class)))
            .entryTtl(Duration.ofHours(6));

        RedisCacheConfiguration llmInvalideCooldownConfig = baseConfig()
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new Jackson2JsonRedisSerializer<>(mapper, java.time.Instant.class)))
            .entryTtl(Duration.ofHours(8));

        RedisCacheConfiguration horodatageInvalideCooldownConfig = baseConfig()
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new Jackson2JsonRedisSerializer<>(mapper, java.time.Instant.class)))
            .entryTtl(Duration.ofHours(8));

        Map<String, RedisCacheConfiguration> parCache = Map.of(
            CACHE_USER_AUTH, userAuthConfig,
            CACHE_UO_ARBRE, uoArbreConfig,
            CACHE_FIXITY_COOLDOWN, fixityCooldownConfig,
            CACHE_LLM_INVALIDE_COOLDOWN, llmInvalideCooldownConfig,
            CACHE_HORODATAGE_INVALIDE_COOLDOWN, horodatageInvalideCooldownConfig
        );

        return RedisCacheManager.builder(connectionFactory)
            .cacheDefaults(baseConfig().entryTtl(Duration.ofMinutes(10)))
            .withInitialCacheConfigurations(parCache)
            .build();
    }

    private RedisCacheConfiguration baseConfig()
    {
        return RedisCacheConfiguration.defaultCacheConfig()
            .serializeKeysWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new StringRedisSerializer()))
            .disableCachingNullValues();
    }
}
