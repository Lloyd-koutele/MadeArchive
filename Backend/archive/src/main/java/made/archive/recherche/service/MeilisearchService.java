package made.archive.recherche.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.recherche.config.MeilisearchProperties;
import made.archive.recherche.dto.MeilisearchDocumentDto;
import made.archive.document.entite.DataType;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.util.DocumentVersionLabels;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.Objects;
import com.meilisearch.sdk.Client;
import com.meilisearch.sdk.Index;
import com.meilisearch.sdk.model.TaskInfo;

@Slf4j
@Service
@RequiredArgsConstructor
public class MeilisearchService
{
    private final MeilisearchProperties meilisearchProperties;
    private final WebClient.Builder webClientBuilder;
    private final ObjectMapper objectMapper;
    private final Client meiliClient;

    private static final String INDEX_NAME = "documents";

    @PostConstruct
    public void init()
    {
        try
        {
            fetchAndStoreSearchKey();
            if (!indexExists())
            {
                createIndex();
            }
            log.info("[Meilisearch] Index '{}' prêt", INDEX_NAME);
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec initialisation : {}", e.getMessage());
        }
    }

    private void fetchAndStoreSearchKey()
    {
        try
        {
            String response = buildAdminClient().get()
                .uri("/keys")
                .retrieve()
                .bodyToMono(String.class)
                .block();

            Map<String, Object> json = objectMapper.readValue(
                response, new TypeReference<Map<String, Object>>(){});

            List<Map<String, Object>> results = objectMapper.convertValue(
                json.get("results"),
                new TypeReference<List<Map<String, Object>>>(){});

            String searchKey = results.stream()
                .filter(k -> "Default Search API Key".equals(k.get("name")))
                .map(k -> (String) k.get("key"))
                .findFirst()
                .orElseThrow(() -> new RuntimeException(
                    "Default Search API Key introuvable"));

            meilisearchProperties.setSearchKey(searchKey);
            log.info("[Meilisearch] Search API Key récupérée automatiquement");
        }
        catch (Exception e)
        {
            log.warn("[Meilisearch] Impossible de récupérer la Search Key : {}",
                     e.getMessage());
        }
    }

    public void indexDocument(Document document, String extractedText, List<DataType> metaData)
    {
        try
        {
            List<String> metaDataValues = metaData == null
                ? List.of()
                : metaData.stream()
                    .map(DataType::getValeur)
                    .filter(Objects::nonNull)
                    .filter(v -> !v.isBlank())
                    .toList();

            MeilisearchDocumentDto dto = MeilisearchDocumentDto.builder()
                .id(document.getId().toString())
                .titre(document.getTitre())
                .typeDocument(document.getTypeDocument().getNom())
                .typeDocumentId(document.getTypeDocument().getId())
                .extractedText(extractedText)
                .status(document.getStatus().name())
                .access(document.getAccess().name())
                .retentionUntil(document.getRetentionUntil())
                .uploadedBy(document.getUploadedBy().getId().toString())
                .groupeId(document.getGroupe() != null
                    ? document.getGroupe().getId().toString() : null)
                .metaDataValues(metaDataValues)
                .versionLabel(DocumentVersionLabels.compute(document))
                .build();

            String json = objectMapper.writeValueAsString(List.of(dto));

            buildAdminClient().post()
                .uri("/indexes/" + INDEX_NAME + "/documents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json)
                .retrieve()
                .bodyToMono(String.class)
                .block();

            log.info("[Meilisearch] Document indexé : {}", document.getId());
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec indexation document {} : {}",
                      document.getId(), e.getMessage());
        }
    }

    public void updateDocumentStatus(Document document)
    {
        try
        {
            List<Map<String, String>> update = List.of(Map.of(
                "id", document.getId().toString(),
                "status", document.getStatus().name()
            ));

            buildAdminClient().put()
                .uri("/indexes/" + INDEX_NAME + "/documents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(objectMapper.writeValueAsString(update))
                .retrieve()
                .bodyToMono(String.class)
                .block();

            log.info("[Meilisearch] Statut mis à jour : {} → {}",
                     document.getId(), document.getStatus());
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec mise à jour statut {} : {}",
                      document.getId(), e.getMessage());
        }
    }

    /**
     * Met à jour SEULEMENT access/groupeId dans l'index — pas indexDocument
     * (qui exigerait de retélécharger/déchiffrer le texte OCR depuis le
     * stockage pour reconstruire un document complet, coûteux pour un simple
     * changement de confidentialité). PUT (pas POST comme indexDocument) :
     * Meilisearch fusionne les champs fournis dans le document existant au
     * lieu de le remplacer entièrement — mêmes convention et endpoint que
     * updateDocumentStatus ci-dessus. groupeId explicitement à null (jamais
     * omis) quand le document redevient PUBLIC : un champ omis reste
     * inchangé côté Meilisearch, il faut l'envoyer explicitement pour
     * effacer l'ancienne valeur.
     *
     * Sécurité : access/groupeId sont les attributs filtrables qui bornent
     * qui voit ce document dans les résultats de recherche (voir
     * indexDocument et la config filterable-attributes) — laisser l'index
     * périmé après un changement de confidentialité exposerait (ou
     * masquerait à tort) ce document en recherche jusqu'au prochain
     * réindexage complet, contrairement à un simple champ métier en retard.
     */
    public void updateDocumentAccess(Document document)
    {
        try
        {
            java.util.Map<String, Object> update = new java.util.HashMap<>();
            update.put("id", document.getId().toString());
            update.put("access", document.getAccess().name());
            update.put("groupeId", document.getGroupe() != null
                ? document.getGroupe().getId().toString() : null);

            buildAdminClient().put()
                .uri("/indexes/" + INDEX_NAME + "/documents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(objectMapper.writeValueAsString(List.of(update)))
                .retrieve()
                .bodyToMono(String.class)
                .block();

            log.info("[Meilisearch] Accès mis à jour : {} → {}",
                     document.getId(), document.getAccess());
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec mise à jour accès {} : {}",
                      document.getId(), e.getMessage());
        }
    }

    /**
     * Met à jour SEULEMENT le classement d'un document dans l'index (type, échéance, valeurs de métadonnées)
     * après un reclassement — même mécanique PUT-fusion que updateDocumentAccess : pas de réindexage
     * complet (qui exigerait de relire le texte OCR chiffré). Best-effort : un échec est logué, la base
     * reste la source de vérité.
     */
    public void updateDocumentClassement(Document document, List<String> metaDataValues)
    {
        try
        {
            java.util.Map<String, Object> update = new java.util.HashMap<>();
            update.put("id", document.getId().toString());
            update.put("typeDocument", document.getTypeDocument().getNom());
            update.put("typeDocumentId", document.getTypeDocument().getId());
            update.put("retentionUntil", document.getRetentionUntil() != null
                ? document.getRetentionUntil().toString() : null);
            update.put("metaDataValues", metaDataValues);

            buildAdminClient().put()
                .uri("/indexes/" + INDEX_NAME + "/documents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(objectMapper.writeValueAsString(List.of(update)))
                .retrieve()
                .bodyToMono(String.class)
                .block();

            log.info("[Meilisearch] Classement mis à jour : {} → {}", document.getId(),
                document.getTypeDocument().getNom());
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec mise à jour classement {} : {}", document.getId(), e.getMessage());
        }
    }

    /** Taille maximale d'un lot de mises à jour partielles envoyé à Meilisearch. */
    private static final int TAILLE_LOT_MISE_A_JOUR = 500;

    /**
     * Resynchronise dans l'index TOUS les champs d'un document qui ne dépendent que de la base (titre, type,
     * statut, confidentialité, groupe, échéance de rétention, libellé de version) — et, si fournies, ses
     * valeurs de métadonnées. C'est le point d'entrée unique à appeler après n'importe quelle modification
     * d'un document : un champ non touché est simplement réécrit avec sa valeur courante, donc il n'y a plus
     * à choisir "quelle" mise à jour partielle appeler (voir updateDocumentStatus / updateDocumentAccess /
     * updateDocumentClassement, qui ne couvrent chacune qu'une partie des champs).
     *
     * Le texte OCR n'est jamais renvoyé : il ne change pas lors d'une modification (PUT fusionne les champs
     * fournis dans le document déjà indexé). Les documents CORRUPTED / MISSING / DELETED ne sont jamais envoyés : ils
     * ont été retirés de l'index (voir FixityCheckService, DocumentRetentionService) et un PUT partiel les y
     * recréerait comme une entrée fantôme réduite à quelques champs.
     *
     * L'envoi n'a lieu qu'APRÈS le commit de la transaction en cours (s'il y en a une) : l'index n'est jamais
     * modifié par une transaction finalement annulée. Les valeurs sont figées ICI, pendant que la session
     * Hibernate est encore ouverte — l'envoi différé ne touche plus à aucune relation LAZY. Best-effort : un
     * échec est logué, la base reste la source de vérité.
     *
     * @param metaDataValues valeurs de métadonnées à jour, ou null pour ne pas toucher à celles de l'index
     */
    public void synchroniserDocument(Document document, List<String> metaDataValues)
    {
        if (document == null || document.getId() == null
            || document.getStatus() == DocumentStatus.DELETED || document.getStatus().estIndisponible())
        {
            return;
        }

        Map<String, Object> miseAJour = new HashMap<>();
        miseAJour.put("id", document.getId().toString());
        miseAJour.put("titre", document.getTitre());
        miseAJour.put("typeDocument", document.getTypeDocument().getNom());
        miseAJour.put("typeDocumentId", document.getTypeDocument().getId());
        miseAJour.put("status", document.getStatus().name());
        miseAJour.put("access", document.getAccess().name());
        // Explicitement null (jamais omis) : un champ omis resterait inchangé côté Meilisearch.
        miseAJour.put("groupeId", document.getGroupe() != null ? document.getGroupe().getId().toString() : null);
        miseAJour.put("retentionUntil", document.getRetentionUntil() != null
            ? document.getRetentionUntil().toString() : null);
        miseAJour.put("versionLabel", DocumentVersionLabels.compute(document));
        if (metaDataValues != null)
        {
            miseAJour.put("metaDataValues", List.copyOf(metaDataValues));
        }

        appliquerApresCommit(List.of(miseAJour), "document " + document.getId());
    }

    /**
     * Répercute le renommage d'un type de document sur tous ses documents indexés : le nom du type est
     * recherchable en texte libre (voir indexDocument), il serait sinon périmé pour chacun d'eux. Même
     * mécanique que synchroniserDocument (envoi après commit, par lots, best-effort).
     *
     * @param idsDocuments documents du type à mettre à jour (hors DELETED / CORRUPTED / MISSING, absents de l'index)
     */
    public void mettreAJourTypeDocument(Long typeDocumentId, String nomType, Collection<UUID> idsDocuments)
    {
        if (idsDocuments == null || idsDocuments.isEmpty())
        {
            return;
        }

        List<Map<String, Object>> miseAJour = new ArrayList<>(idsDocuments.size());
        for (UUID id : idsDocuments)
        {
            Map<String, Object> m = new HashMap<>();
            m.put("id", id.toString());
            m.put("typeDocument", nomType);
            m.put("typeDocumentId", typeDocumentId);
            miseAJour.add(m);
        }

        appliquerApresCommit(miseAJour, idsDocuments.size() + " document(s) du type " + typeDocumentId);
    }

    private void appliquerApresCommit(List<Map<String, Object>> miseAJour, String contexte)
    {
        if (TransactionSynchronizationManager.isSynchronizationActive())
        {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
            {
                @Override
                public void afterCommit()
                {
                    envoyerMisesAJour(miseAJour, contexte);
                }
            });
        }
        else
        {
            envoyerMisesAJour(miseAJour, contexte);
        }
    }

    private void envoyerMisesAJour(List<Map<String, Object>> miseAJour, String contexte)
    {
        for (int debut = 0; debut < miseAJour.size(); debut += TAILLE_LOT_MISE_A_JOUR)
        {
            List<Map<String, Object>> lot = miseAJour.subList(
                debut, Math.min(debut + TAILLE_LOT_MISE_A_JOUR, miseAJour.size()));
            try
            {
                buildAdminClient().put()
                    .uri("/indexes/" + INDEX_NAME + "/documents")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(objectMapper.writeValueAsString(lot))
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
            }
            catch (Exception e)
            {
                log.error("[Meilisearch] Échec resynchronisation ({}) : {}", contexte, e.getMessage());
                return;
            }
        }
        log.info("[Meilisearch] Resynchronisé : {}", contexte);
    }

    public void deleteDocument(String documentId)
    {
        try
        {
            Index index = meiliClient.index(INDEX_NAME);
            index.deleteDocument(documentId);
            log.info("[Meilisearch] Document supprimé de l'index : {}", documentId);
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec suppression index {} : {}",
                      documentId, e.getMessage());
            throw new RuntimeException("Erreur lors de la suppression du document Meilisearch : " + documentId, e);
        }
    }

    public void deleteDocuments(List<String> ids)
    {
        if (ids == null || ids.isEmpty())
        {
            return;
        }

        try
        {
            Index index = meiliClient.index(INDEX_NAME);
            TaskInfo task = index.deleteDocuments(ids);
            
            log.info("[Meilisearch] Batch delete envoyé pour {} documents. Task UID: {}", 
                     ids.size(), task.getTaskUid());
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Échec de la suppression par lot pour les IDs: {}", ids, e);
            throw new RuntimeException("Impossible de supprimer le lot de documents dans Meilisearch", e);
        }
    }

    /**
     * Tous les IDs actuellement indexés dans Meilisearch — comparé à
     * DocumentRepository.findAllIdsNonSupprimes() par
     * DocumentRetentionService.resynchroniserMeilisearch() pour repérer les
     * entrées fantômes (indexées mais absentes/supprimées en base).
     */
    public List<String> listerTousLesIdsIndexes()
    {
        List<String> ids = new java.util.ArrayList<>();
        int offset = 0;
        final int limite = 1000;

        while (true)
        {
            String reponse = buildAdminClient().get()
                .uri("/indexes/" + INDEX_NAME + "/documents?limit=" + limite
                    + "&offset=" + offset + "&fields=id")
                .retrieve()
                .bodyToMono(String.class)
                .block();

            java.util.Map<String, Object> page;
            try
            {
                page = objectMapper.readValue(reponse, new TypeReference<>() {});
            }
            catch (Exception e)
            {
                log.error("[Meilisearch] Réponse illisible lors du listage des IDs : {}", e.getMessage());
                break;
            }

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> resultats = (List<Map<String, Object>>) page.get("results");
            if (resultats == null || resultats.isEmpty())
            {
                break;
            }

            resultats.forEach(doc -> ids.add(String.valueOf(doc.get("id"))));

            if (resultats.size() < limite)
            {
                break;
            }
            offset += limite;
        }

        return ids;
    }

    private boolean indexExists()
    {
        try
        {
            buildAdminClient().get()
                .uri("/indexes/" + INDEX_NAME)
                .retrieve()
                .bodyToMono(String.class)
                .block();
            return true;
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private void createIndex()
    {
        try
        {
            Map<String, String> body = Map.of(
                "uid", INDEX_NAME,
                "primaryKey", "id"
            );

            buildAdminClient().post()
                .uri("/indexes")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(objectMapper.writeValueAsString(body))
                .retrieve()
                .bodyToMono(String.class)
                .block();

            // Attendre que l'index soit prêt avant de configurer
            Thread.sleep(500);

            List<String> filterableAttributes = List.of(
                "typeDocument", "typeDocumentId", "status",
                "access", "uploadedBy", "groupeId"
            );

            buildAdminClient().put()
                .uri("/indexes/" + INDEX_NAME + "/settings/filterable-attributes")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(objectMapper.writeValueAsString(filterableAttributes))
                .retrieve()
                .bodyToMono(String.class)
                .block();

            log.info("[Meilisearch] Index '{}' créé", INDEX_NAME);
        }
        catch (Exception e)
        {
            log.error("[Meilisearch] Erreur création index : {}", e.getMessage());
        }
    }

    private WebClient buildAdminClient()
    {
        return webClientBuilder
            .baseUrl(meilisearchProperties.getHost())
            .defaultHeader("Authorization",
                "Bearer " + meilisearchProperties.getApiKey())
            .build();
    }
}