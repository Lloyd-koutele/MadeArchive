package made.archive.export.service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.export.config.DocumentExportProperties;
import made.archive.document.dto.DocumentExportRow;
import made.archive.document.entite.DocumentStatus;
import made.archive.export.entite.ExportJob;
import made.archive.export.entite.ExportJobStatus;
import made.archive.notification.entite.NotificationType;
import made.archive.document.repository.DataTypeRepository;
import made.archive.document.repository.DocumentRepository;
import made.archive.export.repository.ExportJobRepository;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.notification.service.NotificationService;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.stockage.service.StorageService;

import made.archive.integrite.service.HashService;
/**
 * Génération effective du ZIP d'export — @Async, dans un bean SÉPARÉ de
 * DocumentExportService (même raison que HorodatageService/
 * RegexGenerationService : un appel this.xxx() depuis DocumentExportService
 * contournerait silencieusement le proxy @Async de Spring).
 *
 * Export "preuve" : à côté de chaque PDF/A, le ZIP contient le jeton d'horodatage
 * RFC 3161 (<nom>.tsr — jeton DER brut, vérifiable avec "openssl ts -verify
 * -token_in") et la signature PKI (<nom>.sig, texte tel que stocké) quand ils
 * existent ; manifest.csv porte les empreintes SHA-256 (PDF/A et original), le
 * format, l'échéance et la durée de conservation, le sort final, la date
 * d'horodatage et les métadonnées extraites (JSON). Un bordereau SEDA viendra
 * en complément, jamais à la place.
 *
 * Reçoit un jobId déjà créé, avec sa liste de documents déjà RÉSOLUE (voir
 * ExportJob.documentIdsJson) — aucune décision d'autorisation n'est reprise
 * ici, uniquement lecture/déchiffrement/empaquetage.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentExportGenerationService
{
    private final ExportJobRepository               exportJobRepository;
    private final DocumentRepository                documentRepository;
    private final StorageService                    storageService;
    private final DocumentEncryptionService         documentEncryptionService;
    private final NotificationService               notificationService;
    private final DocumentExportProperties          properties;
    private final UniteOrganisationnelleService     uniteOrganisationnelleService;
    private final DataTypeRepository                dataTypeRepository;
    private final SedaExportGenerationService       sedaExportGenerationService;
    private final made.archive.classement.repository.DossierRepository dossierRepository;
    private final made.archive.classement.repository.PhysicalLocationRepository physicalLocationRepository;
    private final made.archive.classement.repository.PlanClassementNoeudRepository planClassementNoeudRepository;
    private final HashService                       hashService;
    private final ObjectMapper                      objectMapper;

    private static final DateTimeFormatter FORMAT_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /**
     * PAS de @Transactional englobant toute la méthode ici — deux raisons,
     * les deux constatées en conditions réelles :
     *   - Chaque appel exportJobRepository.save(job) DOIT rester sa propre
     *     petite transaction (comportement Spring Data par défaut), commitée
     *     immédiatement, pour que documentsTraites avance réellement aux
     *     yeux d'un client qui sonde getStatut() PENDANT la génération —
     *     un seul @Transactional autour de toute la méthode aurait retardé
     *     tous ces commits jusqu'à la toute fin, rendant le suivi de
     *     progression inutile.
     *   - Cette même méthode envoie une notification (notifierService, une
     *     écriture) à la fin : @Transactional(readOnly = true), essayé un
     *     temps pour l'unique raison ci-dessous, faisait échouer cet INSERT
     *     ("cannot execute INSERT in a read-only transaction").
     *
     * Un problème séparé, plus profond, s'est posé en résolvant le premier :
     * charger l'entité Document complète (JOIN FETCH y compris) matérialise
     * AUSSI horodatageToken, inutile ici. Historiquement motivé par le
     * mapping Postgres de ce champ en Large Object (@Lob sur byte[], voir
     * Document.horodatageToken) : Postgres exigeait alors une transaction
     * explicite pour le streamer ("Large Objects may not be used in
     * auto-commit mode"), qu'un traitement @Async sans transaction n'a pas.
     * horodatageToken est désormais en bytea, donc cette contrainte précise
     * n'existe plus, mais la projection reste volontairement étroite :
     * findAllByIdPourExport ne charge que les colonnes réellement
     * nécessaires (voir DocumentExportRow).
     */
    @Async
    public void genererExportAsync(UUID jobId)
    {
        ExportJob job = exportJobRepository.findById(jobId).orElse(null);
        if (job == null)
        {
            log.warn("[Export] Job {} introuvable au démarrage de la génération", jobId);
            return;
        }

        job.setStatut(ExportJobStatus.EN_COURS);
        exportJobRepository.save(job);

        List<DocumentExportRow> documents = documentRepository.findAllByIdPourExport(job.getDocumentIds());

        // Métadonnées extraites, en UNE requête pour tout le lot (pas une par document).
        Map<UUID, Map<String, String>> metadonneesParDoc = chargerMetadonnees(job.getDocumentIds());

        // Chemins complets des UO (id -> "Ucad/Faculté Sciences/Département
        // Info") pour que l'arborescence du ZIP reflète la vraie hiérarchie
        // organisationnelle plutôt qu'un dossier par nom d'UO isolé (deux UO
        // homonymes dans des branches différentes ne se marchaient plus dessus).
        // Tronqués à job.getRacineTroncatureId() si le demandeur était ADMIN_UO
        // (résolu une fois à lancerExport(), voir sa Javadoc) : le ZIP ne doit
        // jamais révéler le nom d'une UO parente au-dessus de son périmètre
        // administré, même règle que partout ailleurs pour un ADMIN_UO.
        Map<Long, String> cheminsUO =
            uniteOrganisationnelleService.chargerCheminsPourExport(job.getRacineTroncatureId());

        // Évite qu'un titre dupliqué dans la même UO/type/dossier n'écrase
        // silencieusement le fichier précédent dans le ZIP.
        Set<String> cheminsUtilises = new HashSet<>();
        List<ManifestCsv.Ligne> lignesManifest = new ArrayList<>();

        try
        {
            Path dir = Path.of(properties.getTempDir());
            Files.createDirectories(dir);
            Path zipPath = dir.resolve(jobId + ".zip");

            int traites = 0;
            int echecs  = 0;

            // Lignée des dossiers réels de chaque document + collisions unité/dossier (voir CheminsExport).
            Map<Long, List<String>> chainesDossiers = chargerChainesDossiers(documents);
            Map<Long, List<String>> chainesActivites = chargerChainesActivites(documents);
            Map<UUID, List<String>> chainesEmplacements = chargerChainesEmplacements(documents);
            CheminsExport chemins = new CheminsExport();
            for (DocumentExportRow d : documents)
            {
                chemins.enregistrer(
                    d.uoId() != null ? cheminsUO.getOrDefault(d.uoId(), d.uoNom()) : null,
                    chaineDe(d, chainesDossiers), d.typeDocumentNom());
            }

            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath)))
            {
                if (job.getFormat() == made.archive.export.entite.ExportFormat.SEDA)
                {
                    SedaExportGenerationService.Resultat sip = sedaExportGenerationService.ecrireSip(
                        job, documents, metadonneesParDoc, cheminsUO, zos);
                    traites = sip.traites();
                    echecs  = sip.echecs();
                }
                else
                {
                for (DocumentExportRow doc : documents)
                {
                    // Calculés AVANT le try : même un document qui échoue figure dans le manifeste.
                    String cheminUO = doc.uoId() != null
                        ? cheminsUO.getOrDefault(doc.uoId(), doc.uoNom())
                        : null;
                    List<String> chaineDossier = chaineDe(doc, chainesDossiers);
                    String dossierLisible = CheminsExport.cheminLisible(chaineDossier);
                    String activite = String.join(" / ", chainesActivites.getOrDefault(doc.planClassementNoeudId(), List.of()));
                    String emplacement = String.join(" / ", chainesEmplacements.getOrDefault(doc.physicalLocationId(), List.of()));
                    String metadonneesJson = serialiserMetadonnees(metadonneesParDoc.get(doc.id()));

                    try
                    {
                        byte[] chiffre;
                        try (InputStream in = storageService.download(doc.storageKey()))
                        {
                            chiffre = in.readAllBytes();
                        }
                        byte[] clair = documentEncryptionService.decrypt(chiffre);

                        String cheminEntree = dedupliquer(chemins.cheminDocument(
                            cheminUO, chaineDossier, doc.typeDocumentNom(), doc.status() == DocumentStatus.CORBEILLE,
                            doc.titre(), doc.id().toString()), cheminsUtilises);

                        zos.putNextEntry(new ZipEntry(cheminEntree));
                        zos.write(clair);
                        zos.closeEntry();
                        traites++;

                        // Empreinte des octets RÉELLEMENT écrits, comparée à celle archivée : le manifeste dit la vérité
                        // sur le fichier exporté (ex. un fichier corrompu après son archivage est signalé « ECART »).
                        String sha256Exporte = hashService.calculateFromBytes(clair);
                        String integrite = ManifestCsv.integrite(doc.pdfaSha256(), sha256Exporte);
                        if (ManifestCsv.INTEGRITE_ECART.equals(integrite))
                        {
                            log.warn("[Export] Document {} : l'empreinte du fichier exporté diffère de celle archivée (job {})",
                                doc.id(), jobId);
                        }

                        // Preuves à côté du PDF/A (même nom, extension différente) :
                        // jeton RFC 3161 et signature PKI — absents si le document n'en
                        // a pas (horodatage en échec/repris plus tard) : jamais de
                        // fichier vide, le manifeste dit explicitement "absent".
                        String base = cheminEntree.replaceAll("(?i)\\.pdf$", "");
                        if (doc.horodatageToken() != null && doc.horodatageToken().length > 0)
                        {
                            zos.putNextEntry(new ZipEntry(base + ".tsr"));
                            zos.write(doc.horodatageToken());
                            zos.closeEntry();
                        }
                        if (doc.pkiSignature() != null && !doc.pkiSignature().isBlank())
                        {
                            zos.putNextEntry(new ZipEntry(base + ".sig"));
                            zos.write(doc.pkiSignature().getBytes(StandardCharsets.UTF_8));
                            zos.closeEntry();
                        }

                        lignesManifest.add(new ManifestCsv.Ligne(doc, cheminUO, dossierLisible, activite, emplacement,
                            cheminEntree, sha256Exporte, integrite, metadonneesJson));
                    }
                    catch (Exception e)
                    {
                        echecs++;
                        log.warn("[Export] Échec export document {} (job {}) : {}",
                            doc.id(), jobId, e.getMessage());
                        lignesManifest.add(new ManifestCsv.Ligne(doc, cheminUO, dossierLisible, activite, emplacement,
                            "", "", ManifestCsv.INTEGRITE_NON_EXPORTE, metadonneesJson));
                    }

                    job.setDocumentsTraites(traites);
                    job.setDocumentsEnEchec(echecs);
                    exportJobRepository.save(job);
                }

                // Manifeste en dernier — une fois tous les chemins définitifs
                // (dédupliqués) connus. Sert à retrouver un document précis
                // sans reparcourir l'arborescence à la main, notamment utile
                // pour une migration vers un autre système d'archivage.
                zos.putNextEntry(new ZipEntry("manifest.csv"));
                zos.write(ManifestCsv.ecrire(lignesManifest));
                zos.closeEntry();
                }
            }

            job.setStatut(ExportJobStatus.PRET);
            job.setCheminZip(zipPath.toString());
            job.setCompletedAt(LocalDateTime.now());
            exportJobRepository.save(job);

            notificationService.notifier(List.of(job.getDemandePar()), NotificationType.EXPORT_PRET,
                "Votre export de " + traites + " document(s)"
                    + (echecs > 0 ? " (" + echecs + " échec(s))" : "") + " est prêt à télécharger.");

            log.info("[Export] Job {} terminé : {}/{} document(s), {} échec(s)",
                jobId, traites, documents.size(), echecs);
        }
        catch (Exception e)
        {
            log.error("[Export] Échec génération job {} : {}", jobId, e.getMessage(), e);
            job.setStatut(ExportJobStatus.ECHEC);
            exportJobRepository.save(job);
        }
    }

    /**
     * Lignée (racine en premier) de chaque dossier référencé : « Année 2025 - 2026 » > « DGI » > « GLSI » > « M1 ».
     * Un seul chargement pour tout le lot (dossiers des unités concernées), pas une requête par document.
     */
    private Map<Long, List<String>> chargerChainesDossiers(List<DocumentExportRow> documents)
    {
        Set<Long> uoIds = new HashSet<>();
        documents.forEach(d -> { if (d.dossierId() != null && d.uoId() != null) uoIds.add(d.uoId()); });
        if (uoIds.isEmpty())
        {
            return Map.of();
        }

        Map<Long, String> noms = new java.util.HashMap<>();
        Map<Long, Long> parents = new java.util.HashMap<>();
        for (Object[] r : dossierRepository.findDossiersPourExport(uoIds))
        {
            noms.put((Long) r[0], (String) r[1]);
            parents.put((Long) r[0], (Long) r[2]);
        }

        Map<Long, List<String>> chaines = new java.util.HashMap<>();
        for (DocumentExportRow d : documents)
        {
            Long id = d.dossierId();
            if (id == null || chaines.containsKey(id)) continue;
            java.util.LinkedList<String> chaine = new java.util.LinkedList<>();
            Set<Long> vus = new HashSet<>();   // garde-fou contre un cycle de données
            for (Long courant = id; courant != null && vus.add(courant); courant = parents.get(courant))
            {
                chaine.addFirst(noms.getOrDefault(courant, ""));
            }
            chaines.put(id, chaine);
        }
        return chaines;
    }

    /** Lignée du dossier du document (liste vide : pas de dossier — ou dossier introuvable, repli sur son seul nom). */
    private static List<String> chaineDe(DocumentExportRow doc, Map<Long, List<String>> chaines)
    {
        if (doc.dossierId() == null)
        {
            return List.of();
        }
        List<String> chaine = chaines.get(doc.dossierId());
        if (chaine != null && !chaine.isEmpty())
        {
            return chaine;
        }
        return doc.dossierNom() != null && !doc.dossierNom().isBlank() ? List.of(doc.dossierNom()) : List.of();
    }


    /** libellé -> valeur par document ; un DataType sans libellé (ancien) est ignoré. */
    private Map<UUID, Map<String, String>> chargerMetadonnees(java.util.Collection<UUID> ids)
    {
        Map<UUID, Map<String, String>> res = new java.util.HashMap<>();
        for (Object[] r : dataTypeRepository.findMetadonneesPourExport(ids))
        {
            if (r[1] == null) continue;
            res.computeIfAbsent((UUID) r[0], k -> new java.util.LinkedHashMap<>())
               .put((String) r[1], (String) r[2]);
        }
        return res;
    }

    private String serialiserMetadonnees(Map<String, String> metas)
    {
        if (metas == null || metas.isEmpty()) return "";
        try
        {
            return objectMapper.writeValueAsString(metas);
        }
        catch (Exception e)
        {
            return "";
        }
    }

    /** Ajoute " (2)", " (3)"... avant l'extension tant que le chemin est déjà pris. */
    private String dedupliquer(String chemin, Set<String> utilises)
    {
        if (utilises.add(chemin))
        {
            return chemin;
        }
        int point = chemin.lastIndexOf('.');
        String base = point > 0 ? chemin.substring(0, point) : chemin;
        String extension = point > 0 ? chemin.substring(point) : "";
        String candidat;
        int n = 2;
        do
        {
            candidat = base + " (" + n + ")" + extension;
            n++;
        }
        while (!utilises.add(candidat));
        return candidat;
    }

    /** Lignée « code libellé » de chaque nœud du plan de classement référencé (racine en premier). */
    private Map<Long, List<String>> chargerChainesActivites(List<DocumentExportRow> documents)
    {
        Set<Long> uoIds = new HashSet<>();
        documents.forEach(d -> { if (d.planClassementNoeudId() != null && d.uoId() != null) uoIds.add(d.uoId()); });
        if (uoIds.isEmpty())
        {
            return Map.of();
        }
        Map<Long, String> noms = new java.util.HashMap<>();
        Map<Long, Long> parents = new java.util.HashMap<>();
        for (Object[] r : planClassementNoeudRepository.findNoeudsPourExport(uoIds))
        {
            String code = (String) r[1];
            String libelle = (String) r[2];
            noms.put((Long) r[0], (code != null && !code.isBlank() ? code + " " : "") + libelle);
            parents.put((Long) r[0], (Long) r[3]);
        }
        Set<Long> demandes = new HashSet<>();
        documents.forEach(d -> { if (d.planClassementNoeudId() != null) demandes.add(d.planClassementNoeudId()); });
        return lignees(demandes, noms, parents);
    }

    /** Lignée (racine en premier) de l'emplacement physique des originaux de chaque document. */
    private Map<UUID, List<String>> chargerChainesEmplacements(List<DocumentExportRow> documents)
    {
        Set<Long> uoIds = new HashSet<>();
        documents.forEach(d -> { if (d.physicalLocationId() != null && d.uoId() != null) uoIds.add(d.uoId()); });
        if (uoIds.isEmpty())
        {
            return Map.of();
        }
        Map<UUID, String> noms = new java.util.HashMap<>();
        Map<UUID, UUID> parents = new java.util.HashMap<>();
        for (Object[] r : physicalLocationRepository.findEmplacementsPourExport(uoIds))
        {
            noms.put((UUID) r[0], (String) r[1]);
            parents.put((UUID) r[0], (UUID) r[2]);
        }
        Set<UUID> demandes = new HashSet<>();
        documents.forEach(d -> { if (d.physicalLocationId() != null) demandes.add(d.physicalLocationId()); });
        return lignees(demandes, noms, parents);
    }

    /** Pour chaque identifiant demandé : ses noms de la racine jusqu'à lui, avec garde-fou contre un cycle de données. */
    private static <K> Map<K, List<String>> lignees(Set<K> demandes, Map<K, String> noms, Map<K, K> parents)
    {
        Map<K, List<String>> resultat = new java.util.HashMap<>();
        for (K id : demandes)
        {
            java.util.LinkedList<String> chaine = new java.util.LinkedList<>();
            Set<K> vus = new HashSet<>();
            for (K courant = id; courant != null && vus.add(courant); courant = parents.get(courant))
            {
                chaine.addFirst(noms.getOrDefault(courant, ""));
            }
            resultat.put(id, chaine);
        }
        return resultat;
    }
}
