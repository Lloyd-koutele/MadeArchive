package made.archive.integrite.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.integrite.entite.CheckResult;
import made.archive.document.entite.Document;
import made.archive.stockage.service.StorageService;
import made.archive.document.entite.DocumentStatus;
import made.archive.integrite.entite.FixityCheckResult;
import made.archive.notification.entite.NotificationType;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;
import made.archive.document.repository.DataTypeRepository;
import made.archive.document.repository.DocumentRepository;
import made.archive.integrite.repository.FixityCheckResultRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.cryptographie.exception.CleChiffrementException;
import made.archive.cryptographie.service.ControleCleChiffrementService;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.audit.service.AuditLogService;
import made.archive.notification.service.NotificationService;
import made.archive.organisation.service.UniteOrganisationnelleService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import made.archive.document.service.DocumentService;
import made.archive.recherche.service.MeilisearchService;
import made.archive.ocr.service.OcrService;
@Slf4j
@Service
@RequiredArgsConstructor
public class FixityCheckService
{
    private final StorageService storageService;
    private final HashService hashService;
    private final DocumentRepository documentRepository;
    private final FixityCheckResultRepository fixityCheckResultRepository;
    private final DocumentEncryptionService documentEncryptionService;
    private final NotificationService notificationService;
    private final UniteOrganisationnelleService uniteOrganisationnelleService;
    private final DocumentService documentService;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final MeilisearchService meilisearchService;
    private final PreuveIntegriteService preuveIntegriteService;
    private final AlerteIntegriteService alerteIntegriteService;
    private final ControleCleChiffrementService controleCle;
    private final OcrService ocrService;
    private final DataTypeRepository dataTypeRepository;

    /**
     * Une absence n'est retenue qu'après un second constat, ce délai plus tard : un « introuvable » isolé peut être
     * transitoire (stockage qui redémarre, objet en cours de restauration).
     */
    @Value("${fixity.absence.delai-confirmation-ms:3000}")
    long delaiConfirmationAbsenceMs = 3000;

    /**
     * Coupe-circuit : si au moins autant de documents sont absents au cours d'un même contrôle, on y voit une panne
     * ou une erreur de montage du stockage (bucket vidé, volume non monté) plutôt qu'autant de pertes isolées —
     * aucun n'est marqué introuvable et l'administration est alertée. 0 désactive le coupe-circuit.
     */
    @Value("${fixity.absence.seuil-lot:10}")
    int seuilAbsencesLot = 10;

    /**
     * Vérifie l'intégrité d'une liste de documents par leurs IDs.
     */
    @Transactional
    public List<Document> verifyDocumentsByIds(List<UUID> documentIds) 
    {
        verifierCleAvantControle();
        try
        {
            return controler(documentRepository.findAllById(documentIds));
        }
        catch(Exception e)
        {
            throw new RuntimeException("Erreur lors verification des integrites des documents", e);
        }
    }

    /**
     * Vérifie l'intégrité de TOUS les documents d'un type spécifique.
     */
    @Transactional
    public List<Document> verifyDocumentsByType(Long typeDocumentId) 
    {
        verifierCleAvantControle();
        try
        {
            return controler(documentRepository.findByTypeDocument_Id(typeDocumentId));
        }
        catch(Exception e)
        {
            throw new RuntimeException("Erreur lors verification des integrites des documents", e);
        }
    }

    /**
     * Vérifie TOUS les documents de la plateforme.
     */
    @Transactional
    public List<Document> verifyAllDocuments() 
    {
        verifierCleAvantControle();
        try
        {
            return controler(documentRepository.findAll());
        }
        catch(Exception e)
        {
            throw new RuntimeException("Erreur lors verification des integrites des documents", e);
        }
    }

    /**
     * Contrôle la clé de chiffrement AVANT de parcourir les documents : une clé absente ou différente de celle des
     * archives fait échouer tout déchiffrement, ce qui ressemblerait à une corruption de masse. On s'arrête, on
     * alerte l'administration, et aucun document n'est touché.
     */
    private void verifierCleAvantControle()
    {
        try
        {
            controleCle.exigerCleValide();
        }
        catch (CleChiffrementException e)
        {
            log.error("[Fixity] Contrôle d'intégrité suspendu : {}", e.getMessage());
            alerteIntegriteService.cleChiffrementAnormale(e.getMessage());
            throw e;
        }
    }

    /**
     * Vérifie un document individuel et enregistre le résultat.
     *
     * Télécharge les octets DÉJÀ ARCHIVÉS dans MinIO (chiffrés au repos),
     * les déchiffre, puis recalcule leur SHA-256 — jamais de reconversion du
     * fichier source. C'est important : la conversion PDF/A embarque un
     * horodatage (PdfAConversionService), donc reconvertir donnerait un hash
     * différent à chaque fois. Ici on rehash les mêmes octets en clair déjà
     * obtenus à l'upload, donc la comparaison est stable : un écart signale
     * une vraie corruption/altération, jamais un artefact de date.
     *
     * Un échec de DÉCHIFFREMENT (tag GCM invalide) est lui aussi enregistré
     * comme CORRUPTED : c'est un signal de falsification encore plus fort
     * qu'un simple écart de hash.
     */
    private void verifyAndSave(Document document, Lot lot)
    {
        if (document.getStatus() == DocumentStatus.CORRUPTED ||
            document.getStatus() == DocumentStatus.DELETED)
        {
            return;
        }

        // Le stockage répond-il, et connaît-il ce fichier ? Seule une réponse explicite « cette clé n'existe pas »
        // est une absence ; tout le reste (réseau, délai, bucket disparu, droits) est une panne dont on ne conclut
        // rien sur le document. Une absence n'est pas enregistrée tout de suite : voir resoudreAbsences.
        switch (storageService.presence(document.getStorageKey()))
        {
            case ABSENT ->
            {
                lot.absents.add(document);
                return;
            }
            case INDISPONIBLE ->
            {
                lot.stockageIndisponible = true;
                log.error("[Fixity] Stockage indisponible (document {}) : contrôle interrompu, aucun document marqué corrompu",
                    document.getId());
                alerteIntegriteService.stockageAnormal("Le stockage des fichiers ne répond pas ou refuse l'accès : "
                    + "le contrôle d'intégrité a été interrompu.");
                return;
            }
            case PRESENT -> verifierContenu(document);
        }
    }

    /**
     * Après le premier passage : les absences relevées sont revérifiées une seule fois, après {@link
     * #delaiConfirmationAbsenceMs}. Seules celles qui sont toujours absentes, et en nombre inférieur au seuil du
     * coupe-circuit, sont enregistrées (statut MISSING, notification, audit) : un fichier absent n'est pas un
     * fichier altéré, le document n'est donc pas marqué corrompu. Un fichier réapparu est contrôlé
     * normalement ; une panne du stockage entre-temps annule tout.
     */
    private void resoudreAbsences(Lot lot)
    {
        if (lot.stockageIndisponible || lot.absents.isEmpty())
        {
            return;
        }
        try
        {
            if (delaiConfirmationAbsenceMs > 0)
            {
                Thread.sleep(delaiConfirmationAbsenceMs);
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            log.warn("[Fixity] Confirmation des absences interrompue : aucun document marqué");
            return;
        }

        List<Document> confirmes = new ArrayList<>();
        for (Document document : lot.absents)
        {
            switch (storageService.presence(document.getStorageKey()))
            {
                case ABSENT -> confirmes.add(document);
                case INDISPONIBLE ->
                {
                    log.error("[Fixity] Stockage devenu indisponible pendant la confirmation des absences : "
                        + "aucun document marqué introuvable");
                    alerteIntegriteService.stockageAnormal("Le stockage des fichiers a cessé de répondre pendant le "
                        + "contrôle d'intégrité : " + lot.absents.size() + " fichier(s) signalé(s) absent(s) n'ont pas "
                        + "pu être confirmés.");
                    return;
                }
                case PRESENT ->
                {
                    log.info("[Fixity] Fichier de {} réapparu entre les deux constats : contrôle normal", document.getId());
                    verifierContenu(document);
                }
            }
        }

        if (seuilAbsencesLot > 0 && confirmes.size() >= seuilAbsencesLot)
        {
            log.error("[Fixity] {} fichiers absents au cours du même contrôle (seuil {}) : panne ou erreur de montage "
                + "du stockage suspectée, aucun document marqué introuvable", confirmes.size(), seuilAbsencesLot);
            alerteIntegriteService.stockageAnormal(confirmes.size() + " fichiers sont absents du stockage au cours du "
                + "même contrôle (seuil d'alerte : " + seuilAbsencesLot + "). Il s'agit probablement d'une panne ou "
                + "d'une erreur de montage du stockage (bucket vidé, volume non monté) plutôt que de pertes isolées.");
            return;
        }
        for (Document document : confirmes)
        {
            saveResult(document, CheckResult.EMPTY, "Fichier introuvable dans le stockage (absence confirmée à deux reprises)");
        }
    }

    /** Résultat d'un passage de contrôle : absences à confirmer, et indicateur de panne du stockage. */
    private static final class Lot
    {
        final List<Document> absents = new ArrayList<>();
        boolean stockageIndisponible;
    }

    private List<Document> controler(List<Document> documents)
    {
        Lot lot = new Lot();
        for (Document document : documents)
        {
            if (lot.stockageIndisponible)
            {
                break;      // inutile d'attendre un délai de réponse par document quand le stockage est tombé
            }
            verifyAndSave(document, lot);
        }
        resoudreAbsences(lot);
        return documents;
    }

    /** Contrôle d'un fichier dont la présence dans le stockage vient d'être constatée. */
    private void verifierContenu(Document document)
    {
        // ÉTAPE 1 — l'empreinte enregistrée est-elle encore authentique ? Avant tout calcul sur le fichier : on ne
        // compare un fichier qu'à une empreinte de référence dont on sait si elle a été touchée (étape 2, ci-dessous).
        PreuveIntegriteService.Reference reference = preuveIntegriteService.authentifierEmpreinte(document);
        switch (reference.etat())
        {
            case ALTEREE -> log.warn("[Fixity] Étape 1 — empreinte enregistrée ALTÉRÉE pour {} : {}",
                document.getId(), String.join("; ", reference.faits()));
            case NON_VERIFIABLE -> log.info("[Fixity] Étape 1 — empreinte de {} non vérifiable (aucune preuve consultable)",
                document.getId());
            case AUTHENTIQUE -> log.debug("[Fixity] Étape 1 — empreinte de {} authentique", document.getId());
        }

        byte[] encryptedBytes;
        try (InputStream fileStream = storageService.download(document.getStorageKey()))
        {
            if (fileStream == null)
            {
                saveResult(document, CheckResult.EMPTY, "Fichier introuvable dans le stockage");
                return;
            }
            encryptedBytes = fileStream.readAllBytes();
        }
        catch (Exception e)
        {
            log.warn("[Fixity] Impossible de télécharger {} ({}) : {}",
                document.getId(), document.getStorageKey(), e.getMessage());
            return;
        }

        byte[] decryptedBytes;
        try
        {
            decryptedBytes = documentEncryptionService.decrypt(encryptedBytes);
        }
        catch (CleChiffrementException e)
        {
            // Problème de clé, pas de fichier : ne rien conclure sur ce document (jamais CORRUPTED pour ça).
            log.error("[Fixity] Document {} non vérifié, clé de chiffrement en cause : {}", document.getId(), e.getMessage());
            alerteIntegriteService.cleChiffrementAnormale(e.getMessage());
            return;
        }
        catch (Exception e)
        {
            log.error("[Fixity] Déchiffrement échoué pour {} — contenu altéré ou clé invalide : {}",
                document.getId(), e.getMessage());
            saveResult(document, CheckResult.CORRUPTED,
                "Échec du déchiffrement — fichier altéré ou clé invalide");
            return;
        }

        // Le hash du fichier n'est plus comparé à la SEULE valeur de la base : une base réécrite donnerait un
        // faux "corrompu" (empreinte modifiée) ou un faux "intact" (fichier ET empreinte modifiés). L'arbitre
        // confronte le fichier à des preuves hors base — voir PreuveIntegriteService.
        String actualHash = hashService.calculateFromBytes(decryptedBytes);
        PreuveIntegriteService.Constat constat = preuveIntegriteService.evaluer(document, actualHash);

        switch (constat.verdict())
        {
            case OK ->
            {
                if (constat.degrade())
                {
                    log.warn("[Fixity] Document {} vérifié par simple comparaison d'empreinte — aucune preuve "
                        + "indépendante consultable (ancien document non signé ou clé de confiance absente)",
                        document.getId());
                }
                saveResult(document, CheckResult.OK, null);
            }
            case PREUVE_ALTEREE -> savePreuveAlteree(document, constat.raison());
            case FICHIER_ALTERE -> saveResult(document, CheckResult.CORRUPTED, constat.raison());
        }
    }

    /**
     * Le fichier est conforme à une preuve indépendante mais l'enregistrement en base ne l'est plus : ce n'est PAS
     * une corruption du document (il reste ACTIF, consultable, indexé) mais un signe d'intrusion dans la base —
     * alerte réservée à l'administration. Une alerte par changement : un contrôle nocturne qui retrouve la même
     * anomalie ne renotifie pas.
     */
    private void savePreuveAlteree(Document document, String raison)
    {
        Optional<FixityCheckResult> existant = fixityCheckResultRepository.findByDocumentId(document.getId());
        boolean dejaSignale = existant.isPresent()
            && existant.get().getResult() == CheckResult.PREUVE_ALTEREE
            && raison.equals(existant.get().getRaison());

        FixityCheckResult resultat = existant.orElseGet(() ->
        {
            FixityCheckResult r = new FixityCheckResult();
            r.setDocument(document);
            return r;
        });
        resultat.setCheckedAt(Instant.now());
        resultat.setResult(CheckResult.PREUVE_ALTEREE);
        resultat.setRaison(raison);
        fixityCheckResultRepository.save(resultat);

        log.error("[Fixity] PREUVES ALTÉRÉES en base pour le document {} : {}", document.getId(), raison);
        if (!dejaSignale)
        {
            alerteIntegriteService.documentPreuveAlteree(document, raison);
        }
    }

    /**
     * Enregistre le résultat en base de données et en tire le statut du document :
     * <ul>
     *   <li>CORRUPTED (empreinte différente, déchiffrement impossible) → document CORRUPTED, définitif ;</li>
     *   <li>EMPTY (fichier introuvable, absence confirmée) → document MISSING : on ignore où est passé le fichier,
     *       pas qu'il a été modifié. Mêmes restrictions qu'un corrompu tant qu'il manque ;</li>
     *   <li>OK sur un document MISSING → le fichier est revenu à sa place, intact : document de nouveau ACTIVE.</li>
     * </ul>
     * Un document déjà MISSING et toujours absent n'est pas renotifié à chaque contrôle.
     */
    @Transactional
    private void saveResult(Document document, CheckResult result, String raison)
    {
        try
        {
            Optional<FixityCheckResult> existing =
                fixityCheckResultRepository.findByDocumentId(document.getId());

            FixityCheckResult fixityCheckResult;

            if (existing.isPresent())
            {
                fixityCheckResult = existing.get();
            }
            else
            {
                fixityCheckResult = new FixityCheckResult();
                fixityCheckResult.setDocument(document);
            }

            fixityCheckResult.setCheckedAt(Instant.now());
            fixityCheckResult.setResult(result);
            fixityCheckResult.setRaison(raison);
            fixityCheckResultRepository.save(fixityCheckResult);

            if (result == CheckResult.OK && document.getStatus() == DocumentStatus.MISSING)
            {
                marquerRetrouve(document);
                return;
            }
            if (result == CheckResult.EMPTY && document.getStatus() == DocumentStatus.MISSING)
            {
                return;
            }
            if (result == CheckResult.CORRUPTED || result == CheckResult.EMPTY)
            {
                boolean introuvable = result == CheckResult.EMPTY;
                document.setStatus(introuvable ? DocumentStatus.MISSING : DocumentStatus.CORRUPTED);
                documentRepository.save(document);

                // Retrait de l'index de recherche : "seulement accessible aux admin et
                // archiviste ayant autorité" doit aussi valoir pour la recherche plein texte,
                // sinon son titre resterait trouvable par n'importe qui. Best-effort — la
                // ligne DB reste la source de vérité, un échec ici n'a pas à bloquer le reste.
                try
                {
                    meilisearchService.deleteDocument(document.getId().toString());
                }
                catch (Exception e)
                {
                    log.warn("[Fixity] Best-effort : retrait Meilisearch échoué pour {} : {}",
                        document.getId(), e.getMessage());
                }

                if (introuvable)
                {
                    notifyIntrouvable(document, raison);
                }
                else
                {
                    notifyCorruption(document, raison);
                }
                invaliderAttestations(document);
            }
        }
        catch(Exception e)
        {
            throw new RuntimeException("Erreur lors de l'enregistrement du resultat", e);
        }
    }

    /**
     * Le fichier d'un document MISSING est de nouveau à sa place et son empreinte concorde avec les preuves : le
     * document redevient ACTIVE et retrouve sa place dans l'index de recherche (texte extrait et métadonnées, retirés
     * lors du constat d'absence). Indexation best-effort, comme ailleurs.
     */
    private void marquerRetrouve(Document document)
    {
        document.setStatus(DocumentStatus.ACTIVE);
        documentRepository.save(document);
        log.info("[Fixity] Fichier de {} retrouvé et intègre : document de nouveau actif", document.getId());

        try
        {
            meilisearchService.indexDocument(document, ocrService.relireTexte(document),
                dataTypeRepository.findByDocument_Id(document.getId()));
        }
        catch (Exception e)
        {
            log.warn("[Fixity] Best-effort : réindexation Meilisearch échouée pour {} : {}",
                document.getId(), e.getMessage());
        }

        notifierAyantsDroit(document, NotificationType.DOCUMENT_RETROUVE,
            "Le fichier du document \"" + document.getTitre() + "\" a été retrouvé à sa place lors du contrôle "
            + "d'intégrité, et son empreinte concorde avec ses preuves : le document est de nouveau actif.",
            AuditAction.DOCUMENT_RETROUVE,
            "Fichier du document \"" + document.getTitre() + "\" retrouvé et intègre — document de nouveau actif");
    }

    /** Fichier introuvable : mêmes destinataires que pour une corruption, message distinct. */
    private void notifyIntrouvable(Document document, String raison)
    {
        notifierAyantsDroit(document, NotificationType.DOCUMENT_INTROUVABLE,
            "Le fichier du document \"" + document.getTitre() + "\" est introuvable dans le stockage "
            + "(" + raison + "). Rien n'indique qu'il a été modifié : il est marqué introuvable, pas corrompu, "
            + "et sera revérifié à chaque contrôle. S'il est remis à sa place intact, le document redeviendra actif. "
            + "En attendant, il n'est visible que des administrateurs ayant autorité sur son UO et des archivistes y ayant accès.",
            AuditAction.DOCUMENT_INTROUVABLE,
            "Fichier introuvable pour le document \"" + document.getTitre() + "\" — " + raison);
    }

    /**
     * Une attestation d'archivage certifie à un tiers l'intégrité du fichier : un document détecté corrompu ne peut
     * plus être attesté, les attestations encore valides (2 jours au plus) sont donc supprimées. Best-effort : un
     * échec ici ne doit jamais empêcher d'enregistrer la corruption elle-même (l'attestation reste de toute façon
     * refusée tant que le document est CORRUPTED, voir AttestationService).
     */
    private void invaliderAttestations(Document document)
    {
        try
        {
            documentService.purgerAttestationSiExiste(document, "document détecté corrompu ou introuvable lors du contrôle d'intégrité");
        }
        catch (Exception e)
        {
            log.warn("[Fixity] Best-effort : attestations de {} non purgées : {}", document.getId(), e.getMessage());
        }
    }

    /**
     * Notifie TOUS les utilisateurs ayant accès au document (voir
     * DocumentService.getUtilisateursAyantAcces — tout rôle confondu, pas
     * seulement les archivistes : un simple USER membre du groupe doit lui aussi
     * être prévenu), en plus des ADMIN_UO ayant autorité sur son UO et des
     * ADMIN globaux. Best-effort : un échec de notification ne doit jamais
     * faire échouer l'enregistrement du résultat de vérification lui-même.
     */
    private void notifyCorruption(Document document, String raison)
    {
        notifierAyantsDroit(document, NotificationType.DOCUMENT_CORROMPU,
            "Le document \"" + document.getTitre() + "\" a été détecté comme corrompu "
            + "lors de la vérification d'intégrité de routine (" + raison + "). "
            + "Il n'est désormais visible que des administrateurs ayant autorité sur son UO "
            + "et des archivistes y ayant accès — l'un d'eux peut le supprimer ou le remplacer.",
            AuditAction.DOCUMENT_CORRUPTION_DETECTEE,
            "Corruption détectée sur le document \"" + document.getTitre() + "\" — " + raison);
    }

    private void notifierAyantsDroit(Document document, NotificationType type, String message,
                                     AuditAction action, String detailAudit)
    {
        try
        {
            // LinkedHashMap plutôt que simple liste : dédoublonne par id (un
            // même utilisateur peut apparaître dans plusieurs des trois
            // sources ci-dessous) tout en gardant un ordre stable.
            java.util.Map<java.util.UUID, User> destinataires = new java.util.LinkedHashMap<>();

            documentService.getUtilisateursAyantAcces(document)
                .forEach(u -> destinataires.put(u.getId(), u));

            if (document.getUniteOrganisationnelle() != null)
            {
                uniteOrganisationnelleService
                    .getAdminUOAvecAutoriteSur(document.getUniteOrganisationnelle().getId())
                    .forEach(u -> destinataires.put(u.getId(), u));
            }

            userRepository.findByRoleName(Role_Name.ADMIN)
                .forEach(u -> destinataires.put(u.getId(), u));

            notificationService.notifier(new ArrayList<>(destinataires.values()), type, message);

            auditLogService.log(null, action, AuditCible.DOCUMENT,
                document.getId().toString(),
                document.getUniteOrganisationnelle() != null ? document.getUniteOrganisationnelle().getId() : null,
                detailAudit,
                false);
        }
        catch (Exception e)
        {
            log.warn("[Fixity] Notification (best-effort) échouée pour {} : {}",
                document.getId(), e.getMessage());
        }
    }
}