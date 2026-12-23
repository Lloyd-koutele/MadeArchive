CREATE UNIQUE INDEX IF NOT EXISTS uk_membre_uo_user_actif
ON membres_uo (user_id)
WHERE actif = true;

-- fixity_check_results.checked_at : DATE → TIMESTAMPTZ. Hibernate ddl-auto=update
-- n'altère jamais le type d'une colonne EXISTANTE (seulement les ajouts) — sans
-- cette migration explicite, l'entité passée en Instant échouerait à l'écriture
-- ("column checked_at is of type date but expression is of type timestamp").
-- Idempotent : reconvertir une colonne déjà timestamptz est un no-op, sûr à
-- rejouer à chaque démarrage comme le reste de ce fichier. Nécessaire pour
-- distinguer "vérifié il y a 2h" de "vérifié il y a 20h" (dédoublonnage des
-- déclenchements manuels du contrôle d'intégrité, voir FixityCheckAsyncExecutor)
-- — une simple date ne le permettait pas.
ALTER TABLE fixity_check_results
    ALTER COLUMN checked_at TYPE timestamptz USING checked_at::timestamptz;

-- documents.horodatage_token : oid → bytea. La migration elle-même est un
-- bloc PL/pgSQL (DO $$ ... $$), PAS ici : Spring découpe schema.sql en
-- statements sur chaque ";" sans comprendre le dollar-quoting Postgres, donc
-- un bloc DO contenant des ";" internes (DECLARE, boucles) y est tronqué au
-- premier ";" rencontré ("Unterminated dollar quote", constaté en conditions
-- réelles) — voir HorodatageTokenMigrationRunner (exécuté après ce fichier,
-- via JdbcTemplate.execute en un seul appel JDBC, jamais reparsé par Spring).

-- Régénérée le 09/2026 (rename Projet→Dossier + LoginAttemptService +
-- LLM/Horodatage optionnels) — voir AuditAction.java, seule source de
-- vérité : cette liste DOIT être recopiée ici à chaque ajout/renommage de
-- valeur (Hibernate ddl-auto=update crée cette contrainte UNE FOIS, jamais
-- resynchronisée automatiquement ensuite — voir commentaire au-dessus de
-- notifications_type_check).
ALTER TABLE journal_audit DROP CONSTRAINT IF EXISTS journal_audit_action_check;
ALTER TABLE journal_audit ADD CONSTRAINT journal_audit_action_check CHECK (action::text = ANY (ARRAY[
    'LOGIN_REUSSI','LOGIN_ECHOUE','LOGOUT','TOKEN_RAFRAICHI','SESSION_INVALIDEE','CONNEXION_DEVERROUILLEE',
    'UTILISATEUR_CREE','UTILISATEUR_MODIFIE','UTILISATEUR_BLOQUE','UTILISATEUR_REACTIVE',
    'UTILISATEUR_SUPPRESSION_DEMANDEE','UTILISATEUR_SUPPRESSION_ANNULEE','UTILISATEUR_SUPPRIME','PROFIL_MODIFIE',
    'UO_CREEE','UO_MODIFIEE','UO_SUPPRIMEE','UO_RACINE_CHANGEE','UO_MEMBRE_AJOUTE','UO_MEMBRE_RETIRE','UO_MEMBRE_TRANSFERE',
    'DOCUMENT_UPLOAD_REUSSI','DOCUMENT_UPLOAD_ECHOUE','DOCUMENT_NOUVELLE_VERSION','DOCUMENT_CORRUPTION_DETECTEE','DOCUMENT_INTROUVABLE','DOCUMENT_RETROUVE',
    'DOCUMENT_SUPPRESSION_PLANIFIEE','DOCUMENT_PLACE_CORBEILLE','DOCUMENT_RESTAURE_CORBEILLE','DOCUMENT_SUPPRIME_DEFINITIVEMENT',
    'DOCUMENT_CONSULTE','DOCUMENT_TELECHARGE','DOCUMENT_RECHERCHE','DOCUMENT_VERIFICATION_PUBLIQUE',
    'GROUPE_MEMBRE_AJOUTE','GROUPE_MEMBRE_RETIRE',
    'TYPE_DOCUMENT_CREE','TYPE_DOCUMENT_MODIFIE','TYPE_DOCUMENT_REGEX_REINITIALISEE','TYPE_DOCUMENT_REGEX_MODIFIEE','TYPE_DOCUMENT_SUPPRIME',
    'DOSSIER_CREE','DOSSIER_MODIFIE','DOSSIER_TYPES_AJOUTES','DOSSIER_TYPE_RETIRE','DOSSIER_SUPPRIME','DOSSIER_ACCES_MODIFIE','DOSSIER_DEPLACE',
    'ATTESTATION_GENEREE','ATTESTATION_CONSULTEE_PUBLIQUEMENT','ATTESTATION_PURGEE',
    'LOCATION_CREEE','LOCATION_MODIFIEE','LOCATION_TYPE_CHANGE','LOCATION_DESACTIVEE','LOCATION_REACTIVEE','LOCATION_SUPPRIMEE','LOCATION_DEPLACEE',
    'DOCUMENT_EMPLACEMENT_MODIFIE','DOCUMENT_METADATA_MODIFIEE','DOCUMENT_DOSSIER_MODIFIE','DOCUMENT_ACCES_MODIFIE',
    'EXPORT_DOCUMENTS_DEMANDE','EXPORT_DOCUMENTS_PRIVES_INCLUS','EXPORT_TELECHARGE',
    'FIXITY_CHECK_DEMANDE',
    'CHAINE_AUDIT_VERIFICATION_DEMANDEE',
    'TYPE_DOCUMENT_SORT_FINAL_MODIFIE',
    'PLAN_CLASSEMENT_NOEUD_CREE','PLAN_CLASSEMENT_NOEUD_MODIFIE','PLAN_CLASSEMENT_NOEUD_DEPLACE',
    'PLAN_CLASSEMENT_NOEUD_SUPPRIME','TYPE_DOCUMENT_ACTIVITE_MODIFIEE',
    'DOCUMENT_HORODATE','DOCUMENT_JOURNAL_EXPORTE',
    'DOCUMENT_ELIMINATION_BLOQUEE','DOCUMENT_ELIMINATION_DEBLOQUEE','TYPE_DOCUMENT_DELAI_GRACE_MODIFIE','DOCUMENT_RECLASSE',
    'PV_ELIMINATION_GENERE','DOCUMENT_INCLUS_PV_ELIMINATION',
    'DOCUMENT_PREUVE_ALTEREE','CATALOGUE_ANCRE','CATALOGUE_ANCRAGE_ROMPU',
    'FICHIER_REFUSE','CLE_CHIFFREMENT_ANOMALIE','IMPORT_LIEN_REFUSE','CLE_PKI_CREEE','CLE_PKI_ANOMALIE','STOCKAGE_ANOMALIE',
    'DOCUMENT_SOUMIS_SIGNATURE','DOCUMENT_SIGNE','DOCUMENT_SIGNATURE_REFUSEE','DOCUMENT_SIGNATURE_ABANDONNEE','SIGNATURE_ECHOUEE','SIGNATURE_LOT_LANCE','SIGNATURE_MANUSCRITE_MODIFIEE','SUPPLEANCE_CREEE','SUPPLEANCE_ANNULEE','TYPE_DOCUMENT_SIGNATURE_MODIFIEE'
]::text[]));

ALTER TABLE documents DROP CONSTRAINT IF EXISTS documents_status_check;
ALTER TABLE documents ADD CONSTRAINT documents_status_check CHECK (status::text = ANY (ARRAY[
    'PENDING','ACTIVE','ACTIVE_WARNING','CORRUPTED','MISSING','CORBEILLE','DELETED'
]::text[]));

ALTER TABLE documents DROP CONSTRAINT IF EXISTS documents_statut_avant_corbeille_check;
ALTER TABLE documents ADD CONSTRAINT documents_statut_avant_corbeille_check CHECK (statut_avant_corbeille IS NULL OR statut_avant_corbeille::text = ANY (ARRAY[
    'PENDING','ACTIVE','ACTIVE_WARNING','CORRUPTED','MISSING','CORBEILLE','DELETED'
]::text[]));

-- notifications.type — même fragilité (contrainte CHECK générée par Hibernate
-- à partir de l'enum NotificationType), même mécanisme, même piège. Voir
-- NotificationType.java, seule source de vérité — recopier ici à chaque ajout.
ALTER TABLE notifications DROP CONSTRAINT IF EXISTS notifications_type_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_type_check CHECK (type::text = ANY (ARRAY[
    'DOCUMENT_CORROMPU','DOCUMENT_INTROUVABLE','DOCUMENT_RETROUVE','DOCUMENT_AJOUTE','DOSSIER_CREE','UO_CREEE',
    'DOCUMENT_HORODATAGE_ECHEC','DOCUMENT_HORODATAGE_REUSSI',
    'EXPORT_PRET','DOCUMENT_INCLUS_DANS_EXPORT','FIXITY_CHECK_TERMINE',
    'GROUPE_MEMBRE_AJOUTE','GROUPE_MEMBRE_RETIRE',
    'LLM_GENERATION_INDISPONIBLE','HORODATAGE_INDISPONIBLE',
    'DOCUMENT_SUPPRESSION_IMMINENTE','INTEGRITE_PREUVE_ALTEREE','DOCUMENT_MIS_EN_CORBEILLE',
    'SIGNATURE_A_FAIRE','SIGNATURE_EFFECTUEE','SIGNATURE_REFUSEE','SIGNATURE_RELANCE','SUPPLEANCE_SIGNATURE'
]::text[]));

-- fixity_check_results.result — même fragilité que les deux contraintes ci-dessus (voir CheckResult.java).
ALTER TABLE fixity_check_results DROP CONSTRAINT IF EXISTS fixity_check_results_result_check;
ALTER TABLE fixity_check_results ADD CONSTRAINT fixity_check_results_result_check CHECK (result::text = ANY (ARRAY[
    'OK','CORRUPTED','EMPTY','PREUVE_ALTEREE'
]::text[]));

ALTER TABLE groupe_access DROP COLUMN IF EXISTS nom;