import { useEffect, useMemo, useState } from 'react';
import type { PhysicalLocationNodeDto } from '../services/organisation/PhysicalLocationService';
import '../Style/organisation/EmplacementTreePicker.css';

interface Props {
    /** Arborescence COMPLÈTE des emplacements de l'UO. */
    arbre: PhysicalLocationNodeDto[];
    /** Id des points de stockage assignables à ce lot (compatibles avec son type/dossier — filtre du serveur). */
    compatibles: Set<string>;
    /** Point de stockage choisi ('' = aucun). */
    value: string;
    onChange: (id: string) => void;
    /** Chemin conseillé (dossiers voisins, sinon même type) : sa branche est dépliée d'office et surlignée. */
    conseilleId?: string | null;
    /** « + ici » sur un chemin : ouvre la modification de sa branche avec le nouveau point de stockage déjà ajouté. */
    onAjouterIci: (chemin: PhysicalLocationNodeDto) => void;
    /** Uniquement quand l'unité n'a encore AUCUN emplacement : crée la première arborescence. */
    onCreerPremier?: () => void;
}

/** Ids des ancêtres de chaque nœud demandé (pour déplier les branches utiles). */
function ancetres(noeuds: PhysicalLocationNodeDto[], cibles: Set<string>, pile: string[] = [], sortie = new Set<string>()): Set<string> {
    for (const n of noeuds) {
        if (cibles.has(n.id)) pile.forEach(id => sortie.add(id));
        ancetres(n.children, cibles, [...pile, n.id], sortie);
    }
    return sortie;
}

/** Chemin lisible d'un nœud (« Bâtiment A › Salle 2 › Carton A »), null s'il n'est plus dans l'arbre. */
function cheminDe(noeuds: PhysicalLocationNodeDto[], id: string, prefixe: string[] = []): string | null {
    for (const n of noeuds) {
        const chemin = [...prefixe, n.name];
        if (n.id === id) return chemin.join(' › ');
        const dansEnfants = cheminDe(n.children, id, chemin);
        if (dansEnfants) return dansEnfants;
    }
    return null;
}

/** Raison pour laquelle un point de stockage ne peut pas recevoir ce lot (null = il le peut). */
function raisonIndisponible(n: PhysicalLocationNodeDto, compatible: boolean): string | null {
    const plein = n.capaciteMax != null && n.nombreDocuments >= n.capaciteMax;
    if (!compatible) {
        if (n.modeContrainte === 'DOSSIER') return `réservé au dossier ${n.dossierNom ?? ''}`.trim();
        if (n.modeContrainte === 'TYPE_UNIQUE') return `réservé au type ${n.typeDocumentAccepteNom ?? ''}`.trim();
        return 'non compatible';
    }
    return plein ? 'plein' : null;
}

/**
 * Choix de l'emplacement physique des originaux : l'arborescence complète, chaque chemin présenté avec ses enfants.
 * Les points de stockage compatibles se choisissent d'un clic ; les autres restent visibles, grisés avec leur raison
 * (réservé à un autre dossier ou type, plein). Chaque chemin actif a un bouton « + ici » pour y créer le point de
 * stockage du lot en modifiant la branche à sa guise.
 */
function EmplacementTreePicker({ arbre, compatibles, value, onChange, conseilleId, onAjouterIci, onCreerPremier }: Props) {
    const [ouverts, setOuverts] = useState<Set<string>>(new Set());

    // Branches utiles dépliées d'office : celle du chemin conseillé et celle du point de stockage choisi.
    const aDeplier = useMemo(() => {
        const cibles = new Set<string>();
        if (conseilleId) cibles.add(conseilleId);
        if (value) cibles.add(value);
        const ids = ancetres(arbre, cibles);
        if (conseilleId) ids.add(conseilleId);
        return ids;
    }, [arbre, conseilleId, value]);
    useEffect(() => {
        setOuverts(prec => new Set([...prec, ...aDeplier]));
    }, [aDeplier]);

    const cheminChoisi = value ? cheminDe(arbre, value) : null;

    const basculer = (id: string) => setOuverts(prec => {
        const n = new Set(prec);
        if (n.has(id)) n.delete(id); else n.add(id);
        return n;
    });

    const rendre = (noeuds: PhysicalLocationNodeDto[], niveau: number): React.ReactNode =>
        noeuds.filter(n => n.status === 'ACTIVE').map(n => {
            const marge = { paddingLeft: `${0.5 + niveau * 1.1}rem` };
            if (n.storagePoint) {
                const raison = raisonIndisponible(n, compatibles.has(n.id));
                const choisi = value === n.id;
                return (
                    <button
                        key={n.id}
                        type="button"
                        className={`ep-ligne ep-stockage ${choisi ? 'choisi' : ''} ${raison ? 'grise' : ''}`}
                        style={marge}
                        disabled={raison != null}
                        onClick={() => onChange(choisi ? '' : n.id)}
                        title={raison ?? undefined}
                    >
                        <i className={`fa-solid ${choisi ? 'fa-circle-check' : 'fa-box'}`} />
                        <span className="ep-nom">{n.name}</span>
                        {n.capaciteMax != null && <span className="ep-occupation">{n.nombreDocuments}/{n.capaciteMax}</span>}
                        {raison && <span className="ep-raison">{raison}</span>}
                    </button>
                );
            }
            const ouvert = ouverts.has(n.id);
            return (
                <div key={n.id}>
                    <div className={`ep-ligne ep-chemin ${conseilleId === n.id ? 'conseille' : ''}`} style={marge}>
                        <button type="button" className="ep-plier" onClick={() => basculer(n.id)} aria-label={ouvert ? 'Replier' : 'Déplier'}>
                            <i className={`fa-solid ${ouvert ? 'fa-chevron-down' : 'fa-chevron-right'}`} />
                        </button>
                        <i className="fa-solid fa-folder" />
                        <span className="ep-nom" onClick={() => basculer(n.id)}>{n.name}</span>
                        <button type="button" className="ep-ici" onClick={() => onAjouterIci(n)} title="Créer le point de stockage dans ce chemin">
                            <i className="fa-solid fa-plus" /> ici
                        </button>
                    </div>
                    {ouvert && rendre(n.children, niveau + 1)}
                </div>
            );
        });

    return (
        <div className="ep-arbre" role="tree">
            {/* Emplacement choisi : affiché en tête à la place de « Aucun », avec une croix pour l'enlever. */}
            {value !== '' && cheminChoisi ? (
                <div className="ep-ligne ep-choisi-tete">
                    <i className="fa-solid fa-circle-check" />
                    <span className="ep-nom" title={cheminChoisi}>{cheminChoisi}</span>
                    <button type="button" className="ep-retirer" onClick={() => onChange('')} aria-label="Retirer l'emplacement choisi" title="Retirer">
                        <i className="fa-solid fa-xmark" />
                    </button>
                </div>
            ) : (
                <div className="ep-ligne ep-aucun choisi">
                    <i className="fa-solid fa-circle-minus" />
                    <span className="ep-nom">— Aucun —</span>
                </div>
            )}
            {arbre.length === 0
                ? (
                    <div className="ep-vide">
                        <p>Aucun emplacement n'existe encore dans cette unité.</p>
                        {onCreerPremier && (
                            <button type="button" className="ep-ici" onClick={onCreerPremier}>
                                <i className="fa-solid fa-plus" /> Créer un emplacement
                            </button>
                        )}
                    </div>
                )
                : rendre(arbre, 0)}
        </div>
    );
}

export default EmplacementTreePicker;
