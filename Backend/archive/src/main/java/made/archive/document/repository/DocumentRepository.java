package made.archive.document.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.document.entite.TypeAccess;
import made.archive.integrite.service.FeuilleDocument;

public interface DocumentRepository extends JpaRepository<Document, UUID>, JpaSpecificationExecutor<Document>
{
    Optional<Document> findDocumntByTitre(String titre);

    /**
     * Charge uploadedBy en EAGER (LEFT JOIN FETCH) en plus du document lui-même —
     * utilisé par HorodatageService.horodaterApresUpload, volontairement PAS
     * @Transactional (voir sa Javadoc) : sans ce JOIN FETCH, doc.getUploadedBy()
     * (FetchType.LAZY sur Document, nécessaire pour notifier un échec d'horodatage)
     * lèverait une LazyInitializationException une fois la session fermée.
     */
    @Query("SELECT d FROM Document d LEFT JOIN FETCH d.uploadedBy WHERE d.id = :id")
    Optional<Document> findByIdWithUploadedBy(@Param("id") UUID id);

    List<Document> findByTypeDocument_Id(Long id);

    /**
     * IDs seulement (pas l'entité complète) — utilisé par
     * FixityCheckTriggerService pour un déclenchement manuel scopé par type(s),
     * avant de déléguer à FixityCheckService.verifyDocumentsByIds (qui, lui,
     * recharge chaque Document individuellement au moment de le vérifier).
     */
    @Query("SELECT d.id FROM Document d WHERE d.typeDocument.id IN :typeIds")
    List<UUID> findIdsByTypeDocumentIdIn(@Param("typeIds") Collection<Long> typeIds);

    /** Même usage que ci-dessus, scopé par UO(s) — voir FixityCheckTriggerService. */
    @Query("SELECT d.id FROM Document d WHERE d.uniteOrganisationnelle.id IN :uoIds")
    List<UUID> findIdsByUniteOrganisationnelleIdIn(@Param("uoIds") Collection<Long> uoIds);

    /** Taille d'un périmètre de contrôle manuel, SANS charger les identifiants (plafond par demande). */
    @Query("SELECT COUNT(d) FROM Document d WHERE d.typeDocument.id IN :typeIds")
    long compterParTypes(@Param("typeIds") Collection<Long> typeIds);

    @Query("SELECT COUNT(d) FROM Document d WHERE d.uniteOrganisationnelle.id IN :uoIds")
    long compterParUnites(@Param("uoIds") Collection<Long> uoIds);

    /**
     * Même usage, périmètre "TOUT" — délibérément SANS filtre de statut ici
     * (contrairement à findAllIdsNonSupprimes ci-dessous, pensé pour
     * Meilisearch) : verifyAndSave (FixityCheckService) sait déjà écarter
     * CORRUPTED/DELETED lui-même (MISSING est volontairement revérifié), pas la peine de dupliquer cette règle ici.
     */
    @Query("SELECT d.id FROM Document d")
    List<UUID> findAllIds();

    /**
     * Tous les IDs de documents "vivants et normalement recherchables" — la
     * seule vérité sur ce qui a le droit de rester indexé dans Meilisearch.
     * Exclut DELETED (tombstoné) ET CORBEILLE (mis de côté volontairement,
     * ne doit plus remonter en recherche tant qu'il n'est pas restauré).
     * Utilisé par DocumentRetentionService.resynchroniserMeilisearch() pour
     * retrouver et nettoyer les entrées fantômes.
     */
    @Query("SELECT d.id FROM Document d WHERE d.status NOT IN "
        + "(made.archive.document.entite.DocumentStatus.DELETED, made.archive.document.entite.DocumentStatus.CORBEILLE)")
    List<UUID> findAllIdsNonSupprimes();

    /**
     * IDs des documents d'un type, hors statuts donnés — pour répercuter dans Meilisearch un changement qui touche
     * tous les documents du type (voir TypeDocumentService.renommerTypeDocument).
     */
    @Query("SELECT d.id FROM Document d WHERE d.typeDocument.id = :typeId AND d.status NOT IN :statuts")
    List<UUID> findIdsByTypeDocumentIdAndStatusNotIn(@Param("typeId") Long typeId,
                                                     @Param("statuts") Collection<DocumentStatus> statuts);

    @Query("SELECT d FROM Document d WHERE d.typeDocument.id = :typeDocumentId")
    List<Document> findByTypeDocumentId(@Param("typeDocumentId") Long typeDocumentId);

    @Query("SELECT d FROM Document d WHERE d.access = :accessType")
    List<Document> findDocumentsByAccessType(@Param("accessType") TypeAccess accessType);

    /**
     * Détection de doublons — fichier source identique, scopée par UO.
     * Deux UO différentes peuvent archiver le même fichier source sans conflit ;
     * une même UO ne peut l'archiver qu'une seule fois, quel que soit le type
     * de document choisi (voir la contrainte unique original_sha256 + uo_id).
     */
    boolean existsByOriginalSha256AndUniteOrganisationnelle_Id(String originalSha256, Long uoId);

    /** Ce fichier attend déjà une signature obligatoire (ou une correction) dans l'unité : il n'est pas encore dans "documents". */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM demandes_signature d WHERE d.obligatoire AND d.original_sha256 = :empreinte "
        + "AND d.uo_id = :uoId AND d.statut IN ('EN_ATTENTE','EN_COURS','A_CORRIGER'))", nativeQuery = true)
    boolean existeDepotEnAttenteDeSignature(@Param("empreinte") String empreinte, @Param("uoId") Long uoId);

    /** Le document déjà archivé avec ce fichier source dans l'unité (au plus un : contrainte unique original_sha256 + uo_id). */
    Optional<Document> findByOriginalSha256AndUniteOrganisationnelle_Id(String originalSha256, Long uoId);

    /**
     * Détection d'un document SIMILAIRE (pas forcément identique) — même texte
     * OCR normalisé, scopée par UO, voir Document.texteNormaliseSha256 pour
     * pourquoi ce n'est PAS une contrainte unique comme originalSha256 ci-dessus
     * (juste un avertissement, jamais un blocage). List (pas exists/boolean) :
     * l'appelant (DocumentOcrService) a besoin du/des document(s) lui-même
     * pour résoudre sa visibilité pour l'utilisateur courant avant d'afficher
     * quoi que ce soit.
     */
    List<Document> findByTexteNormaliseSha256AndUniteOrganisationnelle_Id(String texteNormaliseSha256, Long uoId);

    /**
     * Vérification défensive — PDF/A identique.
     * Utilisé en Phase 2 uniquement.
     */
    boolean existsByPdfaSha256(String pdfaSha256);

    /**
     * Un document ACTIF référence-t-il encore cette clé de stockage MinIO ?
     * Utilisé comme garde-fou avant toute suppression physique — voir
     * DocumentRetentionService.supprimerFichierMinioSiOrphelin(). Exclut DELETED :
     * un document déjà "tombstoné" (voir DocumentRetentionService) a par définition
     * plus besoin de son fichier — c'est justement le passage à ce statut qui doit
     * déclencher la suppression, pas l'empêcher.
     */
    boolean existsByStorageKeyAndStatusNot(String storageKey, DocumentStatus status);

    /**
     * Compte les documents par type pour un utilisateur donné — exclut les
     * tombstonés (DELETED) ET ceux en CORBEILLE (mis de côté volontairement,
     * ne doivent plus compter dans les dossiers de "Mes documents" tant
     * qu'ils n'ont pas été restaurés).
     * Retourne [typeDocumentId, typeDocumentNom, count].
     */
    @Query("SELECT d.typeDocument.id, d.typeDocument.nom, COUNT(d) " +
           "FROM Document d " +
           "WHERE d.uploadedBy.id = :userId AND d.status NOT IN ('DELETED', 'CORBEILLE') " +
           "GROUP BY d.typeDocument.id, d.typeDocument.nom " +
           "ORDER BY COUNT(d) DESC")
    List<Object[]> countDocumentsByTypeForUser(@Param("userId") UUID userId);

    /**
     * Recherche les documents d'un utilisateur pour un type donné, paginés —
     * exclut DELETED et CORBEILLE (voir findAllIdsNonSupprimes).
     */
    Page<Document> findByUploadedByIdAndTypeDocumentIdAndStatusNotIn(
        UUID uploadedById, Long typeDocumentId, Collection<DocumentStatus> statutsExclus,
        Pageable pageable);

    /**
     * Recherche les documents d'un utilisateur par leurs IDs (pour recherche
     * Meilisearch) — exclut DELETED et CORBEILLE.
     */
    List<Document> findByIdInAndUploadedByIdAndStatusNotIn(
        List<UUID> ids, UUID uploadedById, Collection<DocumentStatus> statutsExclus);

    /**
     * Liste tous les documents d'un utilisateur, paginés — exclut DELETED et CORBEILLE.
     */
    Page<Document> findByUploadedByIdAndStatusNotIn(
        UUID uploadedById, Collection<DocumentStatus> statutsExclus,
        Pageable pageable);

    /**
     * Documents dont la durée de rétention est dépassée et pas encore mis de
     * côté — voir DocumentRetentionService.purgeExpiredDocuments, qui les
     * envoie à la corbeille (même délai de grâce unifié que la corbeille
     * manuelle, voir DocumentService.DELAI_GRACE_CORBEILLE_JOURS) plutôt que
     * de les purger immédiatement. CORBEILLE exclu ici (avec DELETED) :
     * un document déjà en corbeille — qu'il y soit arrivé manuellement ou
     * pour cette même raison — suit désormais sa propre échéance
     * (suppressionPrevueLe, voir findByStatusAndSuppressionPrevueLeLessThanEqual
     * ci-dessous), pas une seconde fois celle-ci.
     */
    List<Document> findByRetentionUntilLessThanEqualAndStatusNotIn(
        LocalDate date, Collection<DocumentStatus> statutsExclus);

    /**
     * Documents en CORBEILLE dont le délai de grâce (voir
     * DocumentService.DELAI_GRACE_CORBEILLE_JOURS) est atteint — qu'ils y
     * soient arrivés manuellement (DocumentService.envoyerCorbeille) ou
     * automatiquement en fin de rétention (DocumentRetentionService).
     */
    List<Document> findByStatusAndSuppressionPrevueLeLessThanEqual(
        DocumentStatus status, LocalDate date);

    /** Un document est-il classé EXPLICITEMENT dans cette activité (exception à celle de son type) ? */
    boolean existsByPlanClassementNoeud_Id(Long noeudId);

    /**
     * Nombre de documents (TOUS statuts, pierres tombales comprises : elles gardent leur classement) dont l'activité
     * EFFECTIVE — la leur si elle est précisée, sinon celle de leur type — figure parmi ces activités.
     */
    @Query("SELECT COUNT(d) FROM Document d LEFT JOIN d.planClassementNoeud dn LEFT JOIN d.typeDocument t " +
           "LEFT JOIN t.planClassementNoeud tn WHERE dn.id IN :ids OR (dn.id IS NULL AND tn.id IN :ids)")
    long compterDocumentsDansActivites(@Param("ids") Collection<Long> ids);

    /** [activité effective, nombre de documents] pour une UO — un seul SELECT groupé. */
    @Query("SELECT COALESCE(dn.id, tn.id), COUNT(d) FROM Document d LEFT JOIN d.planClassementNoeud dn " +
           "LEFT JOIN d.typeDocument t LEFT JOIN t.planClassementNoeud tn " +
           "WHERE d.uniteOrganisationnelle.id = :uoId AND COALESCE(dn.id, tn.id) IS NOT NULL " +
           "GROUP BY COALESCE(dn.id, tn.id)")
    List<Object[]> countDocumentsParActivitePourUo(@Param("uoId") Long uoId);

    /** Pierres tombales dont le procès-verbal d'élimination n'a pas encore été généré. */
    List<Document> findByStatusAndElimineLeIsNotNullAndProcesVerbalIdIsNull(DocumentStatus status);

    /** Documents d'un type système (procès-verbaux), hors tombes : voir ProcesVerbalEliminationService. */
    List<Document> findByTypeDocumentSystemeTrueAndStatusNot(DocumentStatus status);

    /** Documents dont la suppression est prévue dans la fenêtre [from, to] — alertes "suppression imminente". */
    List<Document> findByStatusAndSuppressionPrevueLeBetween(
        DocumentStatus status, LocalDate from, LocalDate to);

    /**
     * Documents dont l'horodatage RFC 3161 a échoué (ou n'a jamais été
     * tenté) à l'upload — voir HorodatageService (best-effort) et
     * HorodatageRetryScheduler (reprise différée). DELETED/CORBEILLE
     * exclus : inutile de retenter l'horodatage d'un document qui n'est
     * plus normalement consultable.
     *
     * uploadedBy chargé en EAGER (LEFT JOIN FETCH) : HorodatageService.retenterEchecs
     * n'est volontairement PAS @Transactional (voir sa Javadoc) — sans ce JOIN
     * FETCH, y accéder pour la notification de succès après la fermeture de la
     * session lèverait une LazyInitializationException (uploadedBy est
     * FetchType.LAZY sur Document).
     */
    @Query("SELECT d FROM Document d LEFT JOIN FETCH d.uploadedBy "
        + "WHERE d.horodatageToken IS NULL AND d.status NOT IN :statutsExclus")
    List<Document> findByHorodatageTokenIsNullAndStatusNotIn(
        @Param("statutsExclus") List<DocumentStatus> statutsExclus);

    /**
     * Compte les documents d'un dossier par type — sert à calculer la checklist
     * "types de documents attendus" (voir Dossier.typesDocumentsAttendus).
     * Retourne [typeDocumentId, count].
     */
    @Query("SELECT d.typeDocument.id, COUNT(d) " +
           "FROM Document d " +
           "WHERE d.dossier.id = :dossierId AND d.status != 'DELETED' " +
           "GROUP BY d.typeDocument.id")
    List<Object[]> countDocumentsByTypeForDossier(@Param("dossierId") Long dossierId);

    /**
     * Un dossier est "vide" (donc supprimable) s'il n'a AUCUN document
     * rattaché — même s'il a des types de documents attendus déclarés sans
     * document fourni, ça compte comme vide.
     */
    boolean existsByDossierId(Long dossierId);

    /** Au moins un document (tout statut, pierres tombales comprises) dans l'un de ces dossiers — branche verrouillée. */
    boolean existsByDossierIdIn(Collection<Long> dossierIds);

    /** Dossiers d'une UO qui contiennent directement au moins un document — pour marquer les branches verrouillées. */
    @Query("SELECT DISTINCT d.dossier.id FROM Document d WHERE d.dossier IS NOT NULL AND d.uniteOrganisationnelle.id = :uoId")
    List<Long> findDossierIdsAvecDocumentsPourUo(@Param("uoId") Long uoId);

    /**
     * Tous les documents (vivants ou non) d'un dossier — utilisé par
     * DossierService.modifierAcces pour faire suivre PUBLIC↔PRIVÉ aux
     * documents qui partagent encore le GroupeAccess du dossier (jamais ceux
     * qui ont leur propre confidentialité indépendante, voir sa Javadoc).
     */
    List<Document> findByDossierId(Long dossierId);

    /**
     * Un emplacement physique est "vide" (donc supprimable, ou son type
     * modifiable — voir PhysicalLocationService) s'il n'a aucun document
     * VIVANT rattaché ; un document déjà tombstoné (DELETED) ne compte pas,
     * il n'occupe plus réellement l'emplacement.
     */
    boolean existsByPhysicalLocationIdAndStatusNot(UUID physicalLocationId, DocumentStatus status);

    /**
     * Nombre de documents VIVANTS rattachés à un emplacement précis — capacité
     * (PhysicalLocationService.resolvePourRattachement/definirCapacite) et
     * affichage du taux d'occupation (toDto).
     */
    long countByPhysicalLocationIdAndStatusNot(UUID physicalLocationId, DocumentStatus status);

    /**
     * Même compte que ci-dessus, mais groupé pour PLUSIEURS emplacements en un
     * seul aller-retour — utilisé par PhysicalLocationService.getArbre pour
     * annoter tout l'arbre d'une UO sans une requête par nœud (N+1). Chaque
     * Object[] est {physicalLocationId (UUID), total (Long)} ; un emplacement
     * sans aucun document n'apparaît simplement pas dans le résultat (compter
     * 0 par défaut côté appelant).
     */
    @Query("SELECT d.physicalLocation.id, COUNT(d) FROM Document d "
        + "WHERE d.physicalLocation.id IN :locationIds AND d.status <> :statutExclu "
        + "GROUP BY d.physicalLocation.id")
    List<Object[]> countDocumentsGroupedByPhysicalLocation(
        @Param("locationIds") Collection<UUID> locationIds, @Param("statutExclu") DocumentStatus statutExclu);

    /** Ce qu'un emplacement contient, par type de document : {nom du type, nombre} — voir PhysicalLocationService.getContenu. */
    @Query("SELECT t.nom, COUNT(d) FROM Document d JOIN d.typeDocument t "
        + "WHERE d.physicalLocation.id = :locationId AND d.status <> :statutExclu "
        + "GROUP BY t.nom ORDER BY COUNT(d) DESC, t.nom")
    List<Object[]> countDocumentsParTypePourEmplacement(
        @Param("locationId") UUID locationId, @Param("statutExclu") DocumentStatus statutExclu);

    /** Ce qu'un emplacement contient, par dossier : {identifiant du dossier, nombre} (documents sans dossier ignorés). */
    @Query("SELECT d.dossier.id, COUNT(d) FROM Document d "
        + "WHERE d.physicalLocation.id = :locationId AND d.status <> :statutExclu AND d.dossier IS NOT NULL "
        + "GROUP BY d.dossier.id ORDER BY COUNT(d) DESC")
    List<Object[]> countDocumentsParDossierPourEmplacement(
        @Param("locationId") UUID locationId, @Param("statutExclu") DocumentStatus statutExclu);

    /**
     * Nombre de documents VIVANTS (non tombstonés) d'un type — utilisé pour
     * savoir si un document dont on corrige les métadonnées est le SEUL
     * document de son type (auquel cas les regex d'extraction, générées à
     * partir de lui seul, sont invalidées automatiquement — voir
     * DocumentService.modifierMetaData).
     */
    long countByTypeDocument_IdAndStatusNot(Long typeDocumentId, DocumentStatus status);

    /**
     * Toute la chaîne de versions d'un document, racine incluse — la racine
     * (v1) ne pointe pas vers elle-même (documentRacine == null), donc elle
     * n'est retrouvée qu'en comparant aussi sur id. Triée par version
     * croissante (v1 → ... → Final).
     */
    @Query("SELECT d FROM Document d " +
           "WHERE d.documentRacine.id = :racineId OR d.id = :racineId " +
           "ORDER BY d.version ASC")
    List<Document> findChaineVersions(@Param("racineId") UUID racineId);

    /**
     * Documents d'une ou plusieurs UO, pour l'export administratif (voir
     * DocumentExportService) — délimite seulement le périmètre UO, exclut
     * toujours DELETED et CORBEILLE si demandé. Le filtrage par visibilité
     * (public / privé dont l'appelant est membre) est fait ENSUITE, en
     * mémoire, par DocumentExportService — pas ici, cette requête est la
     * même que fetch_documents_for_uo_ids dans l'ancien script d'export.
     */
    @Query("SELECT d FROM Document d " +
           "WHERE d.uniteOrganisationnelle.id IN :uoIds AND d.status NOT IN :statutsExclus " +
           "ORDER BY d.uniteOrganisationnelle.nom, d.titre")
    List<Document> findForExport(@Param("uoIds") Collection<Long> uoIds,
                                  @Param("statutsExclus") Collection<DocumentStatus> statutsExclus);

    /**
     * Projection dédiée à l'export administratif (DocumentExportGenerationService)
     * — PAS "SELECT d FROM Document d" : charger l'entité complète matérialise
     * aussi horodatageToken, inutile ici. Historiquement motivé par le mapping
     * Postgres de ce champ en Large Object (@Lob sur byte[]), dont la lecture
     * exigeait une transaction explicite — absente de ce traitement @Async
     * ("Large Objects may not be used in auto-commit mode", constaté en
     * conditions réelles). horodatageToken est désormais en bytea (voir
     * Document.horodatageToken et schema.sql), donc cette contrainte précise
     * n'existe plus, mais la projection reste volontairement étroite : cette
     * requête ne sélectionne que les colonnes réellement utiles au
     * ZIP/manifeste, en une seule requête (pas de lazy loading a posteriori
     * nécessaire).
     */
    @Query("SELECT new made.archive.document.dto.DocumentExportRow(" +
           "d.id, d.titre, d.storageKey, d.access, d.status, d.createAt, " +
           "d.uniteOrganisationnelle.id, d.uniteOrganisationnelle.nom, " +
           "d.typeDocument.nom, p.nom, p.id, COALESCE(dn.id, n.id), " +
           "d.pdfaSha256, d.originalSha256, d.pkiSignature, d.horodatageToken, d.horodatageDate, " +
           "d.retentionUntil, d.typeDocument.retention.retentionYears, d.typeDocument.retention.sortFinal, pl.id) " +
           // LEFT JOIN explicite sur dossier (nullable) : une navigation par
           // point (d.dossier.nom) génère un INNER JOIN implicite en JPQL,
           // qui aurait exclu silencieusement tout document sans dossier —
           // constaté en conditions réelles (export d'1 document sans
           // dossier revenant vide). uniteOrganisationnelle/typeDocument
           // sont non-nullables (nullable=false sur Document), la navigation
           // par point y reste sans risque.
           "FROM Document d LEFT JOIN d.dossier p LEFT JOIN d.typeDocument t LEFT JOIN t.planClassementNoeud n LEFT JOIN d.planClassementNoeud dn LEFT JOIN d.physicalLocation pl " +
           "WHERE d.id IN :ids")
    List<made.archive.document.dto.DocumentExportRow> findAllByIdPourExport(@Param("ids") Collection<UUID> ids);

    // ── Preuves d'intégrité (voir service.integrite) ───────────────────────────────────────────────────────

    /** Identifiants des documents jamais scellés (rattrapage — voir ScellementRattrapageService). */
    @Query("SELECT d.id FROM Document d WHERE d.signatureEnregistrement IS NULL")
    List<UUID> findIdsASceller();

    /** Documents jamais scellés (créés avant le scellement des enregistrements) — par lots, pour le rattrapage. */
    Page<Document> findBySignatureEnregistrementIsNull(Pageable pageable);

    /** Feuilles (id + empreintes + signature) des documents scellés pas encore ancrés, pour le prochain ancrage. */
    @Query("""
        SELECT new made.archive.integrite.service.FeuilleDocument(d.id, d.pdfaSha256, d.originalSha256, d.signatureEnregistrement)
        FROM Document d WHERE d.ancrageId IS NULL AND d.signatureEnregistrement IS NOT NULL""")
    List<FeuilleDocument> findFeuillesAAncrer();

    /** Feuilles des documents d'un lot d'ancrage, telles qu'elles sont AUJOURD'HUI en base. */
    @Query("""
        SELECT new made.archive.integrite.service.FeuilleDocument(d.id, d.pdfaSha256, d.originalSha256, d.signatureEnregistrement)
        FROM Document d WHERE d.ancrageId = :ancrageId""")
    List<FeuilleDocument> findFeuillesParAncrage(@Param("ancrageId") Long ancrageId);

    @Modifying
    @Query("UPDATE Document d SET d.ancrageId = :ancrageId WHERE d.id IN :ids AND d.ancrageId IS NULL")
    int rattacherAncrage(@Param("ancrageId") Long ancrageId, @Param("ids") Collection<UUID> ids);
}