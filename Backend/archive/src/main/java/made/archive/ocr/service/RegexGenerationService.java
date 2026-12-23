package made.archive.ocr.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.document.entite.DataType;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.MetaData;
import made.archive.document.entite.TypeDocument;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.TypeDocumentRepository;

/**
 * Génération ET correction asynchrones des regex d'extraction OCR.
 *
 *  - {@link #genererSiPremierUsage} — déclenchée au premier document d'un
 *    type (voir DocumentUploadeService), ou après une réinitialisation
 *    (TypeDocumentService.resetRegex / viderRegexAutomatiquement).
 *  - {@link #corrigerSiDivergence} — déclenchée à CHAQUE document suivant :
 *    compare ce que la regex avait suggéré à ce que l'utilisateur a
 *    finalement validé, et ne régénère QUE les champs qui divergent. Une
 *    regex qui fonctionne déjà ne coûte jamais rien (aucune divergence,
 *    aucun appel Ollama) — le système ne "paie" que là où il y a
 *    effectivement quelque chose à corriger, et s'améliore avec l'usage
 *    plutôt que de rester figé sur le tout premier document.
 *
 * Appel Ollama potentiellement long (jusqu'à ~1 minute) : le document est
 * déjà entièrement archivé et signé AVANT cet appel, un succès ou un échec
 * ici n'affecte plus jamais ce document, donc plus aucune raison de faire
 * attendre le client — voir AsyncConfig.
 *
 * Bean séparé (pas une méthode privée de DocumentUploadeService) : @Async
 * repose sur un proxy AOP, un auto-appel (this.xxx()) le contournerait
 * silencieusement et exécuterait la méthode de façon synchrone sans
 * prévenir — même piège que @Cacheable, voir UOTreeCacheService.
 *
 * VOLONTAIREMENT PAS @Transactional sur genererSiPremierUsage/corrigerSiDivergence
 * (retiré le 09/2026 — présent à l'origine) : une transaction Spring tient sa
 * connexion JDBC ouverte pendant TOUTE la durée de la méthode annotée, y compris
 * ici l'appel Ollama (jusqu'à 150-300s, voir OllamaService.TIMEOUT_SECONDS) qui ne
 * touche pourtant jamais la base. Avec plusieurs exécutions @Async concurrentes
 * (aujourd'hui limitées à celles de l'exécuteur dédié, voir AsyncConfig) contre un pool HikariCP par défaut de 10 connexions, quelques
 * imports concurrents suffisaient à épuiser le pool — bloquant alors TOUTE autre
 * requête ayant besoin de la base (y compris un simple listage de documents) le
 * temps que l'appel Ollama en cours libère enfin sa connexion. Constaté en
 * conditions réelles : les cartes de documents ne s'affichaient plus tant qu'un
 * import était en cours de traitement par Ollama, avec un rechargement de page
 * nécessaire ensuite. Sans @Transactional ici, chaque appel au repository
 * (findByIdWithMetaData, save) ouvre et referme SA PROPRE transaction courte —
 * sûr uniquement parce que findByIdWithMetaData charge déjà metaData en EAGER
 * (LEFT JOIN FETCH, voir TypeDocumentRepository) : rien à charger paresseusement
 * après le retour de la requête, donc aucune session ouverte n'est nécessaire.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RegexGenerationService
{
    private final TypeDocumentRepository typeDocumentRepository;
    private final DocumentRepository documentRepository;
    private final OllamaService ollamaService;
    private final OcrService ocrService;
    private final PlatformTransactionManager transactionManager;

    @Async("ollamaExecutor")
    public void genererSiPremierUsage(Long typeDocumentId, String extractedText,
                                       Map<String, String> fieldValues)
    {
        try
        {
            TypeDocument typeDocument = typeDocumentRepository
                .findByIdWithMetaData(typeDocumentId)
                .orElse(null);
            if (typeDocument == null)
            {
                log.warn("[Regex-Async] Type {} introuvable, génération ignorée", typeDocumentId);
                return;
            }

            // Revérifié ici (pas seulement à l'appel) : un autre document du
            // même type a pu déclencher/terminer sa propre génération entre
            // le moment où ce document a été archivé et l'exécution de cette
            // tâche asynchrone.
            if (typeDocument.hasRegexGenerated())
            {
                log.debug("[Regex-Async] Type {} : regex déjà générées entre-temps, réutilisation",
                    typeDocumentId);
                return;
            }

            List<MetaData> metaDataList = typeDocument.getMetaData();
            if (metaDataList == null || metaDataList.isEmpty())
            {
                log.debug("[Regex-Async] Aucune métadonnée définie pour le type {}", typeDocumentId);
                return;
            }

            log.info("[Regex-Async] PREMIÈRE UTILISATION du type {} → génération regex "
                + "pour {} champ(s) avec {} valeur(s) de contexte",
                typeDocumentId, metaDataList.size(), fieldValues.size());

            Map<String, String> generatedRegex = ollamaService.generateRegexForMetaData(
                metaDataList, extractedText, fieldValues);

            // Map vide = le LLM n'a JAMAIS répondu (panne d'infrastructure, ou rien
            // configuré du tout — voir OllamaService.generateRegexForMetaData), pas
            // "aucun champ n'a de motif" (ce cas-là retombe sur ".+", jamais vide).
            // Ne PAS marquer regexGenerated=true ici : retenterEchecs (toutes les
            // 8h, voir RegexGenerationRetryScheduler) doit encore voir ce type.
            if (generatedRegex.isEmpty())
            {
                log.warn("[Regex-Async] Type {} : LLM injoignable, laissé en attente pour reprise différée",
                    typeDocumentId);
                return;
            }

            typeDocument.setExtractionRegexMap(generatedRegex);
            typeDocument.setRegexGenerated(true);
            typeDocumentRepository.save(typeDocument);

            log.info("[Regex-Async] ✅ {} regex générées et stockées dans TypeDocument {}",
                generatedRegex.size(), typeDocumentId);
        }
        catch (Exception e)
        {
            // Best-effort — voir Javadoc de classe : le document concerné est
            // déjà archivé avec succès, un échec ici ne touche que les
            // FUTURES suggestions OCR de son type.
            log.warn("[Regex-Async] Génération regex (best-effort) échouée pour le type {} : {}",
                typeDocumentId, e.getMessage());
        }
    }

    /**
     * Correction ciblée après un document qui n'est PAS le premier du type —
     * voir Javadoc de classe. Ne touche qu'aux champs dont la valeur
     * confirmée par l'utilisateur diverge de ce que la regex actuelle avait
     * suggéré ; les champs déjà corrects gardent leur regex telle quelle.
     */
    @Async("ollamaExecutor")
    public void corrigerSiDivergence(Long typeDocumentId, String extractedText,
                                      Map<String, String> suggestionsOriginales,
                                      Map<String, String> valeursConfirmees)
    {
        try
        {
            TypeDocument typeDocument = typeDocumentRepository
                .findByIdWithMetaData(typeDocumentId)
                .orElse(null);
            if (typeDocument == null)
            {
                log.warn("[Regex-Correction] Type {} introuvable, correction ignorée", typeDocumentId);
                return;
            }

            // Rien à corriger tant qu'il n'y a pas encore de base — c'est le
            // rôle de genererSiPremierUsage, pas le nôtre.
            if (!typeDocument.hasRegexGenerated())
            {
                return;
            }

            List<MetaData> metaDataList = typeDocument.getMetaData();
            if (metaDataList == null || metaDataList.isEmpty())
            {
                return;
            }

            Map<String, String> suggestions = suggestionsOriginales != null ? suggestionsOriginales : Map.of();
            Map<String, String> confirmees  = valeursConfirmees    != null ? valeursConfirmees    : Map.of();

            List<MetaData> aCorriger = metaDataList.stream()
                .filter(m -> divergent(suggestions.get(m.getNom()), confirmees.get(m.getNom())))
                .toList();

            if (aCorriger.isEmpty())
            {
                log.debug("[Regex-Correction] Type {} : aucune divergence détectée, regex conservées",
                    typeDocumentId);
                return;
            }

            log.info("[Regex-Correction] Type {} : {} champ(s) divergent(s) ({}) — régénération ciblée",
                typeDocumentId, aCorriger.size(),
                aCorriger.stream().map(MetaData::getNom).collect(Collectors.joining(", ")));

            // Les regex actuelles des champs à corriger sont transmises au modèle comme
            // tentatives déjà en échec (voir OllamaService.buildBatchPrompt) — plus
            // informatif qu'un simple "retente à l'aveugle" ignorant qu'un premier
            // essai a déjà été fait et a raté sur CE document.
            Map<String, String> regexActuellesMap = typeDocument.getExtractionRegexMap();
            Map<String, String> regexesEnEchec = aCorriger.stream()
                .map(MetaData::getNom)
                .filter(regexActuellesMap::containsKey)
                .collect(Collectors.toMap(nom -> nom, regexActuellesMap::get));

            Map<String, String> regexCorrigees = ollamaService.generateRegexForMetaData(
                aCorriger, extractedText, confirmees, regexesEnEchec);

            // Ne remplace QUE les clés corrigées — les regex des champs qui
            // fonctionnaient déjà ne sont jamais touchées.
            Map<String, String> regexMap = new LinkedHashMap<>(typeDocument.getExtractionRegexMap());
            regexMap.putAll(regexCorrigees);
            typeDocument.setExtractionRegexMap(regexMap);
            typeDocumentRepository.save(typeDocument);

            log.info("[Regex-Correction] ✅ {} regex corrigée(s) pour le type {}",
                regexCorrigees.size(), typeDocumentId);
        }
        catch (Exception e)
        {
            // Best-effort — même raisonnement que genererSiPremierUsage : le
            // document concerné est déjà archivé, un échec ici n'affecte que
            // les FUTURES suggestions OCR de son type.
            log.warn("[Regex-Correction] Correction (best-effort) échouée pour le type {} : {}",
                typeDocumentId, e.getMessage());
        }
    }

    /**
     * true si la valeur confirmée par l'utilisateur diverge de ce que la
     * regex avait suggéré — comparaison normalisée (espaces/casse), comme
     * OllamaService.matchesKnownValue. Une valeur confirmée vide n'est
     * jamais un signal exploitable (rien à comparer), donc jamais divergente.
     */
    private boolean divergent(String suggestion, String valeurConfirmee)
    {
        if (valeurConfirmee == null || valeurConfirmee.isBlank())
        {
            return false;
        }
        if (suggestion == null || suggestion.isBlank())
        {
            return true;
        }
        return !normalize(suggestion).equals(normalize(valeurConfirmee));
    }

    private String normalize(String s)
    {
        return s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /**
     * Reprise différée — voir RegexGenerationRetryScheduler (toutes les 8h,
     * best-effort, ne bloque jamais rien). Couvre le cas où genererSiPremierUsage
     * a échoué (LLM injoignable au moment de l'upload, pas encore configuré du
     * tout...) : sans ce filet, un type resterait sans regex pour toujours tant
     * qu'aucun NOUVEAU document du même type n'est uploadé.
     *
     * Contrairement à genererSiPremierUsage (déclenchée à l'upload, avec le
     * texte OCR encore disponible en mémoire), le texte OCR d'origine n'existe
     * plus ici — OcrSessionCache expire après 30 minutes. On relit un document
     * déjà archivé du type et on relance l'OCR dessus via
     * OcrService.relireTexte (PHASE 2, prévue pour exactement ce genre de
     * retraitement a posteriori) ; les valeurs de champs confirmées, elles,
     * restent disponibles telles quelles (Document.data).
     *
     * Chaque type est traité indépendamment ; l'échec de l'un n'empêche jamais
     * les suivants. Potentiellement long si plusieurs types sont en attente
     * (jusqu'à ollama.timeout-seconds par type) — sans risque de
     * chevauchement avec le prochain cycle vu l'intervalle de 8h.
     */
    public void retenterEchecs()
    {
        // Un type système (ex. procès-verbal d'élimination) est rempli par l'application, jamais par OCR : pas de regex.
        List<TypeDocument> aReessayer = typeDocumentRepository.findByRegexGeneratedFalse().stream()
            .filter(t -> !t.isSysteme())
            .toList();
        if (aReessayer.isEmpty())
        {
            return;
        }

        log.info("[Regex-Retry] {} type(s) sans regex à retenter", aReessayer.size());
        int reussis = 0;
        for (TypeDocument type : aReessayer)
        {
            try
            {
                if (retenterUnType(type.getId()))
                {
                    reussis++;
                }
            }
            catch (Exception e)
            {
                log.warn("[Regex-Retry] Échec de la reprise pour le type {} : {}",
                    type.getId(), e.getMessage());
            }
        }
        log.info("[Regex-Retry] Reprise différée terminée : {}/{} type(s) résolu(s)",
            reussis, aReessayer.size());
    }

    private boolean retenterUnType(Long typeDocumentId)
    {
        TypeDocument typeDocument = typeDocumentRepository.findByIdWithMetaData(typeDocumentId).orElse(null);
        if (typeDocument == null || typeDocument.hasRegexGenerated() || typeDocument.isSysteme())
        {
            // Résolu (ou supprimé) entre-temps — même revérification que
            // genererSiPremierUsage, voir sa Javadoc.
            return false;
        }

        List<MetaData> metaDataList = typeDocument.getMetaData();
        if (metaDataList == null || metaDataList.isEmpty())
        {
            return false;
        }

        ContexteExtraction contexte = lireContexte(typeDocumentId, null);
        if (contexte == null)
        {
            log.debug("[Regex-Retry] Type {} : aucun document exploitable pour l'instant", typeDocumentId);
            return false;
        }

        boolean genere = genererEtEnregistrer(typeDocument, metaDataList, contexte);
        if (!genere)
        {
            log.debug("[Regex-Retry] Type {} : LLM toujours injoignable", typeDocumentId);
        }
        return genere;
    }

    /**
     * Un document vient d'être RECLASSÉ dans ce type : si c'est le premier à l'utiliser (le type n'a encore aucune
     * regex), on les génère tout de suite à partir de CE document — son texte relu par OCR et les valeurs de
     * métadonnées confirmées lors du reclassement — au lieu d'attendre la reprise différée (toutes les 8 h).
     * À appeler APRÈS validation de la transaction du reclassement. Best-effort comme le reste : le reclassement
     * est déjà acquis ; en cas d'échec (LLM injoignable...), la reprise différée prend le relais.
     */
    @Async("ollamaExecutor")
    public void genererApresReclassement(Long typeDocumentId, UUID documentId)
    {
        try
        {
            TypeDocument typeDocument = typeDocumentRepository.findByIdWithMetaData(typeDocumentId).orElse(null);
            if (typeDocument == null || typeDocument.hasRegexGenerated() || typeDocument.isSysteme())
            {
                return;
            }
            List<MetaData> metaDataList = typeDocument.getMetaData();
            if (metaDataList == null || metaDataList.isEmpty())
            {
                return;
            }

            ContexteExtraction contexte = lireContexte(typeDocumentId, documentId);
            if (contexte == null)
            {
                log.warn("[Regex-Async] Type {} : texte du document reclassé {} indisponible, reprise différée", typeDocumentId, documentId);
                return;
            }

            log.info("[Regex-Async] Premier document reclassé dans le type {} → génération des regex", typeDocumentId);
            if (!genererEtEnregistrer(typeDocument, metaDataList, contexte))
            {
                log.warn("[Regex-Async] Type {} : LLM injoignable, laissé en attente pour reprise différée", typeDocumentId);
            }
        }
        catch (Exception e)
        {
            log.warn("[Regex-Async] Génération après reclassement (best-effort) échouée pour le type {} : {}",
                typeDocumentId, e.getMessage());
        }
    }

    /** Texte OCR d'un document et valeurs de métadonnées qui lui sont attachées. */
    private record ContexteExtraction(String texte, Map<String, String> valeurs) {}

    /**
     * Relit un document déjà archivé (celui demandé, sinon le premier exploitable du type) : ré-OCR de son fichier
     * et valeurs de champs confirmées. Dans une transaction COURTE : Document.data est une collection paresseuse,
     * illisible hors session (le service n'est volontairement pas @Transactional, voir Javadoc de classe — l'appel
     * au LLM, lui, se fait hors transaction).
     */
    private ContexteExtraction lireContexte(Long typeDocumentId, UUID documentId)
    {
        return new TransactionTemplate(transactionManager).execute(status ->
        {
            Document document = documentId != null
                ? documentRepository.findById(documentId).orElse(null)
                : documentRepository.findByTypeDocument_Id(typeDocumentId).stream()
                    .filter(d -> d.getStatus() != DocumentStatus.DELETED && d.getStatus() != DocumentStatus.CORBEILLE)
                    .findFirst().orElse(null);
            if (document == null || document.getTypeDocument() == null
                || !typeDocumentId.equals(document.getTypeDocument().getId()))
            {
                return null;
            }

            String texte = ocrService.relireTexte(document);
            if (texte == null || texte.isBlank())
            {
                log.warn("[Regex] Type {} : ré-OCR du document {} vide ou en échec", typeDocumentId, document.getId());
                return null;
            }

            Map<String, String> valeurs = document.getData() == null ? Map.of()
                : document.getData().stream()
                    .filter(d -> d.getMetaData() != null && d.getValeur() != null && !d.getValeur().isBlank())
                    .collect(Collectors.toMap(d -> d.getMetaData().getNom(), DataType::getValeur, (a, b) -> a));
            return new ContexteExtraction(texte, valeurs);
        });
    }

    /** Appelle le LLM puis enregistre les regex ; false = LLM injoignable (le type reste en attente de reprise). */
    private boolean genererEtEnregistrer(TypeDocument typeDocument, List<MetaData> metaDataList, ContexteExtraction contexte)
    {
        Map<String, String> generatedRegex = ollamaService.generateRegexForMetaData(
            metaDataList, contexte.texte(), contexte.valeurs());

        // Toujours vide = LLM injoignable — voir OllamaService.generateRegexForMetaData
        // et genererSiPremierUsage ci-dessus : regexGenerated reste false, le type sera repris au prochain cycle.
        if (generatedRegex.isEmpty())
        {
            return false;
        }

        typeDocument.setExtractionRegexMap(generatedRegex);
        typeDocument.setRegexGenerated(true);
        typeDocumentRepository.save(typeDocument);

        log.info("[Regex] ✅ {} regex générées et stockées pour le type {}", generatedRegex.size(), typeDocument.getId());
        return true;
    }
}
