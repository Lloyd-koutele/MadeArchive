import { useEffect, useState } from 'react';
import '../Style/Page/Sidebar.css';
import { getCurrentUserRole, getUserRoles, logout, ROUTES } from '../auth/authService';
import { getMyUO } from '../services/organisation/UOService';
import NotificationBell from './NotificationBell';
import AccueilSignature from '../signature/AccueilSignature';
import { useCompteursSignature } from '../services/signature/SignatureService';

interface SidebarProps {
    title: string;
    children: React.ReactNode;
    /** Optionnel — rend l'en-tête (logo + libellé du panneau) cliquable,
     *  pour un retour rapide à la vue principale quand la sidebar n'a plus
     *  de bouton dédié pour ça (voir ArchivisteDasboard, qui n'a que "Mon
     *  Profil" comme autre destination). Pas d'effet si omis (autres
     *  consommateurs de Sidebar inchangés). */
    onTitleClick?: () => void;
}

const ROLE_LABELS: Record<string, string> = {
    ADMIN: 'Administrateur',
    ADMIN_UO: "Administrateur d'unité",
    RESPONSABLE_UO: "Responsable d'unité",
    ARCHIVISTE: 'Archiviste',
    USER: 'Utilisateur'
};

// Mapping rôle → route : une seule source de vérité (authService.ROUTES), pas de
// copie locale — c'est justement cette duplication (trois copies désynchronisées :
// ici, App.tsx, authService.tsx) qui avait laissé une ancienne route trainer alors
// que la route réelle avait changé.
const ROLE_ROUTES = ROUTES;

// Libellé du panneau. ADMIN et ADMIN_UO partagent le même intitulé : la
// distinction se fait par l'UO affichée juste en dessous (un ADMIN global n'en a pas).
const PANEL_LABELS: Record<string, string> = {
    ADMIN:    'Admin Panel',
    ADMIN_UO: 'Admin Panel',
    RESPONSABLE_UO: 'Responsable Panel',
    ARCHIVISTE:   'Archiviste Panel',
    USER:     'User Panel'
};

// Monogramme affiché au-dessus du libellé.
const PANEL_INITIALES: Record<string, string> = {
    ADMIN:    'A',
    ADMIN_UO: 'A',
    RESPONSABLE_UO: 'R',
    ARCHIVISTE:   'Ar',
    USER:     'U'
};

// Même seuil que le tiroir mobile défini dans Sidebar.css (@media max-width) —
// une seule valeur, référencée des deux côtés (JS et CSS ne peuvent pas
// partager une variable native pour un media query), pour ne jamais les
// désynchroniser.
const MOBILE_BREAKPOINT = '(max-width: 768px)';

function Sidebar({ title, children, onTitleClick }: SidebarProps) {
    // Fermée par défaut sur petit écran (comme le menu burger de la page
    // d'accueil), ouverte par défaut ailleurs — évalué au premier rendu, pas
    // après coup, pour ne jamais afficher la sidebar grande ouverte une
    // fraction de seconde sur mobile avant de se refermer.
    const [open, setOpen] = useState(() => !window.matchMedia(MOBILE_BREAKPOINT).matches);
    const [switching, setSwitching] = useState(false);

    // Re-synchronise l'état ouvert/fermé quand on FRANCHIT le seuil (rotation
    // d'écran, redimensionnement de fenêtre) — pas à chaque pixel de
    // redimensionnement : matchMedia ne déclenche 'change' qu'au passage du
    // seuil, donc ça ne vient jamais écraser un choix manuel de
    // l'utilisateur tant qu'il reste dans le même palier.
    useEffect(() => {
        const mql = window.matchMedia(MOBILE_BREAKPOINT);
        const handleChange = (e: MediaQueryListEvent) => setOpen(!e.matches);
        mql.addEventListener('change', handleChange);
        return () => mql.removeEventListener('change', handleChange);
    }, []);

    const roles = getUserRoles();
    const compteurs = useCompteursSignature();
    const currentPath = window.location.pathname;
    // currentPath.startsWith(path) seul confondrait "/admin_uo" avec le préfixe
    // "/admin" (c'est un préfixe de CARACTÈRES, pas de SEGMENT d'URL) — exiger une
    // égalité exacte ou un "/" juste après le préfixe évite cette collision tout en
    // gardant la correspondance pour un futur sous-chemin (ex. "/archiviste/documents/123").
    const currentRole = Object.entries(ROLE_ROUTES)
        .find(([, path]) => currentPath === path || currentPath.startsWith(path + '/'))?.[0] || '';

    // Le rôle affiché suit l'interface réellement ouverte (utile quand l'utilisateur
    // cumule plusieurs rôles et bascule) ; à défaut, son rôle principal.
    const roleAffiche = currentRole || getCurrentUserRole() || '';
    const panelLabel  = PANEL_LABELS[roleAffiche] ?? (title ? `${title} Panel` : 'Panel');
    const initiale    = PANEL_INITIALES[roleAffiche] ?? panelLabel.charAt(0).toUpperCase();

    // Affichée pour tout rôle rattaché à UNE UO précise — jamais pour un ADMIN
    // global, qui n'en a pas. Pour ADMIN_UO, c'est bien SA propre UO (via
    // getMyUO() ci-dessous), pas celle en cours de navigation dans l'arbre
    // (currentUOId côté AdminUoDashboard) : l'arbre peut se déplacer sur une
    // UO descendante sans que ça change qui administre le compte.
    const afficheUO = roleAffiche === 'ARCHIVISTE' || roleAffiche === 'USER' || roleAffiche === 'ADMIN_UO' || roleAffiche === 'RESPONSABLE_UO';

    // undefined = en cours de chargement, null = aucune UO rattachée
    const [uoNom, setUoNom] = useState<string | null | undefined>(undefined);

    useEffect(() => {
        if (!afficheUO) return;          // pas d'appel réseau inutile côté admin
        let annule = false;
        getMyUO()
            .then((uo: { nom?: string } | null) => {
                if (!annule) setUoNom(uo?.nom ?? null);
            })
            .catch(() => {
                // 404 / pas de rattachement : cas normal pour un ADMIN global
                if (!annule) setUoNom(null);
            });
        return () => { annule = true; };
    }, [afficheUO]);

    const handleRoleSwitch = (e: React.ChangeEvent<HTMLSelectElement>) => {
        const selected = e.target.value;
        if (selected && selected !== currentRole) {
            // Navigation lancée immédiatement — l'overlay ci-dessous couvre le
            // temps RÉEL de chargement de la nouvelle page (celui-ci n'est pas
            // instantané, contrairement à l'ancien délai artificiel), sans en
            // rajouter un de plus.
            setSwitching(true);
            window.location.replace(ROLE_ROUTES[selected]);
        }
    };

    const handleLogout = async () => {
        await logout();
        window.location.replace('/login');
    };

    return (
        <>
        <AccueilSignature />
        {/* Fond assombri derrière le tiroir — uniquement visible/cliquable sur
            mobile (voir Sidebar.css) : sur desktop la sidebar pousse déjà le
            contenu plutôt que de le recouvrir, aucun fond n'est nécessaire. */}
        {open && (
            <div
                className='sidebar-backdrop'
                onClick={() => setOpen(false)}
                aria-hidden='true'
            />
        )}
        {switching && (
            <div className='sidebar-switching-overlay'>
                <i className='fa-solid fa-spinner fa-spin' />
                <span>Changement d'interface…</span>
            </div>
        )}
        <aside className={open ? 'sidebar sidebar-open' : 'sidebar sidebar-closed'}>
            <div className='sidebar-header'>
                <NotificationBell />
                <button
                    onClick={() => setOpen(!open)}
                    className='toggle-button'
                    aria-label={open ? "Fermer le menu" : "Ouvrir le menu"}
                >
                    <i className={open ? 'fa-solid fa-xmark' : 'fa-solid fa-bars'}></i>
                </button>
            </div>

            {open && title && (
                <div
                    className={`sidebar-profile-header${onTitleClick ? ' sidebar-profile-header-clickable' : ''}`}
                    onClick={onTitleClick}
                    role={onTitleClick ? 'button' : undefined}
                    tabIndex={onTitleClick ? 0 : undefined}
                >
                    <div className='sidebar-logo-mark' aria-hidden='true'>{initiale}</div>
                    <div className='sidebar-identity'>
                        <h2 className='sidebar-panel-title'>{panelLabel}</h2>
                        {afficheUO && (
                            <span className='sidebar-panel-uo' title={uoNom ?? undefined}>
                                {uoNom === undefined ? '…' : (uoNom || 'Pas de UO')}
                            </span>
                        )}
                    </div>
                </div>
            )}

            {/* Liste déroulante de switch — uniquement si 2 rôles ou plus */}
            {open && roles.length >= 2 && roles.includes(currentRole) && (
                <div className='sidebar-role-switcher'>
                    <select
                        value={currentRole}
                        onChange={handleRoleSwitch}
                        className='role-select'
                        aria-label="Changer d'interface"
                        disabled={switching}
                    >
                        {roles.map(role => (
                            <option key={role} value={role}>
                                {ROLE_LABELS[role] || role}
                            </option>
                        ))}
                    </select>
                </div>
            )}

            {open && (
                <div className='sidebar-content'>
                    {/* Responsable ou suppléant du moment, depuis n'importe quel espace */}
                    {compteurs?.signataire && roleAffiche !== 'RESPONSABLE_UO' && (
                        <div className='main-header'>
                            <button className='sidebar-btn' onClick={() => window.location.assign(ROLE_ROUTES.RESPONSABLE_UO)}>
                                <i className='fa-solid fa-signature' /> À signer
                                {compteurs.obligatoires > 0 && <span className='sig-pastille'>{compteurs.obligatoires}</span>}
                            </button>
                        </div>
                    )}
                    {children}
                </div>
            )}

            {open && (
                <button
                    className='logout-button'
                    onClick={handleLogout}
                >
                    Se déconnecter
                </button>
            )}
        </aside>
        </>
    );
}

export default Sidebar;