package made.archive.document.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.document.dto.DocumentUploadResultDto;
import made.archive.document.dto.FinalizeUploadRequestDto;
import made.archive.organisation.dto.UniteOrganisationnelleDto;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.document.entite.DataType;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.EtatSignature;
import made.archive.document.entite.ExigenceSignature;
import made.archive.document.entite.GroupeAccess;
import made.archive.document.entite.MetaData;
import made.archive.notification.entite.NotificationType;
import made.archive.cryptographie.entite.PkiKeyStatus;
import made.archive.classement.entite.Dossier;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.document.entite.TypeAccess;
import made.archive.document.entite.TypeDocument;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.document.repository.DataTypeRepository;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.GroupeAccessRepository;
import made.archive.classement.repository.DossierRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.cryptographie.service.HsmKeyStoreService;
import made.archive.audit.service.AuditLogService;
import made.archive.integrite.service.ManifestePreuveService;
import made.archive.integrite.service.PreuveIntegriteService;
import made.archive.notification.service.NotificationService;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.stockage.service.StorageService;
import made.archive.document.util.DocumentVersionLabels;

import made.archive.integrite.service.HorodatageService;
import made.archive.recherche.service.MeilisearchService;
import made.archive.ocr.service.OcrService;
import made.archive.ocr.service.OcrSessionCache;
import made.archive.ocr.service.RegexGenerationService;
/**
 * Note sur les frontières transactionnelles (finalizeUpload) :
 * la méthode N'EST PAS @Transactional dans son ensemble — seule la section
 * qui écrit réellement en base (GroupeAccess + Document + DataType, un tout
 * cohérent) est enveloppée dans une transaction COURTE via TransactionTemplate.
 * L'upload MinIO, la signature HSM, la génération de regex (Ollama) et
 * l'indexation Meilisearch tournent EN DEHORS de toute transaction : ce sont
 * des I/O externes lentes qui n'ont rien à gagner à immobiliser une connexion
 * DB du pool pendant leur exécution, et leur échec ne doit pas nécessiter de
 * rollback (le document archivé reste valide même si, par ex., l'indexation
 * Meilisearch échoue).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentUploadeService
{
    private final StorageService                  storageService;
    private final OcrService                      ocrService;
    private final MeilisearchService               meilisearchService;
    private final DocumentRepository               documentRepository;
    private final TypeDocumentRepository           typeDocumentRepository;
    private final UserRepository                   userRepository;
    private final GroupeAccessRepository           groupeAccessRepository;
    private final DataTypeRepository               dataTypeRepository;
    private final OcrSessionCache                  ocrSessionCache;
    private final HsmKeyStoreService               hsmKeyStoreService;
    private final UniteOrganisationnelleService    uniteOrganisationnelleService;
    private final DocumentEncryptionService        documentEncryptionService;
    private final DossierRepository                 dossierRepository;
    private final NotificationService              notificationService;
    private final PlatformTransactionManager       transactionManager;
    private final AuditLogService                  auditLogService;
    private final DocumentRetentionService         documentRetentionService;
    private final made.archive.classement.service.PhysicalLocationService physicalLocationService;
    private final made.archive.classement.service.DossierService          dossierService;
    private final RegexGenerationService                                    regexGenerationService;
    private final HorodatageService                                        horodatageService;
    private final made.archive.classement.repository.PlanClassementNoeudRepository     planClassementNoeudRepository;
    private final PreuveIntegriteService                                    preuveIntegriteService;
    private final ManifestePreuveService                                    manifestePreuveService;
    private final made.archive.integrite.service.ControleClePkiService      controleClePki;
    private final made.archive.organisation.repository.UniteOrganisationnelleRepository uniteOrganisationnelleRepository;

    /** Circuit de signature du responsable d'unité (module signature) — résolu à l'appel : il dépend lui-même de ce service. */
    private final org.springframework.beans.factory.ObjectProvider<CircuitSignature> circuitSignature;

    public static final String DEPOT_DEJA_EN_ATTENTE =
        "Ce fichier a déjà été déposé dans votre unité : il attend une signature ou une correction";

    private TransactionTemplate transactionTemplate;

    /**
     * Variantes de l'archivage demandées par le circuit de signature.
     *
     * @param controleSeul       vérifier le dépôt (doublon, dossier, version, métadonnées, clé) sans rien archiver
     * @param versionSignee      copie signée d'un document déjà archivé : garde son échéance de conservation et son
     *                           emplacement physique et n'entraîne pas les règles d'extraction
     * @param uoId               unité figée à l'ouverture de la demande de signature : l'archiviste a pu en changer, ou perdre
     *                           sa clé, depuis (null : unité actuelle de l'archiviste, dépôt ordinaire)
     * @param etatSignature      indication portée par le document archivé
     * @param dansLaTransaction  écritures à valider ou annuler AVEC le document (null : aucune)
     */
    public record OptionsArchivage(boolean controleSeul, boolean versionSignee, Long uoId, EtatSignature etatSignature,
        java.util.function.Consumer<Document> dansLaTransaction)
    {
        public static final OptionsArchivage CONTROLE = new OptionsArchivage(true, false, null, null, null);

        /** Archivage d'un document qui vient d'être signé : déjà contrôlé au dépôt, au nom d'un archiviste peut-être parti. */
        boolean apresSignature()
        {
            return uoId != null;
        }
    }

    @PostConstruct
    void initTransactionTemplate()
    {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * L'archiviste qui agit est TOUJOURS celui qui est connecté, relu en base d'après son authentification, jamais
     * un identifiant fourni par la requête : c'est sa clé de signature qui sera utilisée. Un identifiant
     * revendiqué par le client est seulement contrôlé — s'il diffère, la requête est refusée.
     */
    public User archivisteConnecte(org.springframework.security.core.userdetails.UserDetails userDetails, UUID idRevendique)
    {
        User connecte = userRepository.findByEmail(userDetails.getUsername())
            .orElseThrow(() -> new BusinessException("Utilisateur introuvable"));
        if (idRevendique != null && !idRevendique.equals(connecte.getId()))
        {
            log.warn("[Securite] Identifiant d'archiviste {} différent de l'utilisateur connecté {} — requête refusée",
                idRevendique, connecte.getId());
            throw new made.archive.commun.exception.AccessDeniedException(
                "L'identifiant de l'archiviste ne correspond pas à l'utilisateur connecté");
        }
        return connecte;
    }

    public DocumentUploadResultDto finalizeUpload(FinalizeUploadRequestDto request,
        org.springframework.security.core.userdetails.UserDetails userDetails)
    {
        if (request.getDocumentUploadDto() == null)
        {
            throw new BusinessException("Données du document manquantes");
        }
        User connecte = archivisteConnecte(userDetails, request.getDocumentUploadDto().getUploadedById());
        request.getDocumentUploadDto().setUploadedById(connecte.getId());

        UUID sessionId;
        try
        {
            sessionId = UUID.fromString(request.getSessionId());
        }
        catch (IllegalArgumentException e)
        {
            throw new BusinessException("Session ID invalide");
        }

        OcrSessionCache.OcrSessionData sessionData = ocrSessionCache.getSession(sessionId);
        if (sessionData == null)
        {
            throw new BusinessException(
                "Session expirée ou inexistante. Veuillez re-déposer le fichier.");
        }
        if (sessionData.proprietaireId != null && !sessionData.proprietaireId.equals(connecte.getId()))
        {
            log.warn("[Securite] Session {} finalisée par {} alors qu'elle appartient à {} — refusé",
                sessionId, connecte.getId(), sessionData.proprietaireId);
            throw new made.archive.commun.exception.AccessDeniedException("Cette session de dépôt appartient à un autre utilisateur");
        }

        TypeDocument type = typeDocumentRepository.findById(sessionData.typeDocumentId)
            .orElseThrow(() -> new BusinessException("Type de document introuvable"));

        UniteOrganisationnelle uoDepot = uniteOrganisationnelleService.getUOActuelleEntite(connecte.getId());
        if (documentRepository.existeDepotEnAttenteDeSignature(sessionData.originalSha256, uoDepot.getId()))
        {
            logEchecUpload(request, DEPOT_DEJA_EN_ATTENTE);
            throw new BusinessException(DEPOT_DEJA_EN_ATTENTE);
        }

        if (type.getSignatureExigence() == ExigenceSignature.OBLIGATOIRE)
        {
            // Rien n'est archivé avant la signature : le document attend hors de la table "documents", donc invisible dans
            // toutes les listes, recherches et exports. Les contrôles passent maintenant, pas le jour de la signature.
            archiver(request, sessionData, connecte.getId(), OptionsArchivage.CONTROLE);
            UUID demandeId;
            try
            {
                demandeId = circuitSignature.getObject().deposer(request, sessionData, connecte.getId());
            }
            catch (BusinessException e)
            {
                logEchecUpload(request, e.getMessage());
                throw e;
            }
            ocrSessionCache.deleteSession(sessionId);
            return DocumentUploadResultDto.builder()
                .status(DocumentStatus.PENDING)
                .demandeSignatureId(demandeId)
                .originalSha256(sessionData.originalSha256)
                .pdfaSha256(sessionData.pdfaSha256)
                .metaDataSuggestions(new LinkedHashMap<>())
                .build();
        }

        boolean facultative = type.getSignatureExigence() == ExigenceSignature.FACULTATIVE;
        DocumentUploadResultDto resultat = archiver(request, sessionData, connecte.getId(),
            new OptionsArchivage(false, false, null, facultative ? EtatSignature.NON_SIGNE : null, null));
        ocrSessionCache.deleteSession(sessionId);
        if (facultative)
        {
            try
            {
                circuitSignature.getObject().proposer(resultat.getDocumentId(), connecte.getId(), sessionData.extractedText);
            }
            catch (Exception e)
            {
                // Le document est archivé : une proposition de signature manquée ne doit pas passer pour un échec d'archivage.
                log.warn("[Upload-Phase2] Proposition de signature échouée pour {} : {}", resultat.getDocumentId(), e.getMessage());
            }
        }
        return resultat;
    }

    /**
     * Archivage proprement dit d'un PDF/A prêt (déposé à l'instant, ou qui vient d'être signé), au nom de l'archiviste
     * {@code archivisteId}.
     */
    public DocumentUploadResultDto archiver(FinalizeUploadRequestDto request, OcrSessionCache.OcrSessionData sessionData,
        UUID archivisteId, OptionsArchivage options)
    {
        try
        {
            // ── 1. Entités liées ──────────────────────────────────────────────
            TypeDocument typeDocument = typeDocumentRepository
                .findByIdWithMetaData(sessionData.typeDocumentId)
                .orElseThrow(() -> new BusinessException("Type de document introuvable"));

            User uploadedBy = userRepository
                .findById(archivisteId)
                .orElseThrow(() -> new BusinessException("Utilisateur introuvable"));

            // ── 1b. UO de l'archiviste — scope de la détection de doublons ────────
            UniteOrganisationnelle uo = options.apresSignature()
                ? uniteOrganisationnelleRepository.findById(options.uoId())
                    .orElseThrow(() -> new BusinessException("Unité organisationnelle introuvable"))
                : uniteOrganisationnelleService.getUOActuelleEntite(uploadedBy.getId());

            // ── 1c. Dossier (optionnel) — rattachement à un dossier/affaire ─────
            // Autorité vérifiée ICI, pas seulement filtrée côté liste (voir
            // DossierService.getArbreDossiers) : un dossierId arbitraire dans
            // la requête ne doit pas pouvoir contourner le sélecteur.
            Long dossierId = request.getDocumentUploadDto().getDossierId();
            final Dossier dossierDemande;
            if (dossierId == null)
            {
                dossierDemande = null;
            }
            else
            {
                dossierDemande = dossierRepository.findById(dossierId)
                    .orElseThrow(() -> new BusinessException("Dossier introuvable : " + dossierId));
                if (!options.apresSignature())
                {
                    dossierService.verifierPeutArchiverDans(dossierDemande, uploadedBy);
                }
            }

            // ── 1d. Version précédente (optionnelle) — chaînage v1 → v2 → ... ──
            // Chaîne strictement LINÉAIRE : on ne peut versionner que la version
            // ACTUELLE d'une chaîne (derniereVersion == true), jamais une version
            // déjà remplacée — évite les branches.
            UUID documentPrecedentId = request.getDocumentUploadDto().getDocumentPrecedentId();
            final Document documentPrecedent = documentPrecedentId == null
                ? null
                : documentRepository.findById(documentPrecedentId)
                    .orElseThrow(() -> new BusinessException(
                        "Document précédent introuvable : " + documentPrecedentId));

            if (documentPrecedent != null)
            {
                if (!documentPrecedent.isDerniereVersion())
                {
                    throw new BusinessException(
                        "Ce document a déjà été remplacé par une version plus récente — "
                        + "repartez de la dernière version de la chaîne");
                }
                if (documentPrecedent.getUniteOrganisationnelle() == null
                    || !documentPrecedent.getUniteOrganisationnelle().getId().equals(uo.getId()))
                {
                    throw new BusinessException(
                        "Le document précédent n'appartient pas à votre unité organisationnelle");
                }
                if (!documentPrecedent.getTypeDocument().getId().equals(typeDocument.getId()))
                {
                    throw new BusinessException(
                        "Une nouvelle version doit être du même type de document que la précédente");
                }
            }

            final long nouvelleVersion = documentPrecedent != null
                ? documentPrecedent.getVersion() + 1
                : 1L;
            final Document racineVersion = documentPrecedent == null
                ? null
                : (documentPrecedent.getDocumentRacine() != null
                    ? documentPrecedent.getDocumentRacine()
                    : documentPrecedent);

            // Le dossier est hérité du prédécesseur si non explicitement
            // redéfini pour cette version — garde la continuité du dossier.
            final Dossier dossier = dossierDemande != null
                ? dossierDemande
                : (documentPrecedent != null ? documentPrecedent.getDossier() : null);

            // ── 2. Unicité basée sur le fichier SOURCE, scopée par UO ──────────
            // Deux UO différentes peuvent archiver le même fichier sans conflit ;
            // la même UO ne peut l'archiver qu'une fois, quel que soit le type
            // de document choisi.
            if (documentRepository.existsByOriginalSha256AndUniteOrganisationnelle_Id(
                    sessionData.originalSha256, uo.getId()))
            {
                throw new BusinessException(
                    "Ce document existe déjà en archive pour votre unité organisationnelle");
            }

            // ── 3. Validation métadonnées ─────────────────────────────────────
            List<DataType> dataTypesToSave = validateAndBuildDataTypes(
                request.getMetaDataValidated(), typeDocument);

            // ── 3b. Éligibilité PKI — vérifiée tôt, avant tout I/O coûteux ─────
            boolean cleActive = uploadedBy.getPkiKeyStatus() == PkiKeyStatus.ACTIVE
                && uploadedBy.getPkiKeyAlias() != null && !uploadedBy.getPkiKeyAlias().isBlank();
            // Compte de l'archiviste supprimé entre le dépôt et la signature : la clé du système scelle à sa place.
            final String aliasCle = cleActive || !options.apresSignature()
                ? uploadedBy.getPkiKeyAlias() : PreuveIntegriteService.ALIAS_SYSTEME;
            if (!cleActive && !options.apresSignature())
            {
                throw new BusinessException(
                    "Vous ne possédez pas de clé de signature PKI active. "
                    + "Contactez un administrateur.");
            }

            if (options.controleSeul())
            {
                return null;
            }

            // ── 4. PKI : signature avec la clé de l'archiviste qui dépose ─────────
            // Plus de génération de clé éphémère : on signe avec la clé privée
            // PERSISTANTE de l'archiviste, gardée dans le HSM fichier. La clé ne
            // sort jamais du HSM ; seule la signature (hex) revient ici. Fait
            // AVANT l'upload MinIO : si la signature échoue, rien n'a encore
            // été écrit sur le stockage, donc rien à nettoyer.
            String signature;
            try
            {
                // La signature est vérifiée aussitôt avec la clé publique enregistrée pour cet archiviste : si la clé du
                // jeton n'est plus celle d'origine, l'archivage est refusé (voir ControleClePkiService).
                signature = cleActive
                    ? controleClePki.signerEtControler(uploadedBy, sessionData.pdfaSha256)
                    : hsmKeyStoreService.sign(aliasCle, sessionData.pdfaSha256);
                log.info("[PKI] Document signé avec la clé de l'archiviste {}", uploadedBy.getId());
            }
            catch (BusinessException e)
            {
                throw e;
            }
            catch (Exception e)
            {
                log.error("[PKI] Erreur de signature : {}", e.getMessage());
                throw new BusinessException("Impossible de signer le document", e);
            }

            // ── 5. Chiffrement (dernière étape avant MinIO) + Upload PDF/A ─────
            // pdfaSha256 et la signature PKI (ci-dessus) portent sur
            // sessionData.pdfABytes EN CLAIR — le chiffrement n'intervient
            // qu'ici, juste avant l'écriture, et ne doit jamais influencer
            // ces valeurs.
            byte[] encryptedPdfA = documentEncryptionService.encrypt(sessionData.pdfABytes);
            // Nom de fichier avec extension .pdf, pas celle du fichier ORIGINAL (.odt,
            // .docx...) : les octets écrits sont le PDF/A converti (+ chiffré), jamais le
            // fichier d'origine — le garder aurait affiché un ".odt" trompeur dans MinIO
            // pour un objet qui n'a plus rien d'un document LibreOffice.
            String nomSansExtension = sessionData.originalFilename.contains(".")
                ? sessionData.originalFilename.substring(0, sessionData.originalFilename.lastIndexOf('.'))
                : sessionData.originalFilename;
            // Collision de clé quasi impossible (UUID v4 : ~5,3×10^36 valeurs) mais
            // un PUT MinIO sur une clé existante écraserait silencieusement le fichier
            // d'un AUTRE document sans la moindre erreur — donc on vérifie avant
            // d'écrire plutôt que de faire confiance à la seule probabilité. La boucle
            // ne tourne concrètement jamais plus d'une fois ; elle transforme un
            // écrasement silencieux (indétectable) en un cas géré explicitement.
            String candidateKey;
            int tentative = 0;
            do
            {
                if (tentative++ > 5)
                {
                    throw new BusinessException(
                        "Impossible de générer une clé de stockage MinIO libre après " + tentative + " tentatives");
                }
                candidateKey = "pdfa/" + typeDocument.getNom() + "/" + LocalDate.now() + "/"
                    + UUID.randomUUID() + "/" + nomSansExtension + ".pdf";
            }
            while (storageService.exists(candidateKey));

            String pdfAStorageKey = storageService.uploadBytes(
                encryptedPdfA, candidateKey, "application/octet-stream");
            log.info("[Upload-Phase2] PDF/A chiffré et stocké : {}", pdfAStorageKey);

            // Vérification de l'ARRIVÉE du fichier, avant toute écriture en base et avant toute indexation :
            // présent, de la bonne taille et, par défaut, de même SHA-256 une fois relu. PostgreSQL et MinIO ne
            // partagent pas de transaction : c'est cet ordre (déposer, VÉRIFIER, puis enregistrer) qui garantit
            // qu'aucune ligne ne pointe jamais vers un fichier absent ou altéré. En cas d'échec, l'objet est
            // retiré et rien n'a été écrit en base.
            try
            {
                storageService.verifierDepot(pdfAStorageKey, encryptedPdfA);
            }
            catch (RuntimeException e)
            {
                log.error("[Upload-Phase2] Dépôt non vérifié dans le stockage, archivage annulé : {}", e.getMessage());
                cleanupOrphanedUpload(pdfAStorageKey);
                throw new BusinessException(
                    "Le fichier n'a pas pu être vérifié dans le stockage après son dépôt : archivage annulé, "
                        + "rien n'a été enregistré. Réessayez.", e);
            }

            // ── 6. Rétention ──────────────────────────────────────────────────
            // (le fichier original n'est PAS conservé dans MinIO — seul son
            // SHA-256, sessionData.originalSha256, est gardé pour la détection
            // de doublons ; seul le PDF/A archivé occupe du stockage)
            //
            // Remplacement d'un document CORROMPU ou INTROUVABLE : on reprend l'échéance de
            // rétention du prédécesseur telle quelle, jamais recalculée — le
            // remplacement corrige le contenu, pas les droits d'archivage déjà
            // acquis. Si elle était nulle (aucune limite), elle le reste.
            LocalDate retentionUntil;
            if (documentPrecedent != null && (documentPrecedent.getStatus().estIndisponible() || options.versionSignee()))
            {
                retentionUntil = documentPrecedent.getRetentionUntil();
            }
            else
            {
                Long anneesRetention = typeDocument.getRetention().getRetentionYears();
                retentionUntil = anneesRetention != null
                    ? LocalDate.now().plusYears(anneesRetention)
                    : null;
            }

            // ── 7-10. Écritures DB (GroupeAccess + Document + DataType) ────────
            // Regroupées dans UNE transaction COURTE, ouverte seulement ici —
            // pas de connexion DB immobilisée pendant l'upload MinIO ni la
            // signature HSM ci-dessus (déjà faits, hors transaction).
            //
            // Fenêtre de course possible : deux archivistes de la MÊME UO peuvent
            // passer le check anti-doublon (étape 2) tous les deux avant que
            // l'un des deux n'ait encore sauvegardé — le check applicatif seul
            // ne peut pas l'empêcher. C'est la contrainte unique DB
            // (uk_document_original_sha256_uo) qui tranche, atomiquement, en
            // rejetant le second save.
            final Document savedDocument;
            try
            {
                savedDocument = transactionTemplate.execute(status -> {
                    // Le dossier (s'il existe) a été résolu HORS transaction plus haut —
                    // ré-attaché ici pour pouvoir lire en sécurité ses relations LAZY
                    // (access, groupe) dans la session Hibernate active de cette
                    // transaction, sans LazyInitializationException.
                    Dossier dossierGere = dossier != null
                        ? dossierRepository.findById(dossier.getId()).orElse(null)
                        : null;

                    GroupeAccess groupe;
                    TypeAccess accessFinal;

                    if (dossierGere != null && dossierGere.getAccess() == TypeAccess.PRIVE)
                    {
                        // Le dossier prime sur le choix de l'archiviste : le document
                        // hérite automatiquement de sa confidentialité et PARTAGE le
                        // même GroupeAccess que le dossier — jamais un groupe recréé
                        // par document (voir DossierService, où ce groupe n'est créé
                        // qu'une seule fois, à la création du dossier).
                        accessFinal = TypeAccess.PRIVE;
                        groupe = dossierGere.getGroupe();
                    }
                    else
                    {
                        accessFinal = request.getDocumentUploadDto().getAccess();
                        groupe = null;
                        if (accessFinal == TypeAccess.PRIVE)
                        {
                            // Pas de nom — un GroupeAccess n'est identifié que
                            // par son id, jamais affiché ni utilisé nulle part
                            // (voir GestionGroupe.tsx : seuls les MEMBRES sont
                            // montrés, jamais un nom de groupe).
                            GroupeAccess g = new GroupeAccess();
                            g.setCreateAt(LocalDate.now());

                            List<User> membres = new ArrayList<>();
                            membres.add(uploadedBy);

                            if (request.getDocumentUploadDto().getGroupeMembresIds() != null
                                && !request.getDocumentUploadDto().getGroupeMembresIds().isEmpty())
                            {
                                List<User> autres = userRepository.findAllById(
                                    request.getDocumentUploadDto().getGroupeMembresIds().stream()
                                        .filter(id -> !id.equals(uploadedBy.getId()))
                                        .toList()
                                );
                                membres.addAll(autres);
                            }

                            g.setMembres(membres);
                            groupe = groupeAccessRepository.save(g);
                        }
                    }

                    Document document = new Document();
                    document.setTitre(request.getDocumentUploadDto().getTitre());
                    document.setAccess(accessFinal);
                    document.setPdfaSha256(sessionData.pdfaSha256);
                    document.setOriginalSha256(sessionData.originalSha256);
                    document.setTexteNormaliseSha256(sessionData.texteNormaliseSha256);
                    document.setStorageKey(pdfAStorageKey);
                    document.setPkiSignature(signature);
                    // horodatageToken/-Date restent null ici — l'horodatage se
                    // fait APRÈS l'enregistrement, en tâche de fond (voir
                    // l'appel à horodatageService.horodaterApresUpload plus
                    // bas, même principe que la génération de regex).
                    document.setRetentionUntil(retentionUntil);
                    document.setCreateAt(LocalDateTime.now());
                    document.setVersion(nouvelleVersion);
                    document.setDocumentPrecedent(documentPrecedent);
                    document.setDocumentRacine(racineVersion);
                    document.setDerniereVersion(true);
                    document.setStatus(DocumentStatus.ACTIVE);
                    document.setEtatSignature(options.etatSignature());
                    document.setIntegrityLevel(request.getDocumentUploadDto().getIntegrityLevel());
                    document.setTypeDocument(typeDocument);
                    document.setUploadedBy(uploadedBy);
                    document.setGroupe(groupe);
                    document.setUniteOrganisationnelle(uo);
                    document.setDossier(dossier);

                    // Le type archivé devient automatiquement "attendu" dans le
                    // dossier ciblé s'il ne l'était pas déjà — jamais de doublon
                    // (voir Dossier.typesDocumentsAttendus, checklist tenue à jour
                    // au fil des archivages plutôt que seulement via
                    // DossierService.ajouterTypesAttendus). Si le type y figure
                    // déjà, ce document vient simplement s'y ajouter, sans rien
                    // recréer.
                    if (dossierGere != null)
                    {
                        List<TypeDocument> typesAttendus = dossierGere.getTypesDocumentsAttendus();
                        boolean dejaAttendu = typesAttendus != null && typesAttendus.stream()
                            .anyMatch(t -> t.getId().equals(typeDocument.getId()));
                        if (!dejaAttendu)
                        {
                            List<TypeDocument> nouveaux = typesAttendus == null
                                ? new ArrayList<>() : new ArrayList<>(typesAttendus);
                            nouveaux.add(typeDocument);
                            dossierGere.setTypesDocumentsAttendus(nouveaux);
                            dossierRepository.save(dossierGere);
                        }
                    }

                    // Activité propre à ce document : seulement si elle diffère de celle de son type et
                    // appartient à la même UO — sinon il suit simplement son type (null).
                    Long noeudDemande = request.getDocumentUploadDto().getPlanClassementNoeudId();
                    if (noeudDemande != null)
                    {
                        made.archive.classement.entite.PlanClassementNoeud noeud = planClassementNoeudRepository.findById(noeudDemande)
                            .orElseThrow(() -> new BusinessException("Activité introuvable : " + noeudDemande));
                        if (!noeud.getUniteOrganisationnelle().getId().equals(uo.getId()))
                        {
                            throw new BusinessException("Cette activité appartient au plan de classement d'une autre UO");
                        }
                        boolean identiqueAuType = typeDocument.getPlanClassementNoeud() != null
                            && typeDocument.getPlanClassementNoeud().getId().equals(noeud.getId());
                        document.setPlanClassementNoeud(identiqueAuType ? null : noeud);
                    }
                    else if (documentPrecedent != null && documentPrecedent.getPlanClassementNoeud() != null
                        && documentPrecedent.getTypeDocument().getId().equals(typeDocument.getId()))
                    {
                        // Nouvelle version d'un document classé à part : elle garde son classement.
                        document.setPlanClassementNoeud(documentPrecedent.getPlanClassementNoeud());
                    }

                    if (options.versionSignee())
                    {
                        // Même original papier : la copie signée est au même endroit, sans compter une place de plus.
                        document.setPhysicalLocation(documentPrecedent.getPhysicalLocation());
                    }
                    UUID physicalLocationId = request.getDocumentUploadDto().getPhysicalLocationId();
                    if (physicalLocationId != null)
                    {
                        document.setPhysicalLocation(
                            physicalLocationService.resolvePourRattachement(physicalLocationId, document));
                    }

                    // saveAndFlush (pas save) : force l'INSERT à partir
                    // immédiatement, pour que la violation de contrainte,
                    // s'il y en a une, remonte ICI et pas plus tard, hors de
                    // ce try/catch.
                    Document saved = documentRepository.saveAndFlush(document);

                    // Scellement de l'enregistrement par la clé HSM de l'archiviste — dans la même transaction que
                    // la création : le document n'existe jamais sans sa preuve. L'identifiant n'est connu qu'ici.
                    preuveIntegriteService.sceller(saved, aliasCle);

                    // Le prédécesseur n'est plus la version actuelle — bascule
                    // atomique avec la création de cette nouvelle version.
                    if (documentPrecedent != null)
                    {
                        documentPrecedent.setDerniereVersion(false);
                        documentRepository.save(documentPrecedent);
                        // Son libellé de version change ("Final" -> "Version N") : l'index suit, après le commit
                        // de cette transaction (rien n'est envoyé si la nouvelle version est finalement refusée).
                        meilisearchService.synchroniserDocument(documentPrecedent, null);
                    }

                    dataTypesToSave.forEach(dt -> dt.setDocument(saved));
                    dataTypeRepository.saveAll(dataTypesToSave);

                    if (options.dansLaTransaction() != null)
                    {
                        options.dansLaTransaction().accept(saved);
                    }
                    return saved;
                });
            }
            catch (DataIntegrityViolationException e)
            {
                cleanupOrphanedUpload(pdfAStorageKey);

                // Toute violation de contrainte DB atterrissait ici avec le même message
                // "document existe déjà" — y compris des violations SANS AUCUN RAPPORT avec
                // un doublon (ex. "value too long for type character varying(50)" sur titre),
                // ce qui a fait perdre un temps fou à diagnostiquer un faux "doublon" alors
                // que la vraie cause était ailleurs. On ne distingue le VRAI cas doublon
                // (contrainte uk_document_original_sha256_uo) que par son nom dans le message
                // Postgres — tout le reste remonte tel quel, honnêtement.
                Throwable racine = e;
                while (racine.getCause() != null && racine.getCause() != racine) racine = racine.getCause();
                String messageRacine = racine.getMessage() != null ? racine.getMessage() : "";

                if (messageRacine.contains("uk_document_original_sha256_uo"))
                {
                    log.warn("[Upload-Phase2] Course anti-doublon perdue pour {} (UO {}) : {}",
                        sessionData.originalSha256, uo.getId(), messageRacine);
                    throw new BusinessException(
                        "Ce document existe déjà en archive pour votre unité organisationnelle");
                }

                log.error("[Upload-Phase2] Violation de contrainte (pas un doublon) pour {} (UO {}) : {}",
                    sessionData.originalSha256, uo.getId(), messageRacine, e);
                throw new BusinessException(
                    "Erreur lors de l'enregistrement du document : " + messageRacine);
            }
            catch (BusinessException e)
            {
                cleanupOrphanedUpload(pdfAStorageKey);
                throw e;
            }
            catch (Exception e)
            {
                log.error("[Upload-Phase2] Échec de l'enregistrement en base : {}", e.getMessage(), e);
                cleanupOrphanedUpload(pdfAStorageKey);
                throw new BusinessException("Erreur lors de l'enregistrement du document", e);
            }
            log.info("[Upload-Phase2] Document créé : {} ({} métadonnée(s))",
                savedDocument.getId(), dataTypesToSave.size());

            // Manifeste des preuves dans le bucket verrouillé — seconde copie hors base (best-effort).
            manifestePreuveService.ecrire(savedDocument);

            // ── 10b. Notification "document ajouté" ─────────────────────────────
            // PUBLIC → tous les membres de l'UO ; PRIVE → seulement les membres
            // du groupe d'accès (pas toute l'UO, sinon on fuite l'existence d'un
            // document confidentiel à des gens qui n'y ont pas accès). Dans les
            // deux cas, les ADMIN globaux sont notifiés aussi. Best-effort, hors
            // transaction, comme les autres étapes ci-dessous.
            try
            {
                notifyDocumentAjoute(savedDocument);
            }
            catch (Exception e)
            {
                log.warn("[Upload-Phase2] Notification (best-effort) échouée pour {} : {}",
                    savedDocument.getId(), e.getMessage());
            }

            // ── 11. Horodatage RFC 3161 (TSA) ───────────────────────────────────
            // Soumis AVANT la génération de regex : les deux tâches partagent le même exécuteur (AsyncConfig) et la file
            // est servie dans l'ordre d'arrivée — l'horodatage, court et lié à la preuve, ne doit pas passer derrière
            // l'appel Ollama de ce même document. (Il peut encore attendre derrière des tâches Ollama d'AUTRES
            // documents si tous les threads sont pris ; la reprise des jetons manquants le rattrape alors.)
            // Même principe que la génération de regex juste en dessous :
            // le document est déjà entièrement archivé et signé, un TSA lent
            // ou injoignable ne doit plus jamais faire attendre le client —
            // voir HorodatageService.horodaterApresUpload (bean séparé, @Async,
            // recharge le document par id plutôt que de réutiliser savedDocument,
            // même raison que RegexGenerationService : un appel this.xxx()
            // contournerait silencieusement le proxy @Async).
            try
            {
                horodatageService.horodaterApresUpload(savedDocument.getId());
            }
            catch (Exception e)
            {
                log.warn("[Upload-Phase2] Déclenchement horodatage échoué pour {} : {}",
                    savedDocument.getId(), e.getMessage());
            }

            // ── 11b. GÉNÉRATION ou CORRECTION des regex ──────────────────────────
            // Asynchrone (voir RegexGenerationService) : hors transaction, hors
            // requête HTTP — le document est déjà archivé et signé juste
            // au-dessus, cet appel Ollama (jusqu'à ~1 minute) ne doit plus
            // jamais faire attendre le client, qui n'en a de toute façon pas
            // besoin pour CE document (seulement pour les FUTURS documents du
            // même type). Le déclenchement lui-même reste rapide (pas d'appel
            // réseau ici) ; toute erreur pendant la génération elle-même est
            // gérée à l'intérieur de RegexGenerationService.
            //
            // La combinaison "texte OCR + valeur connue" permet à Qwen de localiser
            // précisément le pattern au lieu d'inférer un pattern générique.
            //
            // Premier document du type → génération complète. Documents suivants
            // → correction ciblée uniquement des champs dont la suggestion
            // affichée divergeait de la valeur que l'utilisateur vient de
            // confirmer (voir RegexGenerationService.corrigerSiDivergence) : la
            // regex s'améliore avec l'usage au lieu de rester figée sur le tout
            // premier document, sans jamais retoucher un champ qui marche déjà.
            try
            {
                String extractedTextPourRegex = sessionData.extractedText;
                if (!options.versionSignee() && extractedTextPourRegex != null && !extractedTextPourRegex.isBlank()
                    && typeDocument.getMetaData() != null && !typeDocument.getMetaData().isEmpty())
                {
                    Map<String, String> fieldValues = request.getMetaDataValidated().stream()
                        .filter(dto -> dto.getValeur() != null && !dto.getValeur().isBlank())
                        .collect(Collectors.toMap(
                            FinalizeUploadRequestDto.MetaDataValueDto::getNom,
                            FinalizeUploadRequestDto.MetaDataValueDto::getValeur,
                            (existing, replacement) -> existing));

                    if (!typeDocument.hasRegexGenerated())
                    {
                        regexGenerationService.genererSiPremierUsage(
                            typeDocument.getId(), extractedTextPourRegex, fieldValues);
                    }
                    else
                    {
                        regexGenerationService.corrigerSiDivergence(
                            typeDocument.getId(), extractedTextPourRegex,
                            sessionData.suggestions, fieldValues);
                    }
                }
            }
            catch (Exception e)
            {
                log.warn("[Upload-Phase2] Déclenchement génération/correction regex échoué pour le type {} : {}",
                    typeDocument.getId(), e.getMessage());
            }

            // ── 12. Enregistrement OCR + Meilisearch ────────────────────────────
            // sessionData.extractedText est DÉJÀ calculé depuis la Phase 1
            // (ocr-preview) — on l'enregistre tel quel plutôt que de
            // retélécharger/déchiffrer/re-OCRiser le PDF/A pour rien. Hors
            // transaction et best-effort, même raisonnement qu'au-dessus.
            String extractedText = sessionData.extractedText;
            try
            {
                extractedText = ocrService.recordExtractedText(savedDocument, sessionData.extractedText);
            }
            catch (Exception e)
            {
                log.warn("[Upload-Phase2] Enregistrement OCR (best-effort) échoué pour {} : {}",
                    savedDocument.getId(), e.getMessage());
            }

            boolean hasExtractedText = extractedText != null && !extractedText.isBlank();
            if (hasExtractedText || !dataTypesToSave.isEmpty())
            {
                meilisearchService.indexDocument(
                    savedDocument,
                    hasExtractedText ? extractedText : null,
                    dataTypesToSave);
            }

            auditLogService.log(uploadedBy,
                documentPrecedent != null ? AuditAction.DOCUMENT_NOUVELLE_VERSION : AuditAction.DOCUMENT_UPLOAD_REUSSI,
                AuditCible.DOCUMENT, savedDocument.getId().toString(), uo.getId(),
                (documentPrecedent != null
                    ? "Nouvelle version (v" + nouvelleVersion + ") de " + typeDocument.getNom()
                    : "Upload de " + typeDocument.getNom())
                    + " par " + uploadedBy.getEmail()
                    // L'empreinte entre dans la chaîne du journal, donc dans ses scellements horodatés.
                    + " — SHA-256 PDF/A : " + savedDocument.getPdfaSha256(),
                true);

            // ── 14. Résultat ───────────────────────────────────────────────────
            return DocumentUploadResultDto.builder()
                .documentId(savedDocument.getId())
                .status(savedDocument.getStatus())
                .pdfaSha256(savedDocument.getPdfaSha256())
                .originalSha256(savedDocument.getOriginalSha256())
                .storageKey(savedDocument.getStorageKey())
                .version(savedDocument.getVersion())
                .versionLabel(DocumentVersionLabels.compute(savedDocument))
                .metaDataSuggestions(new LinkedHashMap<>())
                .build();
        }
        catch (BusinessException e)
        {
            logEchecUpload(request, e.getMessage());
            throw e;
        }
        catch (Exception e)
        {
            log.error("[Upload-Phase2] Erreur : {}", e.getMessage(), e);
            logEchecUpload(request, e.getMessage());
            throw new BusinessException(
                "Erreur lors de la finalisation : " + e.getMessage(), e);
        }
    }

    /**
     * Journalise un échec d'upload — best-effort et blindé indépendamment de
     * AuditLogService.log() : on est déjà dans un chemin d'erreur, la journalisation
     * ne doit surtout pas masquer l'exception métier réelle en train d'être relancée.
     */
    private void logEchecUpload(FinalizeUploadRequestDto request, String raison)
    {
        try
        {
            UUID uploadedById = request.getDocumentUploadDto() != null
                ? request.getDocumentUploadDto().getUploadedById() : null;
            User uploadedBy = uploadedById != null
                ? userRepository.findById(uploadedById).orElse(null) : null;

            // Sans ça, un échec d'upload reste invisible pour tout ADMIN_UO, même pour
            // un membre de sa propre UO (un IN SQL ne matche jamais une valeur NULL).
            Long uoId = uploadedBy != null
                ? uniteOrganisationnelleService.getUOActuelleUser(uploadedBy.getId())
                    .map(UniteOrganisationnelleDto::getId).orElse(null)
                : null;

            auditLogService.log(uploadedBy, AuditAction.DOCUMENT_UPLOAD_ECHOUE,
                AuditCible.DOCUMENT, null, uoId, "Échec d'upload : " + raison, false);
        }
        catch (Exception ignored)
        {
            // best-effort
        }
    }

    /**
     * Best-effort : supprime le PDF/A déjà uploadé sur MinIO quand
     * l'enregistrement en base échoue après coup (course anti-doublon
     * perdue, ou toute autre erreur pendant la transaction courte) — sinon
     * il reste orphelin, jamais référencé par aucun Document.
     */
    private void cleanupOrphanedUpload(String pdfAStorageKey)
    {
        try
        {
            // Garde-fou intégré (voir DocumentRetentionService) : puisque l'insert
            // Document a échoué, cette clé n'est référencée par aucune ligne — la
            // suppression procède normalement. Si jamais elle l'était (ne devrait
            // jamais arriver ici), elle serait refusée plutôt que d'effacer un
            // fichier encore utile.
            documentRetentionService.supprimerFichierMinioSiOrphelin(
                pdfAStorageKey, "[Upload-Phase2] nettoyage après échec d'enregistrement");
        }
        catch (Exception cleanupError)
        {
            log.warn("[Upload-Phase2] Nettoyage MinIO orphelin échoué pour {} : {}",
                pdfAStorageKey, cleanupError.getMessage());
        }
    }

    /**
     * PUBLIC : notifie tous les membres de l'UO propriétaire.
     * PRIVE  : notifie seulement les membres du groupe d'accès (les seuls à
     *          pouvoir voir ce document) — jamais toute l'UO.
     * Dans les deux cas, les ADMIN globaux sont notifiés en plus.
     */
    private void notifyDocumentAjoute(Document document)
    {
        List<User> destinataires = new ArrayList<>();

        if (document.getAccess() == TypeAccess.PRIVE)
        {
            if (document.getGroupe() != null && document.getGroupe().getMembres() != null)
            {
                destinataires.addAll(document.getGroupe().getMembres());
            }
        }
        else
        {
            destinataires.addAll(
                userRepository.findByUniteOrganisationnelleId(document.getUniteOrganisationnelle().getId()));
        }

        destinataires.addAll(userRepository.findByRoleName(Role_Name.ADMIN));

        notificationService.notifier(destinataires, NotificationType.DOCUMENT_AJOUTE,
            "Un nouveau document \"" + document.getTitre() + "\" a été ajouté dans l'unité organisationnelle \""
                + document.getUniteOrganisationnelle().getNom() + "\".");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Génération regex — Phase 2 — voir RegexGenerationService (asynchrone,
    // extrait de cette classe pour permettre @Async, qui repose sur un proxy
    // AOP contourné par un auto-appel — voir sa Javadoc).
    // ─────────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private List<DataType> validateAndBuildDataTypes(
        List<FinalizeUploadRequestDto.MetaDataValueDto> metaDataValidated,
        TypeDocument typeDocument)
    {
        List<DataType>  dataTypesToSave  = new ArrayList<>();
        List<String>    validationErrors = new ArrayList<>();

        Map<String, MetaData> expectedMetaDataMap = typeDocument.getMetaData().stream()
            .collect(Collectors.toMap(MetaData::getNom, m -> m));

        for (FinalizeUploadRequestDto.MetaDataValueDto metaDto : metaDataValidated)
        {
            try
            {
                MetaData expectedMeta = expectedMetaDataMap.get(metaDto.getNom());
                if (expectedMeta == null)
                {
                    validationErrors.add("Champ introuvable : " + metaDto.getNom());
                    continue;
                }

                String valeur = metaDto.getValeur();

                if (expectedMeta.getObligatoire() && (valeur == null || valeur.isBlank()))
                {
                    validationErrors.add(
                        "Le champ '" + expectedMeta.getNom() + "' est obligatoire");
                    continue;
                }

                DataType dataType = new DataType();
                dataType.setValeur(valeur);
                dataType.setMetaData(expectedMeta);
                dataTypesToSave.add(dataType);
            }
            catch (Exception e)
            {
                log.error("[Validation] Erreur inattendue pour {} : {}",
                          metaDto.getNom(), e.getMessage());
                validationErrors.add("Erreur technique pour " + metaDto.getNom());
            }
        }

        if (!validationErrors.isEmpty())
        {
            String msg = String.join(" | ", validationErrors);
            log.warn("[Validation] {} erreur(s) : {}", validationErrors.size(), msg);
            throw new BusinessException("Validation des métadonnées échouée : " + msg);
        }

        log.info("[Validation] Toutes les metadonnees sont valides");
        return dataTypesToSave;
    }
}