import { Fragment, useCallback, useEffect, useMemo, useState } from 'react';
import { rechercherAuditLogs, exporterAuditLogs, verifierChaineAudit } from '../services/admin/AuditLogService';
import type { AuditAction, AuditCible, AuditLogDto, AuditLogFiltre, AuditLogExportFormat, ChaineAuditVerificationDto } from '../services/admin/AuditLogService';
import { getAllUsers, getUsersByUO } from '../services/admin/AdminService';
import { getAllUOs, getMyUO, getSousArbre } from '../services/organisation/UOService';
import { getCurrentUserInfo, hasRole } from '../auth/authService';
import '../Style/Admin/AuditLogPanel.css';
import { useNotify } from '../notifications/NotificationProvider';
import { useRefetchOnFocus } from '../hooks/useRefetchOnFocus';

interface UtilisateurOption {
    id: string;
    nom: string;
    prenom: string;
    email: string;
}

interface UOOption {
    id: number;
    nom: string;
}

/** Libellés FR — tenus à jour manuellement en miroir de AuditAction (backend). */
const ACTION_LABELS: Record<AuditAction, string> = {
    LOGIN_REUSSI: 'Connexion réussie',
    LOGIN_ECHOUE: 'Connexion échouée',
    LOGOUT: 'Déconnexion',
    TOKEN_RAFRAICHI: 'Token rafraîchi',
    SESSION_INVALIDEE: 'Session invalidée',
    UTILISATEUR_CREE: 'Utilisateur créé',
    UTILISATEUR_MODIFIE: 'Utilisateur modifié',
    UTILISATEUR_BLOQUE: 'Utilisateur bloqué',
    UTILISATEUR_REACTIVE: 'Utilisateur réactivé',
    PROFIL_MODIFIE: 'Profil auto-modifié',
    UO_CREEE: 'UO créée',
    UO_MODIFIEE: 'UO modifiée',
    UO_SUPPRIMEE: 'UO supprimée',
    UO_RACINE_CHANGEE: 'UO déplacée vers la racine',
    UO_MEMBRE_AJOUTE: 'Membre ajouté à une UO',
    UO_MEMBRE_RETIRE: 'Membre retiré d\'une UO',
    UO_MEMBRE_TRANSFERE: 'Membre transféré',
    DOCUMENT_UPLOAD_REUSSI: 'Document archivé',
    DOCUMENT_UPLOAD_ECHOUE: 'Échec d\'archivage',
    DOCUMENT_NOUVELLE_VERSION: 'Nouvelle version de document',
    DOCUMENT_CORRUPTION_DETECTEE: 'Corruption détectée',
    DOCUMENT_INTROUVABLE: 'Fichier introuvable',
    DOCUMENT_RETROUVE: 'Fichier retrouvé',
    DOCUMENT_CONSULTE: 'Document consulté',
    DOCUMENT_TELECHARGE: 'Document téléchargé',
    DOCUMENT_RECHERCHE: 'Recherche effectuée',
    DOCUMENT_VERIFICATION_PUBLIQUE: 'Vérification publique',
    GROUPE_MEMBRE_AJOUTE: 'Membre ajouté au groupe',
    GROUPE_MEMBRE_RETIRE: 'Membre retiré du groupe',
    TYPE_DOCUMENT_CREE: 'Type de document créé',
    TYPE_DOCUMENT_MODIFIE: 'Type de document modifié',
    TYPE_DOCUMENT_REGEX_REINITIALISEE: 'Regex réinitialisées',
    TYPE_DOCUMENT_REGEX_MODIFIEE: 'Regex modifiées',
    TYPE_DOCUMENT_SUPPRIME: 'Type de document supprimé',
    TYPE_DOCUMENT_SORT_FINAL_MODIFIE: 'Sort final modifié',
    DOSSIER_CREE: 'Dossier créé',
    DOSSIER_TYPES_AJOUTES: 'Types ajoutés au dossier',
    DOSSIER_SUPPRIME: 'Dossier supprimé',
    CHAINE_AUDIT_VERIFICATION_DEMANDEE: 'Vérification de la chaîne demandée',
    CLE_CHIFFREMENT_ANOMALIE: 'Clé de chiffrement absente ou différente',
    DOCUMENT_SOUMIS_SIGNATURE: 'Soumis à la signature du responsable',
    DOCUMENT_SIGNE: 'Signé par le responsable',
    DOCUMENT_SIGNATURE_REFUSEE: 'Signature refusée',
    DOCUMENT_SIGNATURE_ABANDONNEE: 'Dépôt abandonné après refus',
    SIGNATURE_ECHOUEE: 'Échec de signature',
    SIGNATURE_LOT_LANCE: 'Signature par lot lancée',
    SIGNATURE_MANUSCRITE_MODIFIEE: 'Signature manuscrite modifiée',
    SUPPLEANCE_CREEE: 'Suppléance créée',
    SUPPLEANCE_ANNULEE: 'Suppléance annulée',
    TYPE_DOCUMENT_SIGNATURE_MODIFIEE: 'Signature attendue du type modifiée',
    FICHIER_REFUSE: 'Fichier refusé (type ou structure invalide)',
    IMPORT_LIEN_REFUSE: "Lien d'import refusé (adresse interdite)",
};

const CIBLE_LABELS: Record<AuditCible, string> = {
    SESSION: 'Session',
    UTILISATEUR: 'Utilisateur',
    UNITE_ORGANISATIONNELLE: 'UO',
    DOCUMENT: 'Document',
    GROUPE_ACCES: 'Groupe d\'accès',
    TYPE_DOCUMENT: 'Type de document',
    DOSSIER: 'Dossier',
    DEMANDE_SIGNATURE: 'Demande de signature',
};

function formatHorodatage(iso: string): string {
    return new Date(iso).toLocaleString('fr-FR', {
        day: '2-digit', month: '2-digit', year: 'numeric',
        hour: '2-digit', minute: '2-digit', second: '2-digit',
    });
}

function AuditLogPanel() {
    const notify = useNotify();
    const [logs, setLogs] = useState<AuditLogDto[]>([]);
    const [page, setPage] = useState(0);
    const [totalPages, setTotalPages] = useState(0);
    const [totalElements, setTotalElements] = useState(0);
    const [loading, setLoading] = useState(false);
    const [expandedId, setExpandedId] = useState<number | null>(null);

    const [utilisateurs, setUtilisateurs] = useState<UtilisateurOption[]>([]);
    const [uos, setUos] = useState<UOOption[]>([]);

    // ── Filtres serveur ──────────────────────────────────────────────────────
    const [acteurId, setActeurId] = useState('');
    const [action, setAction] = useState<AuditAction | ''>('');
    const [cibleType, setCibleType] = useState<AuditCible | ''>('');
    const [dateDebut, setDateDebut] = useState('');
    const [dateFin, setDateFin] = useState('');
    const [texte, setTexte] = useState('');

    // ── Filtre UO — CÔTÉ CLIENT UNIQUEMENT ──────────────────────────────────
    // Aucun paramètre uoId n'existe côté serveur (voir AuditLogController) :
    // ADMIN_UO est déjà restreint à son sous-arbre avant tout filtre, ADMIN
    // voit tout. Ce filtre ne fait que réduire, dans le navigateur, la PAGE
    // déjà chargée (25 entrées) — pas une nouvelle requête serveur, donc il ne
    // retrouve pas des entrées d'autres pages tant qu'on ne les a pas chargées.
    const [uoFiltre, setUoFiltre] = useState('');

    // ── Chargement de la liste d'utilisateurs pour le filtre ────────────────
    useEffect(() => {
        const chargerUtilisateurs = async () => {
            try {
                if (hasRole('ADMIN')) {
                    const data = await getAllUsers();
                    setUtilisateurs(data);
                } else {
                    const monUO = await getMyUO();
                    if (monUO?.id) {
                        const data = await getUsersByUO(monUO.id);
                        setUtilisateurs(data);
                    }
                }
            } catch {
                // Non bloquant : le filtre "utilisateur" reste juste vide.
            }
        };
        chargerUtilisateurs();
    }, []);

    // ── Chargement de la liste d'UO pour le filtre — même périmètre que ce que
    //    le serveur autorise déjà à voir (ADMIN : tout ; ADMIN_UO : son sous-arbre).
    useEffect(() => {
        const chargerUOs = async () => {
            try {
                if (hasRole('ADMIN')) {
                    const data = await getAllUOs();
                    setUos(data);
                } else {
                    const monUO = await getMyUO();
                    if (monUO?.id) {
                        const data = await getSousArbre(monUO.id);
                        setUos(data);
                    }
                }
            } catch {
                // Non bloquant : le filtre "UO" reste juste vide.
            }
        };
        chargerUOs();
    }, []);

    const uoNomParId = useMemo(() => new Map(uos.map(u => [u.id, u.nom])), [uos]);

    const logsAffiches = uoFiltre
        ? logs.filter(l => String(l.uoId) === uoFiltre)
        : logs;

    /** Filtres actifs, communs à la recherche paginée et à l'export (mêmes critères). */
    const buildFiltre = useCallback((): Omit<AuditLogFiltre, 'page' | 'size'> => ({
        acteurId: acteurId || undefined,
        action: (action as AuditAction) || undefined,
        cibleType: (cibleType as AuditCible) || undefined,
        dateDebut: dateDebut ? new Date(dateDebut).toISOString() : undefined,
        dateFin: dateFin ? new Date(dateFin).toISOString() : undefined,
        texte: texte.trim() || undefined,
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }), [acteurId, action, cibleType, dateDebut, dateFin, texte]);

    const charger = useCallback(async (pageDemandee: number) => {
        setLoading(true);
        try {
            const result = await rechercherAuditLogs({ ...buildFiltre(), page: pageDemandee, size: 25 });
            setLogs(result.content);
            setPage(result.page);
            setTotalPages(result.totalPages);
            setTotalElements(result.totalElements);
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors du chargement du journal');
            setLogs([]);
        } finally {
            setLoading(false);
        }
    }, [buildFiltre, notify]);

    useEffect(() => { charger(0); }, [charger]);
    // Nouvelles entrées journalisées depuis une autre interface pendant qu'on
    // reste sur cet écran → rechargées (page courante) au retour de focus.
    useRefetchOnFocus(useCallback(() => charger(page), [charger, page]));

    const handleFiltrer = (e: React.FormEvent) => {
        e.preventDefault();
        charger(0);
    };

    const handleReset = () => {
        setActeurId(''); setAction(''); setCibleType('');
        setDateDebut(''); setDateFin(''); setTexte(''); setUoFiltre('');
    };

    const [exportLoading, setExportLoading] = useState<AuditLogExportFormat | null>(null);

    // ── Vérification de la chaîne du journal d'audit ────────────────────────
    const [chaineLoading, setChaineLoading] = useState(false);
    const [chaineResultat, setChaineResultat] = useState<ChaineAuditVerificationDto | null>(null);

    const handleVerifierChaine = async () => {
        setChaineLoading(true);
        try {
            const resultat = await verifierChaineAudit();
            setChaineResultat(resultat);
            if (resultat.chaineIntacte) {
                notify.success(`Chaîne intacte — ${resultat.nombreEntreesChainees} entrée(s) vérifiée(s).`);
            } else {
                notify.error(`${resultat.ruptures.length} rupture(s) détectée(s) dans la chaîne.`);
            }
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors de la vérification de la chaîne');
        } finally {
            setChaineLoading(false);
        }
    };

    const handleExporter = async (format: AuditLogExportFormat) => {
        setExportLoading(format);
        try {
            await exporterAuditLogs(buildFiltre(), format);
        } catch (err: any) {
            notify.error(err.message ?? "Erreur lors de l'export du journal");
        } finally {
            setExportLoading(null);
        }
    };

    const userInfo = getCurrentUserInfo();

    return (
        <div className="audit-log-panel">
            <div className="audit-log-header">
                <h3>Journal d'audit</h3>
                <span className="audit-log-count">
                    {uoFiltre
                        ? <>{logsAffiches.length} / {logs.length} entrée{logs.length > 1 ? 's' : ''} de cette page</>
                        : <>{totalElements} entrée{totalElements > 1 ? 's' : ''}</>}
                    {!hasRole('ADMIN') && userInfo?.role === 'ADMIN_UO' && ' — restreint à votre UO'}
                </span>
            </div>

            <form className="audit-log-filters" onSubmit={handleFiltrer}>
                <div className="form-field">
                    <select
                        className="form-field-input up-select"
                        value={acteurId}
                        onChange={e => setActeurId(e.target.value)}
                        aria-label="Filtrer par utilisateur"
                    >
                        <option value=""> Utilisateurs </option>
                        {utilisateurs.map(u => (
                            <option key={u.id} value={u.id}>{u.prenom} {u.nom} ({u.email})</option>
                        ))}
                    </select>
                </div>

                <div className="form-field">
                    <select
                        className="form-field-input up-select"
                        value={action}
                        onChange={e => setAction(e.target.value as AuditAction | '')}
                        aria-label="Filtrer par action"
                    >
                        <option value=""> Actions </option>
                        {(Object.keys(ACTION_LABELS) as AuditAction[]).map(a => (
                            <option key={a} value={a}>{ACTION_LABELS[a]}</option>
                        ))}
                    </select>
                </div>

                <div className="form-field">
                    <select
                        className="form-field-input up-select"
                        value={cibleType}
                        onChange={e => setCibleType(e.target.value as AuditCible | '')}
                        aria-label="Filtrer par type de cible"
                    >
                        <option value="">Cible(s)</option>
                        {(Object.keys(CIBLE_LABELS) as AuditCible[]).map(c => (
                            <option key={c} value={c}>{CIBLE_LABELS[c]}</option>
                        ))}
                    </select>
                </div>

                <div className="form-field">
                    <select
                        className="form-field-input up-select"
                        value={uoFiltre}
                        onChange={e => setUoFiltre(e.target.value)}
                        aria-label="Filtrer par UO (dans la page affichée)"
                        title="Filtre local — ne porte que sur la page déjà chargée"
                    >
                        <option value="">UO (page affichée)</option>
                        {uos.map(u => (
                            <option key={u.id} value={String(u.id)}>{u.nom}</option>
                        ))}
                    </select>
                </div>

                <div className="form-field audit-log-date-field">
                    <input
                        type={dateDebut ? 'date' : 'text'}
                        placeholder="Date début"
                        className="form-field-input"
                        value={dateDebut}
                        onChange={e => setDateDebut(e.target.value)}
                        onFocus={e => {
                            e.target.type = 'date';
                            try { e.target.showPicker?.(); } catch { /* geste utilisateur requis */ }
                        }}
                        onBlur={e => { if (!e.target.value) e.target.type = 'text'; }}
                        aria-label="Date début"
                    />
                </div>
                <div className="form-field audit-log-date-field">
                    <input
                        type={dateFin ? 'date' : 'text'}
                        placeholder="Date fin"
                        className="form-field-input"
                        value={dateFin}
                        onChange={e => setDateFin(e.target.value)}
                        onFocus={e => {
                            e.target.type = 'date';
                            try { e.target.showPicker?.(); } catch { /* geste utilisateur requis */ }
                        }}
                        onBlur={e => { if (!e.target.value) e.target.type = 'text'; }}
                        aria-label="Date fin"
                    />
                </div>

                <div className="form-field audit-log-search">
                    <input
                        type="text"
                        className="form-field-input"
                        placeholder="Rechercher dans la description..."
                        value={texte}
                        onChange={e => setTexte(e.target.value)}
                    />
                </div>

                <div className="audit-log-filter-actions">
                    <button type="submit" className="form-submit-btn" disabled={loading}>
                        <i className="fa-solid fa-magnifying-glass" /> Filtrer
                    </button>
                    <button
                        type="button"
                        className="bulk-back-btn audit-log-reset-btn"
                        onClick={handleReset}
                        title="Réinitialiser les filtres"
                        aria-label="Réinitialiser les filtres"
                    >
                        <i className="fa-solid fa-rotate-left" />
                    </button>
                </div>
            </form>

            {/* Export — porte sur exactement les filtres actifs ci-dessus */}
            <div className="audit-log-export-actions">
                <span className="audit-log-export-label">Exporter la sélection filtrée :</span>
                <button
                    type="button"
                    className="bulk-back-btn"
                    onClick={() => handleExporter('csv')}
                    disabled={exportLoading !== null}
                >
                    {exportLoading === 'csv'
                        ? <><i className="fa-solid fa-spinner fa-spin" /> Export CSV…</>
                        : <><i className="fa-solid fa-file-csv" /> CSV</>}
                </button>
                <button
                    type="button"
                    className="bulk-back-btn"
                    onClick={() => handleExporter('log')}
                    disabled={exportLoading !== null}
                >
                    {exportLoading === 'log'
                        ? <><i className="fa-solid fa-spinner fa-spin" /> Export .log…</>
                        : <><i className="fa-solid fa-file-lines" /> Fichier .log</>}
                </button>
            </div>

            {/* Vérification de la chaîne — voir AuditChainService côté backend.
                Chaînage/scellement eux-mêmes sont nocturnes et automatiques (voir
                AuditChainScheduler) ; ce bouton ne fait que RECALCULER et COMPARER,
                à la demande, sans jamais rien modifier. */}
            <div className="audit-log-export-actions">
                <span className="audit-log-export-label">Intégrité de la chaîne :</span>
                <button
                    type="button"
                    className="bulk-back-btn"
                    onClick={handleVerifierChaine}
                    disabled={chaineLoading}
                >
                    {chaineLoading
                        ? <><i className="fa-solid fa-spinner fa-spin" /> Vérification…</>
                        : <><i className="fa-solid fa-link" /> Vérifier la chaîne</>}
                </button>
                {chaineResultat && (
                    <span className={`status-tag ${chaineResultat.chaineIntacte ? 'active' : 'inactive'}`}>
                        {chaineResultat.chaineIntacte
                            ? `Intacte (${chaineResultat.nombreEntreesChainees} entrée(s))`
                            : `${chaineResultat.ruptures.length} rupture(s) détectée(s)`
                                + ((chaineResultat.anomaliesGlobales?.length ?? 0) > 0
                                    ? ` · ${chaineResultat.anomaliesGlobales!.length} anomalie(s) globale(s)` : '')}
                    </span>
                )}
                {chaineResultat?.rupturesHorsPerimetre && (
                    <span className="audit-log-export-label" title="D'autres ruptures existent hors de votre périmètre d'UO">
                        <i className="fa-solid fa-triangle-exclamation" /> D'autres ruptures existent hors de votre UO
                    </span>
                )}
                {chaineResultat?.dernierScellementDate && (
                    <span className="audit-log-export-label">
                        Dernier scellement horodaté : {formatHorodatage(chaineResultat.dernierScellementDate)}
                    </span>
                )}
            </div>

            {chaineResultat?.anomaliesGlobales?.map((a, i) => (
                <div key={i} className="up-alert up-alert-warning">
                    <span>
                        <i className="fa-solid fa-triangle-exclamation" style={{ marginRight: '0.5rem' }} />
                        {a}
                    </span>
                </div>
            ))}

            {chaineResultat && !chaineResultat.chaineIntacte && chaineResultat.ruptures.length > 0 && (
                <div className="td-table-container">
                    <table className="td-table audit-log-table">
                        <thead>
                            <tr>
                                <th>Date</th>
                                <th>Action</th>
                                <th className="audit-col-uo">UO</th>
                                <th className="audit-col-description">Description</th>
                            </tr>
                        </thead>
                        <tbody>
                            {chaineResultat.ruptures.map((r, i) => (
                                <tr key={`${r.id}-${i}`}>
                                    <td>{r.horodatage ? formatHorodatage(r.horodatage) : '—'}</td>
                                    <td>{r.action ? (ACTION_LABELS[r.action] ?? r.action) : '—'}</td>
                                    <td className="audit-col-uo">{r.uoId != null ? (uoNomParId.get(r.uoId) ?? `#${r.uoId}`) : '—'}</td>
                                    <td className="audit-log-description audit-col-description">{r.description ?? '—'}</td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
            )}

            <div className="td-table-container">
                <table className="td-table audit-log-table">
                    <thead>
                        <tr>
                            {/* Masquées sous 1100px (voir AuditLogPanel.css) — ne restent
                                que Acteur / Action / Résultat ; le reste redevient
                                consultable en dépliant la ligne (voir la grille de
                                détail plus bas, qui reprend Date/Cible/UO/Description). */}
                            <th className="audit-col-date">Date</th>
                            <th>Acteur</th>
                            <th>Action</th>
                            <th className="audit-col-cible">Cible</th>
                            <th className="audit-col-uo">UO</th>
                            <th className="audit-col-description">Description</th>
                            <th>Résultat</th>
                        </tr>
                    </thead>
                    <tbody>
                        {loading ? (
                            <tr><td colSpan={7} className="td-loading">
                                <i className="fa-solid fa-spinner fa-spin" /> Chargement...
                            </td></tr>
                        ) : logsAffiches.length === 0 ? (
                            <tr><td colSpan={7} className="td-empty">
                                {uoFiltre ? 'Aucune entrée pour cette UO sur la page affichée.' : 'Aucune entrée trouvée.'}
                            </td></tr>
                        ) : logsAffiches.map(log => (
                            <Fragment key={log.id}>
                                <tr
                                    className="audit-log-row"
                                    onClick={() => setExpandedId(expandedId === log.id ? null : log.id)}
                                >
                                    <td className="audit-log-date audit-col-date">{formatHorodatage(log.horodatage)}</td>
                                    <td>
                                        {log.acteurEmail ?? (
                                            log.origine === 'VISITEUR'
                                                ? <span className="audit-log-anonyme">Visiteur anonyme · IP {log.adresseIp}</span>
                                                : <span className="audit-log-anonyme">Système</span>
                                        )}
                                        {log.acteurRole && <span className="audit-log-role"> · {log.acteurRole}</span>}
                                    </td>
                                    <td>{ACTION_LABELS[log.action] ?? log.action}</td>
                                    <td className="audit-col-cible">{log.cibleType ? CIBLE_LABELS[log.cibleType] : '—'}</td>
                                    <td className="audit-col-uo">{log.uoId != null ? (uoNomParId.get(log.uoId) ?? `#${log.uoId}`) : '—'}</td>
                                    <td className="audit-log-description audit-col-description">{log.description}</td>
                                    <td>
                                        <span className={`status-tag ${log.succes ? 'active' : 'inactive'}`}>
                                            {log.succes ? 'Succès' : 'Échec'}
                                        </span>
                                    </td>
                                </tr>
                                {expandedId === log.id && (
                                    <tr className="audit-log-detail-row">
                                        <td colSpan={7}>
                                            <div className="audit-log-detail-grid">
                                                {/* Date/Cible/UO/Description reprises ici : masquées de la
                                                    ligne elle-même sous 1100px (voir .audit-col-*), mais
                                                    jamais perdues — juste déplacées derrière le dépliant. */}
                                                <span><strong>Date :</strong> {formatHorodatage(log.horodatage)}</span>
                                                <span><strong>Cible :</strong> {log.cibleType ? CIBLE_LABELS[log.cibleType] : '—'}</span>
                                                <span><strong>IP :</strong> {log.adresseIp ?? '—'}</span>
                                                <span><strong>Cible ID :</strong> {log.cibleId ?? '—'}</span>
                                                <span>
                                                    <strong>UO :</strong>{' '}
                                                    {log.uoId != null ? (uoNomParId.get(log.uoId) ?? `#${log.uoId}`) : '—'}
                                                </span>
                                                {log.description && (
                                                    <span className="audit-log-detail-description">
                                                        <strong>Description :</strong> {log.description}
                                                    </span>
                                                )}
                                                {log.details && (
                                                    <pre className="audit-log-details-json">{
                                                        (() => {
                                                            try { return JSON.stringify(JSON.parse(log.details), null, 2); }
                                                            catch { return log.details; }
                                                        })()
                                                    }</pre>
                                                )}
                                            </div>
                                        </td>
                                    </tr>
                                )}
                            </Fragment>
                        ))}
                    </tbody>
                </table>
            </div>

            {totalPages > 1 && (
                <div className="pagination">
                    <button
                        className="pagination-btn pagination-nav"
                        onClick={() => charger(page - 1)}
                        disabled={page === 0 || loading}
                    >‹</button>
                    <span className="pagination-btn pagination-active">
                        {page + 1} / {totalPages}
                    </span>
                    <button
                        className="pagination-btn pagination-nav"
                        onClick={() => charger(page + 1)}
                        disabled={page + 1 >= totalPages || loading}
                    >›</button>
                </div>
            )}
        </div>
    );
}

export default AuditLogPanel;
