import { useSearchParams } from 'react-router-dom';
import { useState, useEffect, useCallback, useRef } from 'react';
import { createPortal } from 'react-dom';
import { positionSousElement } from '../components/ancrageMenu';
import type { PositionMenu } from '../components/ancrageMenu';
import Modal from '../Page/Modal';
import GestionGroupe from '../document/GestionGroupe';
import ImportDocuments from '../document/ImportDocuments';
import type { BulkUploadReportDto } from '../services/document/DocumentService';
import { SignatureBadge } from '../signature/commun';
import SignaturesSection from '../signature/SignaturesSection';
import VersionBadge from '../document/VersionBadge';
import { genererAttestation } from '../services/document/AttestationService';
import { modifierAcces, modifierMetaDataDocument, getTypeDocumentById } from '../services/document/DocumentService';
import ChangerAccesPanel from '../components/ChangerAccesPanel';
import EmplacementPhysiqueSection from '../components/EmplacementPhysiqueSection';
import DossierAttachSection from '../components/DossierAttachSection';
import DeplacerDossierModal from '../components/DeplacerDossierModal';
import EmplacementPhysiqueModal from '../components/EmplacementPhysiqueModal';
import PdfViewer from '../components/PdfViewer';
import VerificationIntegrite from '../components/VerificationIntegrite';
import ReclasserSection from '../components/ReclasserSection';
import DocumentJournal from '../components/DocumentJournal';
import type { TypeDocumentDto } from '../services/document/DocumentService';
import MetaDataField from '../document/MetadaField';
import {
    getMesFolders,
    getMesDocumentsByType,
    rechercherDocuments,
    getDocumentDetail,
    downloadPdfA,
    streamPdfAAsBlob,
    getThumbnailBlob,
    envoyerDocumentCorbeille,
    restaurerDocumentDepuisCorbeille,
    retentionEstDepassee,
    formaterNouvelleEcheanceRetention,
    messageDepotReussi

 } from '../services/document/DocumentService';
import type {
    DocumentFolderDto,
    DocumentListItemDto,
    DocumentDetailDto
} from '../services/document/DocumentService';
import { getMyUO } from '../services/organisation/UOService';
import '../Style/Archiviste/Archiviste.css';
// .td-row-selected (surbrillance carte/ligne sélectionnée) — le menu
// contextuel (.dossier-context-menu*) vient déjà d'Archiviste.css ci-dessus.
import '../Style/document/Typedocument.css';
import { useNotify } from '../notifications/NotificationProvider';
import { useConfirm } from '../notifications/ConfirmProvider';
import { useDemandeMotif } from '../notifications/MotifSuppressionProvider';

// ─────────────────────────────────────────────────────────────────────────────
// Constantes
// ─────────────────────────────────────────────────────────────────────────────

// Teinte unique pour tous les dossiers — reprend l'accent de la charte
// chocolat (--accent, voir global.css) plutôt que l'ancienne palette qui
// variait par type (bleu, rouge...). Dupliquée ici en JS (au lieu de lire
// la variable CSS) uniquement pour le point d'ariane ci-dessous, seul
// endroit où la couleur est encore posée en style inline plutôt qu'en CSS.
const FOLDER_GLASS_COLOR = '#8B5E3C';

const STATUS_LABELS: Record<string, string> = {
    ACTIVE:         'Actif',
    PENDING:        'En attente',
    ACTIVE_WARNING: 'Avertissement',
    CORRUPTED:      'Corrompu',
    MISSING:        'Introuvable',
    DELETED:        'Supprimé',
};

const STATUS_CLASS: Record<string, string> = {
    ACTIVE:         'active',
    PENDING:        'pending',
    ACTIVE_WARNING: 'warning',
    CORRUPTED:      'corrupted',
    MISSING:        'missing',
    DELETED:        'deleted',
};

function formatDate(iso: string | null): string {
    if (!iso) return '—';
    try { return new Date(iso).toLocaleDateString('fr-FR'); }
    catch { return iso; }
}

// ─────────────────────────────────────────────────────────────────────────────
// Props
// ─────────────────────────────────────────────────────────────────────────────

interface MesDocumentsArchivisteProps {
    refreshTrigger?:     number;
    /** typeDocumentId pré-sélectionné (venant du bouton "+" d'un dossier) */
    preselectedTypeId?:  number | null;
    onPreselectedConsumed?: () => void;
}

// ─────────────────────────────────────────────────────────────────────────────
// Composant principal
// ─────────────────────────────────────────────────────────────────────────────

function MesDocumentsArchiviste({
    refreshTrigger,
    preselectedTypeId,
    onPreselectedConsumed,
}: MesDocumentsArchivisteProps) {
    const notify = useNotify();
    const confirm = useConfirm();
    const demanderMotif = useDemandeMotif();

    // ── Vue courante ──────────────────────────────────────────────────────────
    type View = 'folders' | 'list';
    const [view, setView] = useState<View>('folders');

    // ── Dossiers ──────────────────────────────────────────────────────────────
    const [folders, setFolders]         = useState<DocumentFolderDto[]>([]);
    const [folderSearch, setFolderSearch] = useState('');
    const [foldersLoading, setFoldersLoading] = useState(false);

    // Types dont au moins un DOCUMENT (titre/contenu) correspond à la recherche —
    // recherche plein texte Meilisearch, tous types confondus (pas de typeId),
    // en complément du filtre local sur le seul NOM du type. null = pas de
    // recherche en cours (champ vide) ; Set vide = recherche terminée, rien trouvé.
    const [typesAvecDocumentTrouve, setTypesAvecDocumentTrouve] = useState<Set<number> | null>(null);
    const [rechercheContenuEnCours, setRechercheContenuEnCours] = useState(false);

    useEffect(() => {
        const q = folderSearch.trim();
        if (!q) { setTypesAvecDocumentTrouve(null); setRechercheContenuEnCours(false); return; }

        let annule = false;
        setRechercheContenuEnCours(true);
        const timer = setTimeout(async () => {
            try {
                // Même recherche hybride (Meilisearch → BD) que celle utilisée à
                // l'intérieur d'un dossier — sans typeId, elle porte sur TOUS les
                // types accessibles à l'archiviste.
                const result = await rechercherDocuments(q, undefined, 1, 50);
                if (!annule) setTypesAvecDocumentTrouve(new Set(result.content.map(d => d.typeDocumentId)));
            } catch {
                if (!annule) setTypesAvecDocumentTrouve(new Set()); // échec réseau — filtre local seul
            } finally {
                if (!annule) setRechercheContenuEnCours(false);
            }
        }, 250);
        return () => { annule = true; clearTimeout(timer); };
    }, [folderSearch]);

    // ── Dossier courant ───────────────────────────────────────────────────────
    const [activeFolder, setActiveFolder] = useState<DocumentFolderDto | null>(null);

    // ── Liste documents ───────────────────────────────────────────────────────
    const [documents, setDocuments]   = useState<DocumentListItemDto[]>([]);
    const [listPage, setListPage]     = useState(1);
    const [listTotal, setListTotal]   = useState(0);
    const [listPages, setListPages]   = useState(1);
    const [listLoading, setListLoading] = useState(false);

    // ── Sélection multiple — Cmd/Ctrl+clic bascule, clic droit ouvre un menu
    // contextuel (Déplacer / Changer l'emplacement physique / Supprimer),
    // même mécanique que organisation/DossiersPanel.tsx et
    // document/TypedocumentList.tsx (handleClickCard/handleContextMenuCard) :
    // pas de case à cocher, pas de mode à activer/désactiver. Vidée à chaque
    // changement de dossier/page pour éviter une sélection fantôme sur des
    // documents qui ne sont plus affichés (voir loadDocuments). ─────────────
    const [selectedDocIds, setSelectedDocIds] = useState<Set<string>>(new Set());
    const [suppressionMasseEnCours, setSuppressionMasseEnCours] = useState(false);
    const [contextMenu, setContextMenu] = useState<PositionMenu | null>(null);
    // "Modifier" du menu contextuel : ouvre le détail directement en édition des métadonnées.
    const [metaEditAuto, setMetaEditAuto] = useState(false);
    const [isDeplacerOpen, setIsDeplacerOpen] = useState(false);
    const [isEmplacementModalOpen, setIsEmplacementModalOpen] = useState(false);

    // Échap — efface la sélection en cours et ferme le menu contextuel s'il
    // est ouvert, même convention que DossiersPanel. Cmd/Ctrl+A — sélectionne
    // tous les documents actuellement affichés (page courante), SAUF si le
    // focus est dans un champ de saisie (recherche, dates...) : on laisse
    // alors le raccourci natif du navigateur sélectionner le texte du champ.
    useEffect(() => {
        const onKeyDown = (e: KeyboardEvent) => {
            if (e.key === 'Escape') {
                setSelectedDocIds(new Set());
                setContextMenu(null);
                return;
            }
            const cible = e.target as HTMLElement;
            const champTexte = cible.tagName === 'INPUT' || cible.tagName === 'TEXTAREA' || cible.isContentEditable;
            if (!champTexte && (e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'a') {
                e.preventDefault();
                setSelectedDocIds(new Set(documents.map(d => d.documentId)));
            }
        };
        window.addEventListener('keydown', onKeyDown);
        return () => window.removeEventListener('keydown', onKeyDown);
    }, [documents]);

    // ── UO de l'archiviste — non disponible autrement ici jusqu'à présent, voir
    // ImportDocuments.tsx qui résout déjà sa propre UO de la même façon.
    // Nécessaire pour les modales de déplacement (arbre de dossiers, liste
    // des emplacements physiques) : DossierTreePicker/getEmplacementsDisponibles
    // ont besoin d'un uoId, jamais fourni par ce composant (toujours "sa
    // propre UO" pour un archiviste, contrairement à DocumentsAccessible.tsx qui
    // peut recevoir un uoId explicite depuis Admin/Admin UO). ────────────────
    const [uoIdArchiviste, setUoIdArchiviste] = useState<number | null>(null);
    useEffect(() => {
        getMyUO().then((uo: { id?: number } | null) => setUoIdArchiviste(uo?.id ?? null)).catch(() => setUoIdArchiviste(null));
    }, []);

    // ── Menu "..." compact (vue liste, écran réduit uniquement — voir
    // Archiviste.css) : regroupe Détail, Télécharger, Nouvelle version et
    // Corbeille derrière un seul point d'entrée quand les boutons autonomes
    // disparaissent sous 1100px. "Gérer le groupe d'accès" n'est volontairement
    // pas repris ici — action secondaire, réservée aux documents privés.
    const [openMenuDocId, setOpenMenuDocId] = useState<string | null>(null);
    const [menuPos, setMenuPos] = useState<{ top: number; left: number } | null>(null);
    const menuRef = useRef<HTMLDivElement | null>(null);
    const menuButtonRefs = useRef<Record<string, HTMLButtonElement | null>>({});

    const closeCompactMenu = () => {
        setOpenMenuDocId(null);
        setMenuPos(null);
    };

    const toggleCompactMenu = (documentId: string) => {
        if (openMenuDocId === documentId) { closeCompactMenu(); return; }
        const btn = menuButtonRefs.current[documentId];
        if (btn) {
            const rect = btn.getBoundingClientRect();
            setMenuPos({ top: rect.bottom + window.scrollY + 4, left: rect.right + window.scrollX });
        }
        setOpenMenuDocId(documentId);
    };

    useEffect(() => {
        if (!openMenuDocId) return;
        const handleClickOutside = (event: MouseEvent) => {
            const target = event.target as Node;
            const clickedToggle = menuButtonRefs.current[openMenuDocId]?.contains(target);
            const clickedMenu = menuRef.current?.contains(target);
            if (!clickedToggle && !clickedMenu) closeCompactMenu();
        };
        const handleScrollOrResize = () => closeCompactMenu();
        document.addEventListener('mousedown', handleClickOutside);
        window.addEventListener('scroll', handleScrollOrResize, true);
        window.addEventListener('resize', handleScrollOrResize);
        return () => {
            document.removeEventListener('mousedown', handleClickOutside);
            window.removeEventListener('scroll', handleScrollOrResize, true);
            window.removeEventListener('resize', handleScrollOrResize);
        };
    }, [openMenuDocId]);

    // ── Mode d'affichage des documents d'un dossier : liste (tableau) ou
    // grille (aperçus PDF) — même bascule que "Documents accessibles". ────
    type ViewMode = 'list' | 'grid';
    const [docsViewMode, setDocsViewMode] = useState<ViewMode>('grid');

    // Aperçus PDF pour la vue grille — chargés à la demande, uniquement pour
    // les documents de la page courante et uniquement en vue grille (voir
    // DocumentsAccessible.tsx, même logique). Chaque valeur est un blob: URL
    // vers la miniature JPEG générée et mise en cache côté serveur (voir
    // getThumbnailBlob, DocumentService.ts) — à révoquer explicitement à
    // chaque remplacement de ce state.
    const [previews, setPreviews] = useState<Record<string, string>>({});
    const [previewsEnCours, setPreviewsEnCours] = useState<Set<string>>(new Set());
    // Distingue "en cours" de "abandonné après échec" — sans ça, une carte
    // dont l'aperçu échoue (fichier corrompu, erreur réseau...) affichait un
    // spinner qui tournait indéfiniment, indiscernable d'un aperçu réellement
    // encore en train de charger.
    const [previewsEchec, setPreviewsEchec] = useState<Set<string>>(new Set());

    // ── Recherche ─────────────────────────────────────────────────────────────
    const [searchQuery, setSearchQuery] = useState('');
    const [isSearching, setIsSearching] = useState(false);
    // Filtre par date d'archivage — propre à la liste des documents D'UN type
    // (voir loadDocuments) ; se combine avec searchQuery, pas un mode
    // alternatif. Chaînes ISO yyyy-MM-dd (ou '' = pas de borne), même
    // convention que DocumentsAccessible.tsx.
    const [dateDebut, setDateDebut] = useState('');
    const [dateFin, setDateFin]     = useState('');

    // ── Détail document ───────────────────────────────────────────────────────
    const [detail, setDetail]         = useState<DocumentDetailDto | null>(null);
    const [detailLoading, setDetailLoading] = useState(false);
    const [isDetailOpen, setIsDetailOpen]   = useState(false);

    // ── Lecteur PDF — intégré à la page (pas un modal) : lectureDoc non-null
    // bascule la vue "documents d'un dossier" vers le lecteur, avec un
    // bouton "Retour" façon fil d'ariane. ───────────────────────────────────
    const [pdfBlobUrl, setPdfBlobUrl]   = useState<string | null>(null);
    const [pdfLoading, setPdfLoading]   = useState(false);
    const [lectureDoc, setLectureDoc]   = useState<DocumentListItemDto | null>(null);

    // ── Téléchargement ────────────────────────────────────────────────────────
    const [downloadingId, setDownloadingId] = useState<string | null>(null);

    // ── Upload depuis dossier ─────────────────────────────────────────────────
    const [uploadTypeId, setUploadTypeId]   = useState<number | null>(null);
    const [isUploadOpen, setIsUploadOpen]   = useState(false);

    // ── Upload d'une nouvelle version d'un document existant ─────────────────
    const [versionSource, setVersionSource] = useState<{ documentId: string; typeDocumentId: number; titre: string } | null>(null);

    // ── Groupe accès ──────────────────────────────────────────────────────────
    const [groupeDocId, setGroupeDocId]     = useState<string | null>(null);
    const [groupeDocTitre, setGroupeDocTitre] = useState('');
    const [isGroupeOpen, setIsGroupeOpen]   = useState(false);

    // ─────────────────────────────────────────────────────────────────────────
    // Chargement dossiers
    // ─────────────────────────────────────────────────────────────────────────

    const loadFolders = useCallback(async () => {
        setFoldersLoading(true);
        try {
            const data = await getMesFolders();
            setFolders(data);
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur chargement dossiers');
        } finally {
            setFoldersLoading(false);
        }
    }, [notify]);

    useEffect(() => { loadFolders(); }, [loadFolders, refreshTrigger]);

    // Pré-sélection d'un type (venant du bouton "+" de ArchivisteDashboard)
    useEffect(() => {
        if (preselectedTypeId && folders.length > 0) {
            const folder = folders.find(f => f.typeDocumentId === preselectedTypeId);
            if (folder) {
                openFolder(folder);
                onPreselectedConsumed?.();
            }
        }
    }, [preselectedTypeId, folders]);

    // ─────────────────────────────────────────────────────────────────────────
    // Chargement liste documents d'un dossier
    // ─────────────────────────────────────────────────────────────────────────

    const loadDocuments = useCallback(async (
        folder: DocumentFolderDto,
        page: number,
        q?: string,
    ) => {
        setListLoading(true);
        try {
            const result = q && q.trim()
                ? await rechercherDocuments(q.trim(), folder.typeDocumentId, page, 15, dateDebut || undefined, dateFin || undefined)
                : await getMesDocumentsByType(folder.typeDocumentId, page, 15, dateDebut || undefined, dateFin || undefined);

            setDocuments(result.content);
            setListTotal(result.totalElements);
            setListPages(result.totalPages);
            setListPage(page);

            // Nouvelle page/recherche → les aperçus déjà générés (en libérant
            // leurs blob: URL, voir getThumbnailBlob), et toute sélection en
            // cours, ne correspondent plus forcément aux documents affichés.
            setPreviews(prev => { Object.values(prev).forEach(url => URL.revokeObjectURL(url)); return {}; });
            setPreviewsEchec(new Set());
            setSelectedDocIds(new Set());
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur chargement documents');
        } finally {
            setListLoading(false);
        }
    }, [notify, dateDebut, dateFin]);

    // ─────────────────────────────────────────────────────────────────────────
    // Aperçus PDF pour la vue grille
    // ─────────────────────────────────────────────────────────────────────────

    useEffect(() => {
        if (docsViewMode !== 'grid' || documents.length === 0) return;
        let annule = false;

        const idsACharger = documents
            .map(d => d.documentId)
            .filter(id => !previews[id] && !previewsEnCours.has(id) && !previewsEchec.has(id));
        if (idsACharger.length === 0) return;

        setPreviewsEnCours(prev => new Set([...prev, ...idsACharger]));

        idsACharger.forEach(async (id) => {
            try {
                // Miniature déjà générée/mise en cache côté serveur — voir
                // getThumbnailBlob (DocumentService.ts). 45s — au-delà, on
                // abandonne plutôt que de laisser la carte tourner indéfiniment.
                const blobUrl = await getThumbnailBlob(id, 45000);
                if (!annule) setPreviews(prev => ({ ...prev, [id]: blobUrl }));
                else URL.revokeObjectURL(blobUrl);
            } catch {
                // La carte retombe sur un placeholder "aperçu indisponible" —
                // PAS le spinner, qui donnerait l'impression trompeuse que le
                // chargement continue indéfiniment.
                if (!annule) setPreviewsEchec(prev => new Set([...prev, id]));
            } finally {
                if (!annule) {
                    setPreviewsEnCours(prev => {
                        const next = new Set(prev);
                        next.delete(id);
                        return next;
                    });
                }
            }
        });

        return () => { annule = true; };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [docsViewMode, documents]);

    // ─────────────────────────────────────────────────────────────────────────
    // Navigation
    // ─────────────────────────────────────────────────────────────────────────

    const openFolder = (folder: DocumentFolderDto) => {
        setActiveFolder(folder);
        setSearchQuery('');
        setIsSearching(false);
        setDateDebut('');
        setDateFin('');
        setView('list');
        loadDocuments(folder, 1);
    };

    // ── Dossier de type ouvert dans l'adresse (?typeDoc=12) : survit au rafraîchissement, au détour par un autre onglet
    // et à « page précédente » (même principe que la position dans DossiersPanel).
    const [paramsUrl, setParamsUrl] = useSearchParams();
    const typeDocUrl = paramsUrl.get('typeDoc');
    const typeDocCourant = activeFolder?.typeDocumentId ?? null;

    // État → adresse
    useEffect(() => {
        const voulu = typeDocCourant != null ? String(typeDocCourant) : null;
        if (voulu === typeDocUrl) return;
        // Au premier rendu avec un type dans l'adresse, la liste des dossiers n'est pas encore chargée : on attend.
        if (activeFolder == null && typeDocUrl != null && folders.length === 0) return;
        setParamsUrl(prec => {
            const n = new URLSearchParams(prec);
            if (voulu != null) n.set('typeDoc', voulu); else n.delete('typeDoc');
            return n;
        });
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [typeDocCourant]);

    // Adresse → état
    useEffect(() => {
        const cible = typeDocUrl != null ? Number(typeDocUrl) : null;
        if (cible === typeDocCourant) return;
        if (cible == null || Number.isNaN(cible)) { backToFolders(); return; }
        const dossier = folders.find(f => f.typeDocumentId === cible);
        if (dossier) openFolder(dossier);
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [typeDocUrl, folders]);

    const backToFolders = () => {
        setView('folders');
        setActiveFolder(null);
        setDocuments([]);
        setSearchQuery('');
        setDateDebut('');
        setDateFin('');
    };

    // ─────────────────────────────────────────────────────────────────────────
    // Recherche dans le dossier courant
    // ─────────────────────────────────────────────────────────────────────────

    const handleSearch = (e: React.FormEvent) => {
        e.preventDefault();
        if (!activeFolder) return;
        setIsSearching(!!searchQuery.trim());
        loadDocuments(activeFolder, 1, searchQuery);
    };

    // Recherche au fil de la frappe — Meilisearch répond en quelques ms, pas la
    // peine d'attendre la soumission du formulaire. Debounce léger (250ms) pour
    // ne pas envoyer une requête par caractère ; le bouton/Entrée restent
    // utilisables pour une recherche immédiate. Même effet pour dateDebut/
    // dateFin — un changement de date recharge la page 1 comme un changement
    // de texte de recherche (loadDocuments lit les deux dans sa fermeture).
    useEffect(() => {
        if (!activeFolder) return;
        const timer = setTimeout(() => {
            setIsSearching(!!searchQuery.trim());
            loadDocuments(activeFolder, 1, searchQuery || undefined);
        }, 250);
        return () => clearTimeout(timer);
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [searchQuery, dateDebut, dateFin, activeFolder]);

    const clearSearch = () => {
        setSearchQuery('');
        setIsSearching(false);
        if (activeFolder) loadDocuments(activeFolder, 1);
    };

    // ─────────────────────────────────────────────────────────────────────────
    // Détail document
    // ─────────────────────────────────────────────────────────────────────────

    const openDetail = async (doc: DocumentListItemDto) => openDetailById(doc.documentId);

    /** Aussi utilisé pour naviguer entre versions depuis l'historique. */
    const openDetailById = async (documentId: string) => {
        setDetailLoading(true);
        setIsDetailOpen(true);
        setAttestationUrl(null);
        try {
            const d = await getDocumentDetail(documentId);
            setDetail(d);
        } catch (err: any) {
            setDetail(null);
        } finally {
            setDetailLoading(false);
        }
    };

    // ─────────────────────────────────────────────────────────────────────────
    // Lecteur PDF
    // ─────────────────────────────────────────────────────────────────────────

    const openPdfViewer = async (doc: DocumentListItemDto) => {
        setLectureDoc(doc);
        setPdfLoading(true);
        setPdfBlobUrl(null);
        try {
            const url = await streamPdfAAsBlob(doc.documentId);
            setPdfBlobUrl(url);
        } catch {
            setLectureDoc(null);
        } finally {
            setPdfLoading(false);
        }
    };

    const closePdfViewer = () => {
        setLectureDoc(null);
        if (pdfBlobUrl) {
            URL.revokeObjectURL(pdfBlobUrl);
            setPdfBlobUrl(null);
        }
    };

    // ─────────────────────────────────────────────────────────────────────────
    // Téléchargements
    // ─────────────────────────────────────────────────────────────────────────

    const handleDownloadPdfA = async (doc: DocumentListItemDto) => {
        setDownloadingId(doc.documentId + '_pdfa');
        try { await downloadPdfA(doc.documentId, doc.titre); }
        finally { setDownloadingId(null); }
    };

    // ─────────────────────────────────────────────────────────────────────────
    // Upload depuis bouton "+"
    // ─────────────────────────────────────────────────────────────────────────

    const openUploadForFolder = (folder: DocumentFolderDto, e: React.MouseEvent) => {
        e.stopPropagation();
        setVersionSource(null);
        setUploadTypeId(folder.typeDocumentId);
        setIsUploadOpen(true);
    };

    /** Ouvre l'upload en verrouillant le type et en liant le nouveau fichier comme version suivante. */
    const openNewVersion = (doc: DocumentListItemDto) => {
        setVersionSource({ documentId: doc.documentId, typeDocumentId: doc.typeDocumentId, titre: doc.titre });
        setUploadTypeId(doc.typeDocumentId);
        setIsUploadOpen(true);
    };

    const closeUpload = () => {
        setIsUploadOpen(false);
        setVersionSource(null);
    };

    /** Depuis le panneau de détail d'un document corrompu — ferme le détail et ouvre l'upload de remplacement. */
    const handleRemplacerCorrompu = (d: DocumentDetailDto) => {
        setIsDetailOpen(false);
        setDetail(null);
        openNewVersion({ documentId: d.documentId, typeDocumentId: d.typeDocumentId, titre: d.titre } as DocumentListItemDto);
    };

    const [suppressionLoading, setSuppressionLoading] = useState(false);

    // ── Attestation d'archivage ───────────────────────────────────────────
    const [attestationUrl, setAttestationUrl]         = useState<string | null>(null);
    const [attestationLoading, setAttestationLoading] = useState(false);

    const handleGenererAttestation = async (documentId: string) => {
        setAttestationLoading(true);
        try {
            const dto = await genererAttestation(documentId);
            setAttestationUrl(dto.url);
        } catch (err: any) {
            notify.error(err.response?.data?.message ?? 'Erreur lors de la génération de l\'attestation');
        } finally {
            setAttestationLoading(false);
        }
    };

    const handleEnvoyerCorbeille = async (documentId: string) => {
        const raison = await demanderMotif({
            title: 'Supprimer ce document',
            message: 'Pourquoi supprimer ce document ?',
        });
        if (!raison) return;

        setSuppressionLoading(true);
        try {
            await envoyerDocumentCorbeille(documentId, raison.motif, raison.commentaire);
            await openDetailById(documentId); // recharge pour afficher la date planifiée
            loadFolders();
            if (activeFolder) loadDocuments(activeFolder, listPage);
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors de l\'envoi à la corbeille');
        } finally {
            setSuppressionLoading(false);
        }
    };

    /** Seul appelant : DocumentDetailPanel.onRestaurer, toujours pour le
     *  document actuellement affiché — voir handleRestaurer de Corbeille.tsx
     *  pour la même logique de confirmation. */
    const handleRestaurerCorbeille = async (documentId: string) => {
        const depassee = retentionEstDepassee(detail?.retentionUntil);
        if (depassee) {
            const nouvelle = formaterNouvelleEcheanceRetention(detail?.retentionYearsType);
            const accepte = await confirm({
                title: 'Rétention dépassée',
                message: `La date de rétention de ce document est dépassée (${formatDate(detail?.retentionUntil ?? null)}). `
                    + (nouvelle
                        ? `Le restaurer avec une nouvelle rétention de ${nouvelle.annees} an${nouvelle.annees > 1 ? 's' : ''} `
                            + `(jusqu'au ${nouvelle.dateAffichee}) ?`
                        : `Son type de document n'a pas de limite de rétention — le restaurer sans limite ?`),
                confirmLabel: 'Restaurer',
            });
            if (!accepte) return;
        }

        setSuppressionLoading(true);
        try {
            await restaurerDocumentDepuisCorbeille(documentId, depassee);
            await openDetailById(documentId);
            loadFolders();
            if (activeFolder) loadDocuments(activeFolder, listPage);
            notify.success('Document restauré');
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors de la restauration');
        } finally {
            setSuppressionLoading(false);
        }
    };

    // Envoi à la corbeille depuis la liste (grille ou tableau) — contrairement
    // à handleEnvoyerCorbeille (déclenché depuis le détail déjà ouvert), ne
    // rouvre pas le détail : juste rafraîchir la liste sur place.
    const handleEnvoyerCorbeilleRapide = async (doc: DocumentListItemDto) => {
        const raison = await demanderMotif({
            title: 'Supprimer ce document',
            message: `Pourquoi supprimer "${doc.titre}" ? `,
        });
        if (!raison) return;

        try {
            await envoyerDocumentCorbeille(doc.documentId, raison.motif, raison.commentaire);
            notify.success(`"${doc.titre}" envoyé à la corbeille`);
            setSelectedDocIds(prev => {
                const next = new Set(prev);
                next.delete(doc.documentId);
                return next;
            });
            loadFolders();
            if (activeFolder) loadDocuments(activeFolder, listPage);
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors de l\'envoi à la corbeille');
        }
    };

    const toggleDocSelection = (documentId: string) => {
        setSelectedDocIds(prev => {
            const next = new Set(prev);
            if (next.has(documentId)) next.delete(documentId); else next.add(documentId);
            return next;
        });
    };

    /** Clic normal = rien (ouvre déjà l'aperçu PDF via son propre gestionnaire,
     *  voir doc-grid-preview) ; Cmd/Ctrl+clic = bascule la sélection — même
     *  logique que DossiersPanel.handleClickDossierCard /
     *  TypeDocumentList.handleClickCard. */
    const handleClickCard = (e: React.MouseEvent, documentId: string) => {
        if (e.metaKey || e.ctrlKey) {
            e.preventDefault();
            toggleDocSelection(documentId);
            return;
        }
        if (selectedDocIds.size > 0) {
            setSelectedDocIds(new Set());
        }
    };

    /** Clic droit — sélectionne SEULEMENT la carte/ligne cliquée si elle
     *  n'était pas déjà dans la sélection courante, même logique que
     *  DossiersPanel.handleContextMenuDossier. Ouvre le petit menu (Modifier
     *  si une seule sélection / Déplacer / Changer l'emplacement / Supprimer),
     *  en vue GRILLE comme en vue LISTE, ancré à la carte (bouton "..."
     *  fantôme) ou à la ligne cliquée. */
    const handleContextMenuCard = (e: React.MouseEvent, documentId: string) => {
        e.preventDefault();
        const dejaSelectionne = selectedDocIds.has(documentId);
        if (!dejaSelectionne) {
            setSelectedDocIds(new Set([documentId]));
        }
        // Ancré à la carte cliquée (comme son menu "..."), pour une sélection unique comme multiple.
        setContextMenu(positionSousElement(e.currentTarget as HTMLElement, 190));
    };

    const annulerSelection = () => {
        setSelectedDocIds(new Set());
    };

    // Sous-ensemble de la sélection RÉELLEMENT gérable (même prédicat serveur
    // que peutGererCorbeille pour peutModifierDossier/peutModifierEmplacement,
    // voir DocumentService côté serveur — les trois sont interchangeables) —
    // un Cmd+clic peut désormais sélectionner N'IMPORTE QUEL document affiché,
    // contrairement à l'ancienne case à cocher qui n'existait que sur les
    // documents gérables.
    const docsSelectionnesGerables = documents.filter(d => selectedDocIds.has(d.documentId) && d.peutGererCorbeille);

    const handleEnvoyerCorbeilleMasse = async () => {
        const ids = docsSelectionnesGerables.map(d => d.documentId);
        if (ids.length === 0) return;

        const raison = await demanderMotif({
            title: `Supprimer ${ids.length} document${ids.length > 1 ? 's' : ''}`,
            message: `Pourquoi supprimer ${ids.length > 1 ? 'ces ' + ids.length + ' documents' : 'ce document'} ? `,
        });
        if (!raison) return;

        setSuppressionMasseEnCours(true);
        try {
            const resultats = await Promise.allSettled(ids.map(id => envoyerDocumentCorbeille(id, raison.motif, raison.commentaire)));
            const succes = resultats.filter(r => r.status === 'fulfilled').length;
            const echecs = resultats.length - succes;

            resultats.forEach((r, i) => {
                if (r.status === 'rejected') {
                    console.error(`Échec de l'envoi à la corbeille pour ${ids[i]} :`, r.reason);
                }
            });

            if (succes > 0) {
                notify.success(`${succes} document${succes > 1 ? 's' : ''} envoyé${succes > 1 ? 's' : ''} à la corbeille`);
            }
            if (echecs > 0) {
                notify.error(`${echecs} échec${echecs > 1 ? 's' : ''} sur ${ids.length} — voir la console pour le détail`);
            }

            annulerSelection();
            loadFolders();
            if (activeFolder) loadDocuments(activeFolder, listPage);
        } finally {
            setSuppressionMasseEnCours(false);
        }
    };

    // Avant : ignorait le rapport (aucune notification, même en cas d'échec
    // total — ex. signature PKI impossible, keystore HSM désynchronisé du
    // mot de passe courant, constaté en conditions réelles) — un upload qui
    // échouait entièrement ne produisait rien de visible, juste une liste
    // rechargée sans nouveau document. Voir ArchivisteDasboard.tsx pour le même
    // correctif, avec le détail du pourquoi.
    const handleUploadSuccess = (report: BulkUploadReportDto) => {
        closeUpload();
        loadFolders();
        if (activeFolder) loadDocuments(activeFolder, listPage);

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

    // ─────────────────────────────────────────────────────────────────────────
    // Dossiers filtrés (filtrage local)
    // ─────────────────────────────────────────────────────────────────────────

    const visibleFolders = folders.filter(f =>
        f.typeDocumentNom.toLowerCase().includes(folderSearch.toLowerCase())
        || (typesAvecDocumentTrouve?.has(f.typeDocumentId) ?? false)
    );
    const displayedFolders = folderSearch ? visibleFolders : visibleFolders.slice(0, 10);
    const hasMore = !folderSearch && folders.length > 10;
    const rechercheSansResultat = !!folderSearch.trim() && !rechercheContenuEnCours
        && typesAvecDocumentTrouve !== null && visibleFolders.length === 0;

    // ─────────────────────────────────────────────────────────────────────────
    // RENDU — Vue Grille de dossiers
    // ─────────────────────────────────────────────────────────────────────────

    if (view === 'folders') {
        return (
            <div className="mes-docs-wrapper">
                <div className="mes-docs-header">
                    <h2 className="mes-docs-title">Mes documents</h2>
                    {folders.length > 0 && (
                        <div className="folder-search-bar">
                            <i className={`fa-solid ${rechercheContenuEnCours ? 'fa-spinner fa-spin' : 'fa-magnifying-glass'} folder-search-icon`} />
                            <input
                                type="text"
                                className="filter-input folder-search-input"
                                placeholder="Rechercher un type ou un contenu de document..."
                                value={folderSearch}
                                onChange={e => setFolderSearch(e.target.value)}
                            />
                            {folderSearch && (
                                <button
                                    type="button"
                                    className="search-clear-btn folder-search-clear"
                                    onClick={() => setFolderSearch('')}
                                    aria-label="Effacer la recherche"
                                >
                                    <i className="fa-solid fa-xmark" />
                                </button>
                            )}
                        </div>
                    )}
                </div>

                {foldersLoading ? (
                    <div className="td-loading">
                        <i className="fa-solid fa-spinner fa-spin" /> Chargement...
                    </div>
                ) : folders.length === 0 ? (
                    <div className="td-empty">
                        <i className="fa-solid fa-folder-open" style={{ fontSize: '2.5rem', color: 'var(--text-muted)', marginBottom: '0.75rem' }} />
                        <p>Aucun document archivé.</p>
                        <span>Uploadez votre premier document via le menu de gauche.</span>
                    </div>
                ) : rechercheSansResultat ? (
                    <div className="td-empty">
                        <i className="fa-solid fa-magnifying-glass" style={{ fontSize: '2.5rem', color: 'var(--text-muted)', marginBottom: '0.75rem' }} />
                        <p>Aucun type ni document ne correspond à «{folderSearch}».</p>
                    </div>
                ) : (
                    <>
                        <div className="folders-grid">
                            {displayedFolders.map(folder => (
                                <div
                                    key={folder.typeDocumentId}
                                    className="folder-card"
                                    onClick={() => openFolder(folder)}
                                    role="button"
                                    tabIndex={0}
                                    onKeyDown={e => e.key === 'Enter' && openFolder(folder)}
                                    aria-label={`Ouvrir le dossier ${folder.typeDocumentNom}`}
                                >
                                    {/* Bouton "+" — même terminologie "Archiver" que
                                        DossiersPanel.folder-quick-add-btn (icône "+"
                                        conservée, seul le libellé change). */}
                                    <button
                                        className="folder-add-btn"
                                        onClick={e => openUploadForFolder(folder, e)}
                                        aria-label={`Archiver un document de type ${folder.typeDocumentNom}`}
                                        title="Archiver ici"
                                    >
                                        <i className="fa-solid fa-plus" />
                                    </button>

                                    {/* Icône dossier — reproduit le modèle de référence fourni : un
                                        dossier plein (onglet + pochette arrière), une page nette qui
                                        dépasse par-dessus, puis une pochette en VRAI verre dépoli
                                        (backdrop-filter) posée par-dessus le bas de l'ensemble — c'est
                                        elle qui floute optiquement ce qu'il y a DERRIÈRE elle (le
                                        dossier, le bas de la page), pas un flou appliqué à l'icône
                                        elle-même. Structure DOM empilée, pas du SVG : backdrop-filter
                                        a besoin d'un vrai contenu en dessous pour avoir quelque chose
                                        à flouter. */}
                                    <div className="folder-icon-wrap">
                                        <div className="folder-tab" />
                                        <div className="folder-back" />
                                        <div className="document-sheet">
                                            <div className="doc-line short" />
                                            <div className="doc-line" />
                                            <div className="doc-line" />
                                        </div>
                                        <div className="glass-pocket" />

                                        {/* Compteur — pastille en coin */}
                                        <span className="folder-count">
                                            {folder.count}
                                        </span>
                                    </div>

                                    {/* Nom du type */}
                                    <span className="folder-name">
                                        {folder.typeDocumentNom}
                                    </span>
                                </div>
                            ))}
                        </div>

                        {hasMore && (
                            <p className="folders-more-hint">
                                <i className="fa-solid fa-circle-info" />
                                {folders.length - 10} autre{folders.length - 10 > 1 ? 's' : ''} type{folders.length - 10 > 1 ? 's' : ''} —
                                utilisez la recherche ci-dessus pour les trouver.
                            </p>
                        )}
                    </>
                )}

                {/* Modal upload depuis dossier — même composant que "Archiver" dans
                    la barre latérale (voir ArchivisteDasboard.tsx), pour une interface
                    identique partout ; seule différence volontaire : le type du
                    dossier courant est pré-rempli, mais reste modifiable. */}
                <Modal
                    isOpen={isUploadOpen}
                    onClose={closeUpload}
                    title="Ajouter un document"
                    size="large"
                >
                    <ImportDocuments
                        onsuccess={handleUploadSuccess}
                        preselectedTypeId={uploadTypeId}
                    />
                </Modal>
            </div>
        );
    }

    // ─────────────────────────────────────────────────────────────────────────
    // RENDU — Lecture d'un document, intégrée à la page (pas un modal)
    // ─────────────────────────────────────────────────────────────────────────

    if (lectureDoc) {
        return (
            <div className="mes-docs-wrapper">
                <div className="docs-breadcrumb">
                    <button className="breadcrumb-back" onClick={closePdfViewer}>
                        <i className="fa-solid fa-arrow-left" /> Retour
                    </button>
                    <i className="fa-solid fa-chevron-right breadcrumb-sep" />
                    <span className="breadcrumb-current">{lectureDoc.titre}</span>
                    <VerificationIntegrite documentId={lectureDoc.documentId} titre={lectureDoc.titre} />
                </div>
                <div className="pdf-viewer-wrapper">
                    {pdfLoading ? (
                        <div className="pdf-viewer-loading">
                            <i className="fa-solid fa-spinner fa-spin" />
                            <span>Chargement du document...</span>
                        </div>
                    ) : pdfBlobUrl ? (
                        <PdfViewer url={pdfBlobUrl} className="pdf-viewer-iframe" />
                    ) : (
                        <div className="td-empty"><p>Impossible de charger le document.</p></div>
                    )}
                </div>
            </div>
        );
    }

    // ─────────────────────────────────────────────────────────────────────────
    // RENDU — Vue Liste (documents d'un dossier)
    // ─────────────────────────────────────────────────────────────────────────

    // ── Menu contextuel (clic droit sur une carte, vue GRILLE seulement — voir
    // handleContextMenuCard, qui ne l'ouvre jamais en vue liste). Overlay plein
    // écran transparent pour fermer au clic/clic-droit ailleurs, comme un menu
    // contextuel natif. Ancré juste au-dessus de la carte pour une sélection
    // unique (dossier-context-menu-anchored, voir Archiviste.css) ; centré à
    // l'écran pour une sélection multiple (dossier-context-menu-centre) —
    // aucune carte unique à désigner dans ce cas. ───────────────────────────
    // Rendu dans document.body (portail) : .main-content porte un transform (AdminDashboard.css) qui devient le repère des
    // éléments position:fixed ; sans portail, top/left (coordonnées de la fenêtre) seraient décalés de la largeur de la sidebar.
    const contextMenuJsx = contextMenu && createPortal(
        <div
            className="dossier-context-menu-overlay"
            onClick={() => setContextMenu(null)}
            onContextMenu={e => { e.preventDefault(); setContextMenu(null); }}
        >
            <div
                className="dossier-context-menu doc-context-menu dossier-context-menu-anchored"
                style={{ top: contextMenu.top, bottom: contextMenu.bottom, left: contextMenu.left }}
                onClick={e => e.stopPropagation()}
            >
                {/* "Modifier" : un seul document sélectionné — ouvre son détail en édition des métadonnées. */}
                {selectedDocIds.size === 1 && (
                    <button
                        type="button"
                        disabled={docsSelectionnesGerables.length !== 1}
                        onClick={() => {
                            setContextMenu(null);
                            setMetaEditAuto(true);
                            openDetailById([...selectedDocIds][0]);
                        }}
                    >
                        <i className="fa-solid fa-pen" />
                        Modifier
                    </button>
                )}
                <button
                    type="button"
                    disabled={docsSelectionnesGerables.length === 0}
                    onClick={() => { setContextMenu(null); setIsDeplacerOpen(true); }}
                >
                    <i className="fa-solid fa-folder-tree" />
                    Déplacer{docsSelectionnesGerables.length > 1 ? ` (${docsSelectionnesGerables.length})` : ''}
                </button>
                <button
                    type="button"
                    disabled={docsSelectionnesGerables.length === 0}
                    onClick={() => { setContextMenu(null); setIsEmplacementModalOpen(true); }}
                >
                    <i className="fa-solid fa-map-location-dot" />
                    Changer l'emplacement physique{docsSelectionnesGerables.length > 1 ? ` (${docsSelectionnesGerables.length})` : ''}
                </button>
                <button
                    type="button"
                    className="danger"
                    disabled={docsSelectionnesGerables.length === 0 || suppressionMasseEnCours}
                    onClick={() => { setContextMenu(null); handleEnvoyerCorbeilleMasse(); }}
                >
                    <i className="fa-solid fa-trash" />
                    Supprimer{docsSelectionnesGerables.length > 1 ? ` (${docsSelectionnesGerables.length})` : ''}
                </button>
            </div>
        </div>
    , document.body);

    return (
        <div className="mes-docs-wrapper">

            {/* ── Fil d'ariane ── */}
            <div className="docs-breadcrumb">
                <button className="breadcrumb-back" onClick={backToFolders}>
                    <i className="fa-solid fa-arrow-left" /> Mes documents
                </button>
                <i className="fa-solid fa-chevron-right breadcrumb-sep" />
                <span
                    className="breadcrumb-folder-dot"
                    style={{ background: activeFolder ? FOLDER_GLASS_COLOR : '#ccc' }}
                />
                <span className="breadcrumb-current">
                    {activeFolder?.typeDocumentNom}
                </span>
                <span className="breadcrumb-count">
                    ({listTotal} document{listTotal > 1 ? 's' : ''})
                </span>

                {/* Bascule liste / grille */}
                <div className="docs-view-toggle" role="group" aria-label="Mode d'affichage">
                    <button
                        type="button"
                        className={`view-toggle-btn ${docsViewMode === 'list' ? 'active' : ''}`}
                        onClick={() => setDocsViewMode('list')}
                        title="Vue liste"
                        aria-label="Afficher en liste"
                    >
                        <i className="fa-solid fa-list" />
                    </button>
                    <button
                        type="button"
                        className={`view-toggle-btn ${docsViewMode === 'grid' ? 'active' : ''}`}
                        onClick={() => setDocsViewMode('grid')}
                        title="Vue grille"
                        aria-label="Afficher en grille"
                    >
                        <i className="fa-solid fa-table-cells-large" />
                    </button>
                </div>

                {/* Bouton archiver dans ce type — même icône/libellé que
                    DossiersPanel ("Archiver dans ce dossier"), pour une
                    terminologie cohérente entre les deux panneaux. */}
                <button
                    className="breadcrumb-add-btn breadcrumb-archive-btn"
                    onClick={() => {
                        if (activeFolder) {
                            setVersionSource(null);
                            setUploadTypeId(activeFolder.typeDocumentId);
                            setIsUploadOpen(true);
                        }
                    }}
                    aria-label="Archiver ici"
                    title="Archiver ici"
                >
                    <i className="fa-solid fa-box-archive" />
                    Archiver
                </button>
            </div>

            {/* ── Barre de recherche dans ce type ── */}
            <form className="mes-docs-search" onSubmit={handleSearch}>
                <input
                    type="text"
                    className="filter-input"
                    placeholder={`Rechercher dans ${activeFolder?.typeDocumentNom ?? 'ce dossier'}...`}
                    value={searchQuery}
                    onChange={e => setSearchQuery(e.target.value)}
                />
                {isSearching && (
                    <button
                        type="button"
                        className="search-clear-btn"
                        onClick={clearSearch}
                        aria-label="Effacer la recherche"
                    >
                        <i className="fa-solid fa-xmark" />
                    </button>
                )}
                {/* Filtre par date d'archivage — même astuce que
                    DocumentsAccessible.tsx : texte par défaut (placeholder
                    lisible), bascule en <input type="date"> au focus pour
                    afficher le sélecteur natif. Se combine avec la recherche
                    texte ci-dessus (voir loadDocuments), pas un remplacement. */}
                <input
                    type={dateDebut ? 'date' : 'text'}
                    placeholder="Archivé depuis"
                    aria-label="Archivé depuis"
                    className="filter-input mes-docs-search-date"
                    value={dateDebut}
                    max={dateFin || undefined}
                    onChange={e => setDateDebut(e.target.value)}
                    onFocus={e => {
                        e.target.type = 'date';
                        try { e.target.showPicker?.(); } catch { /* geste utilisateur requis */ }
                    }}
                    onBlur={e => { if (!e.target.value) e.target.type = 'text'; }}
                />
                <input
                    type={dateFin ? 'date' : 'text'}
                    placeholder="Archivé jusqu'au"
                    aria-label="Archivé jusqu'au"
                    className="filter-input mes-docs-search-date"
                    value={dateFin}
                    min={dateDebut || undefined}
                    onChange={e => setDateFin(e.target.value)}
                    onFocus={e => {
                        e.target.type = 'date';
                        try { e.target.showPicker?.(); } catch { /* geste utilisateur requis */ }
                    }}
                    onBlur={e => { if (!e.target.value) e.target.type = 'text'; }}
                />
                <button
                    type="submit"
                    className="form-submit-btn mes-docs-search-btn"
                    disabled={listLoading}
                    aria-label="Lancer la recherche"
                >
                    <i className={`fa-solid ${listLoading ? 'fa-spinner fa-spin' : 'fa-magnifying-glass'}`} />
                </button>
            </form>

            {/* ── Barre de sélection multiple — vue LISTE seulement (n'apparaît
                que si au moins un document est sélectionné, Cmd/Ctrl+clic ou
                clic droit, voir handleClickCard/handleContextMenuCard). En
                vue GRILLE, ces mêmes actions vivent dans le petit menu
                contextuel ancré à la carte (contextMenuJsx) — les deux
                affichés en même temps encombraient l'écran, voir historique. */}
            {docsViewMode === 'list' && selectedDocIds.size > 0 && (
                <div className="selection-toolbar selection-toolbar-compact">
                    <span className="selection-toolbar-count">
                        {selectedDocIds.size} document{selectedDocIds.size > 1 ? 's' : ''} sélectionné{selectedDocIds.size > 1 ? 's' : ''}
                    </span>
                    <button
                        type="button"
                        className="details-close-btn"
                        onClick={annulerSelection}
                    >
                        Annuler la sélection
                    </button>
                    <button
                        type="button"
                        className="action-button"
                        onClick={() => setIsDeplacerOpen(true)}
                        disabled={docsSelectionnesGerables.length === 0}
                    >
                        <i className="fa-solid fa-folder-tree" /> Déplacer
                    </button>
                    <button
                        type="button"
                        className="action-button"
                        onClick={() => setIsEmplacementModalOpen(true)}
                        disabled={docsSelectionnesGerables.length === 0}
                    >
                        <i className="fa-solid fa-map-location-dot" /> Changer l'emplacement physique
                    </button>
                    <button
                        type="button"
                        className="action-button delete"
                        onClick={handleEnvoyerCorbeilleMasse}
                        disabled={suppressionMasseEnCours || docsSelectionnesGerables.length === 0}
                    >
                        {suppressionMasseEnCours
                            ? <><i className="fa-solid fa-spinner fa-spin" /> Envoi…</>
                            : <><i className="fa-solid fa-trash" /> Envoyer à la corbeille</>}
                    </button>
                </div>
            )}

            {/* ── Documents du dossier (grille ou table selon docsViewMode) ── */}
            {listLoading && documents.length === 0 ? (
                <div className="td-loading">
                    <i className="fa-solid fa-spinner fa-spin" /> Chargement...
                </div>
            ) : documents.length === 0 ? (
                <div className="td-empty">
                    <p>{isSearching ? 'Aucun résultat pour cette recherche.' : 'Aucun document dans ce dossier.'}</p>
                    {!isSearching && (
                        <button
                            className="form-submit-btn"
                            style={{ marginTop: '0.75rem' }}
                            onClick={() => {
                                if (activeFolder) {
                                    setVersionSource(null);
                                    setUploadTypeId(activeFolder.typeDocumentId);
                                    setIsUploadOpen(true);
                                }
                            }}
                        >
                            <i className="fa-solid fa-plus" /> Ajouter un document
                        </button>
                    )}
                </div>
            ) : docsViewMode === 'grid' ? (
                <>
                    <div
                        className="documents-grid"
                        onClick={e => { if (e.target === e.currentTarget) setSelectedDocIds(new Set()); }}
                    >
                        {documents.map(doc => (
                            <div
                                key={doc.documentId}
                                className={`doc-grid-card ${selectedDocIds.has(doc.documentId) ? 'td-row-selected' : ''}`}
                                onClick={e => handleClickCard(e, doc.documentId)}
                                onContextMenu={e => handleContextMenuCard(e, doc.documentId)}
                            >
                                <div
                                    className="doc-grid-preview"
                                    onClick={e => { if (e.metaKey || e.ctrlKey) return; openPdfViewer(doc); }}
                                    role="button"
                                    tabIndex={0}
                                    onKeyDown={e => e.key === 'Enter' && openPdfViewer(doc)}
                                    aria-label={`Lire ${doc.titre}`}
                                >
                                    <span className="ctx-anchor" data-ctx-anchor aria-hidden="true" />
                                    {previews[doc.documentId] ? (
                                        <img
                                            src={previews[doc.documentId]}
                                            alt=""
                                            className="doc-grid-preview-frame"
                                        />
                                    ) : previewsEchec.has(doc.documentId) ? (
                                        <div className="doc-grid-preview-loading doc-grid-preview-echec">
                                            <i className="fa-solid fa-file-pdf" />
                                        </div>
                                    ) : (
                                        <div className="doc-grid-preview-loading">
                                            <i className="fa-solid fa-spinner fa-spin" />
                                        </div>
                                    )}
                                    <span className="doc-grid-tag">PDF</span>
                                    <div className="doc-grid-preview-hint">
                                        <i className="fa-solid fa-eye" /> Lire
                                    </div>
                                </div>

                                <div className="doc-grid-body">
                                    <p className="doc-grid-title" title={doc.titre}>
                                        {doc.titre}
                                        <VersionBadge label={doc.versionLabel} />
                                        <SignatureBadge etat={doc.etatSignature} />
                                    </p>
                                    {/* Statut, accès et date d'archivage volontairement absents ici —
                                        déjà visibles dans le détail (bouton "i" ci-dessous). */}

                                    <div className="td-actions doc-grid-actions">
                                        <button
                                            className="action-button edit"
                                            onClick={() => openDetail(doc)}
                                            title="Détail et métadonnées"
                                        >
                                            <i className="fa-solid fa-circle-info" />
                                        </button>
                                        <button
                                            className="action-button"
                                            onClick={() => handleDownloadPdfA(doc)}
                                            disabled={downloadingId === doc.documentId + '_pdfa'}
                                            title="Télécharger PDF/A"
                                        >
                                            {downloadingId === doc.documentId + '_pdfa'
                                                ? <i className="fa-solid fa-spinner fa-spin" />
                                                : <i className="fa-solid fa-file-pdf" />
                                            }
                                        </button>
                                        {doc.access === 'PRIVE' && (
                                            <button
                                                className="action-button"
                                                onClick={() => {
                                                    setGroupeDocId(doc.documentId);
                                                    setGroupeDocTitre(doc.titre);
                                                    setIsGroupeOpen(true);
                                                }}
                                                title="Gérer le groupe d'accès"
                                            >
                                                <i className="fa-solid fa-users" />
                                            </button>
                                        )}
                                        {(!doc.versionLabel || doc.versionLabel === 'Final') && (
                                            <button
                                                className="action-button"
                                                onClick={() => openNewVersion(doc)}
                                                title="Déposer une nouvelle version"
                                            >
                                                <i className="fa-solid fa-code-branch" />
                                            </button>
                                        )}
                                        {doc.peutGererCorbeille && (
                                            <button
                                                className="action-button delete"
                                                onClick={() => handleEnvoyerCorbeilleRapide(doc)}
                                                title="Envoyer à la corbeille"
                                            >
                                                <i className="fa-solid fa-trash" />
                                            </button>
                                        )}
                                    </div>
                                </div>
                            </div>
                        ))}
                    </div>

                    {/* Pagination */}
                    {listPages > 1 && (
                        <div className="pagination">
                            <button
                                className="pagination-btn pagination-nav"
                                onClick={() => activeFolder && loadDocuments(activeFolder, listPage - 1, searchQuery || undefined)}
                                disabled={listPage === 1 || listLoading}
                            >‹</button>
                            <span className="pagination-btn pagination-active">
                                {listPage} / {listPages}
                            </span>
                            <button
                                className="pagination-btn pagination-nav"
                                onClick={() => activeFolder && loadDocuments(activeFolder, listPage + 1, searchQuery || undefined)}
                                disabled={listPage === listPages || listLoading}
                            >›</button>
                        </div>
                    )}
                </>
            ) : (
                <>
                    <div className="td-table-container">
                        <table className="td-table">
                            <thead>
                                <tr>
                                    <th>Titre</th>
                                    {/* Masquées sur écran réduit (voir Archiviste.css) — ne restent
                                        que Titre / Rétention / Actions, le reste redevient
                                        consultable via le détail ("i"). */}
                                    <th className="med-col-acces">Accès</th>
                                    <th className="med-col-statut">Statut</th>
                                    <th className="med-col-archive">Archivé le</th>
                                    <th>Rétention</th>
                                    <th>Actions</th>
                                </tr>
                            </thead>
                            <tbody>
                                {/* Cmd/Ctrl+clic = sélection multiple, clic droit = menu contextuel
                                    (Déplacer / Changer l'emplacement physique / Supprimer), voir
                                    handleClickCard/handleContextMenuCard. Double-clic pour lire un
                                    document, plus d'icône "œil" dédiée. */}
                                {documents.map(doc => (
                                    <tr
                                        key={doc.documentId}
                                        className={selectedDocIds.has(doc.documentId) ? 'td-row-selected' : undefined}
                                        onDoubleClick={() => openPdfViewer(doc)}
                                        onClick={e => handleClickCard(e, doc.documentId)}
                                        onContextMenu={e => handleContextMenuCard(e, doc.documentId)}
                                    >
                                        <td className="td-nom">
                                            {doc.titre}
                                            <VersionBadge label={doc.versionLabel} />
                                            <SignatureBadge etat={doc.etatSignature} />
                                        </td>
                                        <td className="med-col-acces">
                                            <span className={`doc-access-tag ${doc.access === 'PUBLIC' ? 'public' : 'prive'}`}>
                                                {doc.access === 'PUBLIC' ? 'Public' : 'Privé'}
                                            </span>
                                        </td>
                                        <td className="med-col-statut">
                                            <span className={`status-tag ${STATUS_CLASS[doc.status] ?? 'inactive'}`}>
                                                {STATUS_LABELS[doc.status] ?? doc.status}
                                            </span>
                                        </td>
                                        <td className="med-col-archive">{formatDate(doc.createAt)}</td>
                                        <td>{doc.retentionUntil ? formatDate(doc.retentionUntil) : 'Indéfinie'}</td>
                                        <td onClick={e => e.stopPropagation()} onDoubleClick={e => e.stopPropagation()}>
                                            <div className="td-actions">
                                                {/* Masqués sur écran réduit (voir Archiviste.css,
                                                    .med-actions-standalone) — repris dans le menu
                                                    "..." juste en dessous (Détail, Télécharger,
                                                    Nouvelle version, Corbeille — pas le groupe
                                                    d'accès, laissé de côté volontairement). */}
                                                <button
                                                    className="action-button edit med-actions-standalone"
                                                    onClick={() => openDetail(doc)}
                                                    title="Détail et métadonnées"
                                                >
                                                    <i className="fa-solid fa-circle-info" />
                                                </button>

                                                <button
                                                    className="action-button med-actions-standalone"
                                                    onClick={() => handleDownloadPdfA(doc)}
                                                    disabled={downloadingId === doc.documentId + '_pdfa'}
                                                    title="Télécharger PDF/A"
                                                >
                                                    {downloadingId === doc.documentId + '_pdfa'
                                                        ? <i className="fa-solid fa-spinner fa-spin" />
                                                        : <i className="fa-solid fa-file-pdf" />
                                                    }
                                                </button>

                                                {/* Groupe accès — uniquement en bouton autonome,
                                                    jamais dans le menu compact. */}
                                                {doc.access === 'PRIVE' && (
                                                    <button
                                                        className="action-button med-actions-standalone"
                                                        onClick={() => {
                                                            setGroupeDocId(doc.documentId);
                                                            setGroupeDocTitre(doc.titre);
                                                            setIsGroupeOpen(true);
                                                        }}
                                                        title="Gérer le groupe d'accès"
                                                    >
                                                        <i className="fa-solid fa-users" />
                                                    </button>
                                                )}

                                                {/* Nouvelle version — uniquement sur la dernière version (jamais versionné ou "Final") */}
                                                {(!doc.versionLabel || doc.versionLabel === 'Final') && (
                                                    <button
                                                        className="action-button med-actions-standalone"
                                                        onClick={() => openNewVersion(doc)}
                                                        title="Déposer une nouvelle version"
                                                    >
                                                        <i className="fa-solid fa-code-branch" />
                                                    </button>
                                                )}

                                                {doc.peutGererCorbeille && (
                                                    <button
                                                        className="action-button delete med-actions-standalone"
                                                        onClick={() => handleEnvoyerCorbeilleRapide(doc)}
                                                        title="Envoyer à la corbeille"
                                                    >
                                                        <i className="fa-solid fa-trash" />
                                                    </button>
                                                )}

                                                {/* Menu "..." compact — visible uniquement sous
                                                    1100px (voir Archiviste.css). */}
                                                <div className="action-menu-wrapper med-actions-compact">
                                                    <button
                                                        ref={(el) => { menuButtonRefs.current[doc.documentId] = el; }}
                                                        onClick={() => toggleCompactMenu(doc.documentId)}
                                                        className="action-button menu-toggle"
                                                        aria-label="Plus d'actions"
                                                        aria-expanded={openMenuDocId === doc.documentId}
                                                    >
                                                        <i className="fa-solid fa-ellipsis" />
                                                    </button>

                                                    {openMenuDocId === doc.documentId && menuPos && createPortal(
                                                        <div
                                                            ref={menuRef}
                                                            className="action-menu"
                                                            style={{ position: 'fixed', top: menuPos.top, left: menuPos.left, transform: 'translateX(-100%)' }}
                                                        >
                                                            <button
                                                                onClick={() => { closeCompactMenu(); openDetail(doc); }}
                                                                className="action-menu-item"
                                                            >
                                                                <i className="fa-solid fa-circle-info" /> Détail
                                                            </button>
                                                            <button
                                                                onClick={() => { closeCompactMenu(); handleDownloadPdfA(doc); }}
                                                                className="action-menu-item"
                                                            >
                                                                <i className="fa-solid fa-file-pdf" /> Télécharger
                                                            </button>
                                                            {(!doc.versionLabel || doc.versionLabel === 'Final') && (
                                                                <button
                                                                    onClick={() => { closeCompactMenu(); openNewVersion(doc); }}
                                                                    className="action-menu-item"
                                                                >
                                                                    <i className="fa-solid fa-code-branch" /> Nouvelle version
                                                                </button>
                                                            )}
                                                            {doc.peutGererCorbeille && (
                                                                <button
                                                                    onClick={() => { closeCompactMenu(); handleEnvoyerCorbeilleRapide(doc); }}
                                                                    className="action-menu-item"
                                                                >
                                                                    <i className="fa-solid fa-trash" /> Envoyer à la corbeille
                                                                </button>
                                                            )}
                                                        </div>,
                                                        document.body
                                                    )}
                                                </div>
                                            </div>
                                        </td>
                                    </tr>
                                ))}
                            </tbody>
                        </table>
                    </div>

                    {/* Pagination */}
                    {listPages > 1 && (
                        <div className="pagination">
                            <button
                                className="pagination-btn pagination-nav"
                                onClick={() => activeFolder && loadDocuments(activeFolder, listPage - 1, searchQuery || undefined)}
                                disabled={listPage === 1 || listLoading}
                            >‹</button>
                            <span className="pagination-btn pagination-active">
                                {listPage} / {listPages}
                            </span>
                            <button
                                className="pagination-btn pagination-nav"
                                onClick={() => activeFolder && loadDocuments(activeFolder, listPage + 1, searchQuery || undefined)}
                                disabled={listPage === listPages || listLoading}
                            >›</button>
                        </div>
                    )}
                </>
            )}

            {/* ── Modal détail ── */}
            <Modal
                isOpen={isDetailOpen}
                onClose={() => { setIsDetailOpen(false); setDetail(null); setMetaEditAuto(false); }}
                title="Détail du document"
            >
                {detailLoading ? (
                    <div className="td-loading">
                        <i className="fa-solid fa-spinner fa-spin" /> Chargement...
                    </div>
                ) : detail ? (
                    <DocumentDetailPanel
                        detail={detail}
                        onSelectVersion={openDetailById}
                        onRemplacer={handleRemplacerCorrompu}
                        onSupprimer={handleEnvoyerCorbeille}
                        onRestaurer={handleRestaurerCorbeille}
                        suppressionLoading={suppressionLoading}
                        onGenererAttestation={handleGenererAttestation}
                        attestationUrl={attestationUrl}
                        attestationLoading={attestationLoading}
                        onEmplacementChange={(d) => {
                            // Reclassement / déplacement : la fiche ouverte ET les listes derrière elle (dossiers par type et leurs
                            // compteurs, documents du dossier ouvert) sont rechargées tout de suite.
                            setDetail(d);
                            loadFolders();
                            if (activeFolder) loadDocuments(activeFolder, listPage, searchQuery);
                        }}
                        demarrerEditionMeta={metaEditAuto}
                        onEditionMetaDemarree={() => setMetaEditAuto(false)}
                    />
                ) : (
                    <div className="td-empty"><p>Impossible de charger le détail.</p></div>
                )}
            </Modal>

            {/* ── Modal groupe ── */}
            <Modal
                isOpen={isGroupeOpen}
                onClose={() => setIsGroupeOpen(false)}
                title="Gestion du groupe d'accès"
            >
                {groupeDocId && (
                    <GestionGroupe
                        documentId={groupeDocId}
                        documentTitre={groupeDocTitre}
                        onClose={() => setIsGroupeOpen(false)}
                    />
                )}
            </Modal>

            {/* ── Modal upload — TOUJOURS le même composant ImportDocuments,
                que ce soit "Archiver" (barre latérale), le "+" d'un dossier,
                ou "Déposer une nouvelle version" : une seule interface
                d'import dans toute l'application. versionSource bascule
                juste son mode interne (type verrouillé, un seul fichier,
                pas de "Lien"/dossier entier) via la prop precedentDocument —
                voir ImportDocuments.tsx pour le détail de cette adaptation. */}
            <Modal
                isOpen={isUploadOpen}
                onClose={closeUpload}
                title={versionSource ? 'Déposer une nouvelle version' : 'Ajouter un document'}
                size="large"
            >
                <ImportDocuments
                    onsuccess={handleUploadSuccess}
                    preselectedTypeId={uploadTypeId}
                    precedentDocument={versionSource}
                />
            </Modal>

            {contextMenuJsx}

            {uoIdArchiviste != null && (
                <>
                    <DeplacerDossierModal
                        isOpen={isDeplacerOpen}
                        onClose={() => setIsDeplacerOpen(false)}
                        uoId={uoIdArchiviste}
                        documents={docsSelectionnesGerables}
                        onSuccess={() => {
                            annulerSelection();
                            loadFolders();
                            if (activeFolder) loadDocuments(activeFolder, listPage);
                        }}
                    />
                    <EmplacementPhysiqueModal
                        isOpen={isEmplacementModalOpen}
                        onClose={() => setIsEmplacementModalOpen(false)}
                        uoId={uoIdArchiviste}
                        documentIds={docsSelectionnesGerables.map(d => d.documentId)}
                        onSuccess={() => {
                            annulerSelection();
                            loadFolders();
                            if (activeFolder) loadDocuments(activeFolder, listPage);
                        }}
                    />
                </>
            )}
        </div>
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Sous-composant : panneau de détail
// ─────────────────────────────────────────────────────────────────────────────

function DocumentDetailPanel({
    detail,
    onSelectVersion,
    onRemplacer,
    onSupprimer,
    onRestaurer,
    suppressionLoading,
    onGenererAttestation,
    attestationUrl,
    attestationLoading,
    onEmplacementChange,
    demarrerEditionMeta,
    onEditionMetaDemarree,
}: {
    detail: DocumentDetailDto;
    onSelectVersion?: (documentId: string) => void;
    onRemplacer?: (detail: DocumentDetailDto) => void;
    onSupprimer?: (documentId: string) => void;
    onRestaurer?: (documentId: string) => void;
    suppressionLoading?: boolean;
    onGenererAttestation?: (documentId: string) => void;
    attestationUrl?: string | null;
    attestationLoading?: boolean;
    onEmplacementChange?: (updated: DocumentDetailDto) => void;
    demarrerEditionMeta?: boolean;
    onEditionMetaDemarree?: () => void;
}) {
    const STATUS_LABELS: Record<string, string> = {
        ACTIVE: 'Actif', PENDING: 'En attente',
        ACTIVE_WARNING: 'Avertissement', CORRUPTED: 'Corrompu', MISSING: 'Introuvable', CORBEILLE: 'Dans la corbeille', DELETED: 'Supprimé',
    };

    return (
        <div className="doc-detail">
            <div className="details-row">
                <strong>Titre :</strong> {detail.titre}
                <VersionBadge label={detail.versionLabel} />
                <SignatureBadge etat={detail.etatSignature} />
            </div>
            <div className="details-row">
                <strong>Type :</strong> {detail.typeDocumentNom}
            </div>
            <div className="details-row">
                <strong>Statut :</strong>
                <span className={`status-tag ${detail.status === 'ACTIVE' ? 'active' : 'inactive'}`}>
                    {STATUS_LABELS[detail.status] ?? detail.status}
                </span>
            </div>

            {/* Dans la corbeille — restaurable jusqu'à la purge définitive.
                Reste identifiable comme "corrompu" s'il l'était avant d'y être
                envoyé (statutAvantCorbeille), badge inclus. */}
            {detail.status === 'CORBEILLE' && (
                <div className="corruption-banner">
                    <div className="corruption-banner-header">
                        <i className="fa-solid fa-trash" />
                        <span>
                            Document dans la corbeille
                            {detail.statutAvantCorbeille === 'CORRUPTED' && ' — corrompu'}
                            {detail.statutAvantCorbeille === 'MISSING' && ' — fichier introuvable'}
                            {detail.corruptionRaison ? ` (${detail.corruptionRaison})` : ''}
                        </span>
                    </div>
                    {detail.suppressionPrevueLe && (
                        <p className="corruption-banner-suppression">
                            <i className="fa-solid fa-clock" /> Suppression définitive prévue le{' '}
                            {new Date(detail.suppressionPrevueLe).toLocaleDateString('fr-FR')}.
                        </p>
                    )}
                    {detail.peutGererCorbeille && (
                        <div className="corruption-banner-actions">
                            <button
                                type="button"
                                className="form-submit-btn up-submit"
                                onClick={() => onRestaurer?.(detail.documentId)}
                                disabled={suppressionLoading}
                            >
                                {suppressionLoading
                                    ? <><i className="fa-solid fa-spinner fa-spin" /> …</>
                                    : <><i className="fa-solid fa-clock-rotate-left" /> Restaurer</>}
                            </button>
                        </div>
                    )}
                </div>
            )}

            {/* Corrompu, pas encore envoyé à la corbeille. */}
            {(detail.status === 'CORRUPTED' || detail.status === 'MISSING') && (
                <div className="corruption-banner">
                    <div className="corruption-banner-header">
                        <i className="fa-solid fa-triangle-exclamation" />
                        <span>
                            {detail.status === 'MISSING'
                                ? 'Fichier introuvable dans le stockage — rien n\'indique qu\'il a été modifié ; '
                                  + 'le document redeviendra actif s\'il est retrouvé intact au prochain contrôle'
                                : `Document corrompu${detail.corruptionRaison ? ` — ${detail.corruptionRaison}` : ''}`}
                        </span>
                    </div>

                    {detail.peutGererCorbeille && (
                        <div className="corruption-banner-actions">
                            <button
                                type="button"
                                className="form-submit-btn up-submit"
                                onClick={() => onRemplacer?.(detail)}
                            >
                                <i className="fa-solid fa-file-arrow-up" /> Corriger en remplaçant le fichier
                            </button>
                            <button
                                type="button"
                                className="corruption-delete-btn"
                                onClick={() => onSupprimer?.(detail.documentId)}
                                disabled={suppressionLoading}
                            >
                                {suppressionLoading
                                    ? <><i className="fa-solid fa-spinner fa-spin" /> …</>
                                    : <><i className="fa-solid fa-trash" /> Envoyer à la corbeille</>}
                            </button>
                        </div>
                    )}
                </div>
            )}

            {/* Document sain, pas dans la corbeille — suppression volontaire
                disponible pour n'importe quel document, plus seulement un
                corrompu. */}
            {detail.status !== 'CORRUPTED' && detail.status !== 'MISSING' && detail.status !== 'CORBEILLE' && detail.peutGererCorbeille && (
                <div className="details-row">
                    <button
                        type="button"
                        className="corruption-delete-btn"
                        onClick={() => onSupprimer?.(detail.documentId)}
                        disabled={suppressionLoading}
                    >
                        {suppressionLoading
                            ? <><i className="fa-solid fa-spinner fa-spin" /> …</>
                            : <><i className="fa-solid fa-trash" /> Envoyer à la corbeille</>}
                    </button>
                </div>
            )}

            <div className="details-row">
                <strong>Accès :</strong>
                <span className={`doc-access-tag ${detail.access === 'PUBLIC' ? 'public' : 'prive'}`}>
                    {detail.access === 'PUBLIC' ? 'Public' : 'Privé'}
                </span>
            </div>
            <AccesToggleSection detail={detail} onUpdated={onEmplacementChange} />
            <div className="details-row">
                <strong>Archivé le :</strong> {detail.createAt ? new Date(detail.createAt).toLocaleDateString('fr-FR') : '—'}
            </div>
            <div className="details-row">
                <strong>Rétention jusqu'au :</strong> {detail.retentionUntil ?? 'Indéfinie'}
            </div>
            <div className="details-row">
                <strong>Version :</strong> {detail.version}
            </div>

            <EmplacementPhysiqueSection detail={detail} />

            <div className="details-row">
                <strong>Activité :</strong> {detail.activite ?? 'Non classé'}
                {detail.activite && !detail.activiteSurDocument ? '' : ''}
            </div>

            <DossierAttachSection detail={detail} />

            {detail.pdfaSha256 && (
                <div className="details-row">
                    <strong>Hash PDF/A :</strong>
                    <span className="up-hash">{detail.pdfaSha256.slice(0, 16)}…</span>
                </div>
            )}

            <MetaDataEditSection
                detail={detail}
                peutModifier={detail.peutModifierEmplacement}
                onUpdated={onEmplacementChange}
                demarrerEnEdition={demarrerEditionMeta}
                onEditionDemarree={onEditionMetaDemarree}
            />

            <ReclasserSection detail={detail} onUpdated={onEmplacementChange} />

            {detail.historiqueVersions.length > 0 && (
                <div className="version-history">
                    <p className="version-history-title">Historique des versions</p>
                    <ul className="version-history-list">
                        {detail.historiqueVersions.map((v) => (
                            <li key={v.documentId}>
                                <button
                                    type="button"
                                    className={`version-history-item ${v.documentId === detail.documentId ? 'version-history-item-current' : ''}`}
                                    onClick={() => onSelectVersion?.(v.documentId)}
                                    disabled={v.documentId === detail.documentId}
                                    title={v.estVersionActuelle ? 'Version actuelle de la chaîne' : undefined}
                                >
                                    <span>{v.versionLabel ?? `Version ${v.version}`}</span>
                                    <span className="version-history-meta">
                                        {v.uploadedByNom ?? ''}
                                        {v.createAt ? ` · ${new Date(v.createAt).toLocaleDateString('fr-FR')}` : ''}
                                    </span>
                                </button>
                            </li>
                        ))}
                    </ul>
                </div>
            )}

            {onGenererAttestation && detail.status !== 'DELETED' && (
                <div className="attestation-section">
                    <p className="detail-meta-title">Attestation d'archivage</p>
                    {attestationUrl ? (
                        <div className="attestation-lien">
                            <input type="text" readOnly value={attestationUrl}
                                onFocus={(e) => e.currentTarget.select()} />
                            <a href={attestationUrl} target="_blank" rel="noreferrer"
                                className="attestation-ouvrir-btn">
                                <i className="fa-solid fa-arrow-up-right-from-square" /> Ouvrir
                            </a>
                        </div>
                    ) : (
                        <button
                            type="button"
                            className="attestation-generer-btn"
                            onClick={() => onGenererAttestation(detail.documentId)}
                            disabled={attestationLoading}
                        >
                            {attestationLoading
                                ? <><i className="fa-solid fa-spinner fa-spin" /> Génération…</>
                                : <><i className="fa-solid fa-certificate" /> Générer une attestation</>}
                        </button>
                    )}
                </div>
            )}

            {/* Journal du document : espace archiviste, donc toujours autorisé (le serveur le vérifie aussi). */}
            <SignaturesSection documentId={detail.documentId} etat={detail.etatSignature} />
            <DocumentJournal documentId={detail.documentId} />
        </div>
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Sous-composant : bascule PUBLIC ↔ PRIVÉ après coup
// ─────────────────────────────────────────────────────────────────────────────

function AccesToggleSection({
    detail,
    onUpdated,
}: {
    detail: DocumentDetailDto;
    onUpdated?: (updated: DocumentDetailDto) => void;
}) {
    const notify = useNotify();
    const confirm = useConfirm();
    const [saving, setSaving] = useState(false);

    if (!detail.peutModifierAcces) {
        return null;
    }

    const rendrePrive = async (groupeMembresIds: string[]) => {
        setSaving(true);
        try {
            const updated = await modifierAcces(detail.documentId, 'PRIVE', groupeMembresIds);
            onUpdated?.(updated);
            notify.success('Document rendu privé');
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors du changement d\'accès');
        } finally {
            setSaving(false);
        }
    };

    const rendrePublic = async () => {
        if (!(await confirm('Rendre ce document public ? Il deviendra visible par tous les membres de son UO.'))) return;
        setSaving(true);
        try {
            const updated = await modifierAcces(detail.documentId, 'PUBLIC');
            onUpdated?.(updated);
            notify.success('Document rendu public');
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors du changement d\'accès');
        } finally {
            setSaving(false);
        }
    };

    return (
        <div className="details-row">
            <ChangerAccesPanel
                accesActuel={detail.access as 'PUBLIC' | 'PRIVE'}
                uoId={detail.uniteOrganisationnelleId}
                saving={saving}
                onRendrePrive={rendrePrive}
                onRendrePublic={rendrePublic}
            />
        </div>
    );
}

// EmplacementPhysiqueSection : voir components/EmplacementPhysiqueSection.tsx
// — partagé avec document/DocumentsAccessible.tsx, plus de copie locale ici.

// DossierAttachSection : voir components/DossierAttachSection.tsx — partagé
// avec document/DocumentsAccessible.tsx, plus de copie locale ici.

// ─────────────────────────────────────────────────────────────────────────────
// Sous-composant : métadonnées (affichage + correction)
// ─────────────────────────────────────────────────────────────────────────────

function MetaDataEditSection({
    detail,
    peutModifier,
    onUpdated,
    demarrerEnEdition,
    onEditionDemarree,
}: {
    detail: DocumentDetailDto;
    peutModifier?: boolean;
    onUpdated?: (updated: DocumentDetailDto) => void;
    /** Ouvre directement le formulaire (action "Modifier" du menu contextuel) — une seule fois. */
    demarrerEnEdition?: boolean;
    onEditionDemarree?: () => void;
}) {
    const [editing, setEditing] = useState(false);
    const [typeDef, setTypeDef] = useState<TypeDocumentDto | null>(null);
    const [loadingType, setLoadingType] = useState(false);
    const [values, setValues] = useState<Record<string, string>>({});
    const [saving, setSaving] = useState(false);
    const notify = useNotify();

    const ouvrirEdition = async () => {
        setEditing(true);
        setLoadingType(true);
        try {
            const td = await getTypeDocumentById(detail.typeDocumentId);
            setTypeDef(td);
            // detail.metaData[i].typeValeur porte le NOM du champ (voir
            // DocumentService.getDetail côté serveur), pas son type — on
            // s'en sert ici pour retrouver la valeur actuelle de chaque champ.
            const seed: Record<string, string> = {};
            td.metaData.forEach(m => {
                const actuel = detail.metaData.find(dm => dm.typeValeur === m.nom);
                seed[m.nom] = actuel?.valeur ?? '';
            });
            setValues(seed);
        } catch {
            notify.error('Impossible de charger la définition des métadonnées de ce type');
        } finally {
            setLoadingType(false);
        }
    };

    useEffect(() => {
        if (demarrerEnEdition && peutModifier) {
            ouvrirEdition();
            onEditionDemarree?.();
        }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    const enregistrer = async () => {
        if (!typeDef) return;
        setSaving(true);
        try {
            const payload = typeDef.metaData.map(m => ({ nom: m.nom, valeur: values[m.nom] ?? '' }));
            const updated = await modifierMetaDataDocument(detail.documentId, payload);
            onUpdated?.(updated);
            setEditing(false);
        } catch (err: any) {
            notify.error(err.message ?? 'Erreur lors de l\'enregistrement');
        } finally {
            setSaving(false);
        }
    };

    if (!editing) {
        if (detail.metaData.length === 0 && !peutModifier) return null;
        return (
            <div className="detail-meta-section">
                <div className="detail-meta-header-row">
                    <p className="detail-meta-title">Métadonnées</p>
                    {peutModifier && (
                        <button type="button" className="details-close-btn" onClick={ouvrirEdition}>
                            <i className="fa-solid fa-pen" /> Modifier
                        </button>
                    )}
                </div>
                {detail.metaData.length > 0 ? (
                    <div className="detail-meta-grid">
                        {detail.metaData.map((m, i) => (
                            <div key={i} className="detail-meta-item">
                                <span className="detail-meta-type">{m.typeValeur}</span>
                                <span className="detail-meta-value">{m.valeur ?? '—'}</span>
                            </div>
                        ))}
                    </div>
                ) : (
                    <p className="td-detail-empty">Aucune métadonnée renseignée.</p>
                )}
            </div>
        );
    }

    return (
        <div className="detail-meta-section">
            <p className="detail-meta-title">Modifier les métadonnées</p>
            {loadingType ? (
                <i className="fa-solid fa-spinner fa-spin" />
            ) : typeDef ? (
                <div className="meta-fields">
                    {typeDef.metaData.map(m => (
                        <MetaDataField
                            key={m.nom}
                            nom={m.nom}
                            type={m.metaDataType}
                            obligatoire={m.obligatoire}
                            value={values[m.nom] ?? ''}
                            onChange={v => setValues(prev => ({ ...prev, [m.nom]: v }))}
                        />
                    ))}
                </div>
            ) : null}
            <div className="pl-form-actions">
                <button type="button" className="attestation-generer-btn" disabled={saving} onClick={enregistrer}>
                    {saving ? 'Enregistrement…' : 'Enregistrer'}
                </button>
                <button type="button" className="details-close-btn" onClick={() => setEditing(false)}>Annuler</button>
            </div>
        </div>
    );
}

export default MesDocumentsArchiviste;