import { useParamUrl } from '../hooks/useParamUrl';
import { useState, useEffect } from 'react';
import Sidebar from '../Page/Sidebar';
import Profile from '../Page/Profil';
import Modal from '../Page/Modal';
import ImportDocuments from '../document/ImportDocuments';
import { messageDepotReussi } from '../services/document/DocumentService';
import type { BulkUploadReportDto } from '../services/document/DocumentService';
import MesDocumentsArchiviste from './MesDocumentsArchiviste';
import DocumentsAccessibles from '../document/DocumentsAccessible';
import DepotsSignature from '../signature/DepotsSignature';
import { rafraichirCompteurs, useCompteursSignature } from '../services/signature/SignatureService';
import Corbeille from '../document/Corbeille';
import DossiersPanel from '../organisation/DossiersPanel';
import PhysicalLocationsPanel from '../organisation/PhysicalLocationsPanel';
import PlanClassementPanel from '../organisation/PlanClassementPanel';
import TypeDocumentList from '../document/TypedocumentList';
import CreateTypeDocument from '../document/Createtypedocument';
import { getCurrentUserInfo } from '../auth/authService';
import { getMyUO } from '../services/organisation/UOService';
import '../Style/Archiviste/Archiviste.css';
// .uo-tabs/.uo-tab — même barre d'onglets horizontale que dans l'espace de
// travail admin (AdminUoDashboard), réutilisée telle quelle plutôt que
// dupliquée, pour rester visuellement identique si son style évolue un jour.
import '../Style/Admin/AdminDashboard.css';
import { useNotify } from '../notifications/NotificationProvider';

type ArchivisteView = 'documents' | 'profile';

// Sous-onglets de la vue "Documents" — voir la barre .uo-tabs plus bas.
// Ordre demandé : Documents, puis Mes documents, puis le reste. "Types de
// documents" : gestion (créer/lire/modifier/supprimer) désormais réservée
// aux ARCHIVISTE de leur propre UO — retirée des dashboards ADMIN/ADMIN_UO (voir
// DocumentController /api/archiviste, backend).
type DocumentsTab = 'accessibles' | 'mesDocuments' | 'dossiers' | 'typesDocuments' | 'planClassement' | 'emplacements' | 'signatures' | 'corbeille';

const VUES_ARCHIVISTE: readonly ArchivisteView[] = ['documents', 'profile'];
const ONGLETS_DOCUMENTS: readonly DocumentsTab[] = ['accessibles', 'mesDocuments', 'dossiers', 'typesDocuments', 'planClassement', 'emplacements', 'signatures', 'corbeille'];

function ArchivisteDashboard() {
    const userInfo = getCurrentUserInfo();
    const notify = useNotify();
    const compteurs = useCompteursSignature();

    // Vue et onglet dans l'adresse (?vue=…&onglet=…) : un rafraîchissement ou un détour par un autre onglet ramène au même endroit.
    const [currentView, setCurrentView] = useParamUrl<ArchivisteView>('vue', 'documents', VUES_ARCHIVISTE);
    const [documentsTab, setDocumentsTab] = useParamUrl<DocumentsTab>('onglet', 'accessibles', ONGLETS_DOCUMENTS);

    // Lien profond vers un dossier précis (+ éventuellement son type de
    // document) dans l'onglet "Dossiers" — déclenché par "Ouvrir dans
    // l'emplacement" depuis PhysicalLocationsPanel (voir DossiersPanel,
    // initialDossierId). Remis à null une fois consommé par DossiersPanel
    // (onInitialDossierConsumed) : sinon, ce panneau se remonte sur cette
    // même cible à chaque réaffichage de l'onglet (il démonte/remonte entre
    // deux onglets).
    const [dossierDeepLink, setDossierDeepLink] = useState<{ dossierId: number; typeDocumentId: number | null } | null>(null);

    // Nom + id de l'UO de rattachement — affichés dans le titre du Sidebar,
    // et l'id sert de scope pour le panneau Dossiers ci-dessous.
    const [uoNom, setUoNom] = useState<string>('');
    const [uoId,  setUoId]  = useState<number | null>(null);

    // Modales sidebar
    const [isUploadModalOpen, setIsUploadModalOpen] = useState(false);
    const [isCreateTdModalOpen, setIsCreateTdModalOpen] = useState(false);

    // Refresh de la grille après upload
    const [refreshDocs, setRefreshDocs] = useState(0);

    // Refresh de la liste des types de documents après création/modification/suppression
    const [tdRefresh, setTdRefresh] = useState(0);

    // Type pré-sélectionné transmis depuis la grille (bouton "+")
    // null = pas de pré-sélection, undefined = consommé
    const [preselectedTypeId, setPreselectedTypeId] = useState<number | null>(null);

    // Barre d'onglets plus large que l'écran : l'onglet ouvert depuis un message ou une notification doit rester visible.
    useEffect(() => {
        document.querySelector('.uo-tab.active')?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }, [documentsTab]);

    useEffect(() => {
        getMyUO().then(uo => { setUoNom(uo.nom); setUoId(uo.id); }).catch(() => {});
    }, []);

    // ── Handlers ────────────────────────────────────────────────────────────

    // Avant : ignorait le rapport et affichait "Succès" inconditionnellement,
    // y compris quand TOUS les documents avaient échoué (ex. signature PKI
    // impossible — keystore HSM désynchronisé du mot de passe courant,
    // constaté en conditions réelles) — l'échec réel n'apparaissait alors
    // nulle part côté utilisateur. Le rapport (déjà renvoyé par
    // ImportDocuments, juste jamais lu ici) distingue maintenant succès
    // total / partiel / échec total.
    const handleUploadSuccess = (report: BulkUploadReportDto) => {
        setIsUploadModalOpen(false);
        setRefreshDocs(r => r + 1);
        void rafraichirCompteurs();

        if (report.failed === 0)
        {
            notify.success(messageDepotReussi(report));
        }
        else if (report.success === 0)
        {
            const premiereErreur = report.details.find(d => d.status === 'FAILED')?.erreur;
            notify.error(
                `Échec de l'upload — ${report.failed} document(s) non archivé(s)`
                + (premiereErreur ? ` : ${premiereErreur}` : '')
            );
        }
        else
        {
            notify.warning(
                `${report.success} document(s) archivé(s), ${report.failed} échec(s) — voir le détail`
            );
        }
    };

    const handleTdCreated = () => {
        setIsCreateTdModalOpen(false);
        setTdRefresh(r => r + 1);
        // CreateTypeDocument affiche déjà son propre message de succès : pas de second toast ici.
    };

    const sidebarTitle = `${userInfo?.role || "ARCHIVISTE"}${uoNom ? ` — ${uoNom}` : ''}`;

    return (
        <div className="admin-dashboard">
            <div className="admin-body">

                <Sidebar title={sidebarTitle} onTitleClick={() => setCurrentView('documents')}>
                    <nav className="sidebar-nav">
                        <div>
                            {/* Profil */}
                            <div className="main-header">
                                <button
                                    onClick={() => setCurrentView('profile')}
                                    className={`sidebar-btn ${currentView === 'profile' ? 'active-tab' : ''}`}
                                >
                                    👤 Mon Profil
                                </button>
                            </div>

                            {/* Import */}
                            <div className="sidebar-section-label">Import</div>
                            <div className="main-header">
                                <button className="sidebar-btn" onClick={() => setIsUploadModalOpen(true)}>
                                    <i className="fa-solid fa-file-arrow-up" /> Archiver
                                </button>
                            </div>

                            {/* Plus de bouton "Documents" ici — les 5 sous-vues
                                (Documents/Mes documents/Dossiers/Emplacements
                                physiques/Corbeille) vivent dans la barre
                                d'onglets .uo-tabs de l'espace de travail (voir
                                plus bas), comme côté admin. "documents" reste
                                la vue par défaut au chargement, et l'en-tête
                                de la sidebar (logo + libellé, onTitleClick
                                ci-dessus) permet d'y revenir depuis "Mon
                                Profil". */}

                        </div>
                    </nav>
                </Sidebar>

                {/* Contenu principal */}
                <div className="main-content">
                    {currentView === 'profile' && (
                        <Profile userId={userInfo?.id} />
                    )}

                    {currentView === 'documents' && (
                        <>
                            {/* Barre d'onglets — identique à celle de l'admin
                                (.uo-tabs/.uo-tab), ordre demandé : Documents,
                                Mes documents, puis le reste. */}
                            <div className="uo-tabs">
                                <button
                                    className={`uo-tab ${documentsTab === 'accessibles' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('accessibles')}
                                >
                                    Documents
                                </button>
                                <button
                                    className={`uo-tab ${documentsTab === 'mesDocuments' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('mesDocuments')}
                                >
                                    Mes documents
                                </button>
                                <button
                                    className={`uo-tab ${documentsTab === 'dossiers' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('dossiers')}
                                >
                                    Dossiers
                                </button>
                                <button
                                    className={`uo-tab ${documentsTab === 'typesDocuments' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('typesDocuments')}
                                >
                                    Types de documents
                                </button>
                                <button
                                    className={`uo-tab ${documentsTab === 'planClassement' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('planClassement')}
                                >
                                    Activités
                                </button>
                                <button
                                    className={`uo-tab ${documentsTab === 'emplacements' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('emplacements')}
                                >
                                    Emplacements physiques
                                </button>
                                {(documentsTab === 'signatures' || (compteurs && compteurs.enAttente + compteurs.aCorriger > 0)) && (
                                    <button
                                        className={`uo-tab ${documentsTab === 'signatures' ? 'active' : ''}`}
                                        onClick={() => setDocumentsTab('signatures')}
                                    >
                                        En attente de signature
                                        {compteurs && compteurs.aCorriger > 0 && (
                                            <span className="sig-pastille" title="Refusés, à corriger">{compteurs.aCorriger}</span>
                                        )}
                                    </button>
                                )}
                                <button
                                    className={`uo-tab ${documentsTab === 'corbeille' ? 'active' : ''}`}
                                    onClick={() => setDocumentsTab('corbeille')}
                                >
                                    <i className="fa-solid fa-trash-can" /> Corbeille
                                </button>
                            </div>

                            {documentsTab === 'accessibles' && (
                                <DocumentsAccessibles modeArchiviste />
                            )}
                            {documentsTab === 'mesDocuments' && (
                                <MesDocumentsArchiviste
                                    refreshTrigger={refreshDocs}
                                    preselectedTypeId={preselectedTypeId}
                                    onPreselectedConsumed={() => setPreselectedTypeId(null)}
                                />
                            )}
                            {documentsTab === 'dossiers' && uoId !== null && (
                                <DossiersPanel
                                    uoId={uoId}
                                    initialDossierId={dossierDeepLink?.dossierId ?? null}
                                    initialTypeDocumentId={dossierDeepLink?.typeDocumentId ?? null}
                                    onInitialDossierConsumed={() => setDossierDeepLink(null)}
                                />
                            )}
                            {documentsTab === 'typesDocuments' && uoId !== null && (
                                <>
                                    <div className="main-header">
                                        <button
                                            className="sidebar-btn"
                                            onClick={() => setIsCreateTdModalOpen(true)}
                                        >
                                            Créer un type
                                        </button>
                                    </div>
                                    <TypeDocumentList refreshTrigger={tdRefresh} uoId={uoId} />
                                </>
                            )}
                            {documentsTab === 'planClassement' && (
                                <PlanClassementPanel uoId={uoId} />
                            )}
                            {documentsTab === 'emplacements' && (
                                <PhysicalLocationsPanel uoId={uoId} mode="gestion" />
                            )}
                            {documentsTab === 'signatures' && <DepotsSignature />}
                            {documentsTab === 'corbeille' && (
                                <Corbeille />
                            )}
                        </>
                    )}

                    {/* Modal import sidebar — DANS .main-content, pas à côté :
                        c'est cette imbrication qui fait que le modal se centre
                        par rapport à la zone de contenu (voir le transform sur
                        .main-content dans AdminDashboard.css), pas sur toute la
                        fenêtre sidebar comprise. Un modal frère de .main-content
                        au lieu d'un descendant perdait ce centrage — c'était le
                        bug ici. */}
                    <Modal
                        isOpen={isUploadModalOpen}
                        onClose={() => setIsUploadModalOpen(false)}
                        title="Importer des documents"
                        size="large"
                    >
                        <ImportDocuments onsuccess={handleUploadSuccess} />
                    </Modal>

                    <Modal
                        isOpen={isCreateTdModalOpen}
                        onClose={() => setIsCreateTdModalOpen(false)}
                        title="Créer un type de document"
                    >
                        {uoId !== null && (
                            <CreateTypeDocument onsuccess={handleTdCreated} restrictToUO={{ id: uoId, nom: uoNom }} />
                        )}
                    </Modal>
                </div>
            </div>
        </div>
    );
}

export default ArchivisteDashboard;