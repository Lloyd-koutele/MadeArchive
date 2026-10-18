import type { PhysicalLocationNodeDto } from '../services/organisation/PhysicalLocationService';
import type { DossierArbreNodeDto } from '../services/organisation/DossierService';

/** Un chemin EXISTANT sous lequel proposer de créer le point de stockage du lot, avec la raison de la proposition. */
export interface PropositionChemin {
    /** Identifiant du nœud chemin parent. */
    id: string;
    /** Chemin lisible, ex. « Bâtiment A › Salle 2 › Placard 1 ». */
    label: string;
    raison: string;
}

interface Stockage {
    noeud: PhysicalLocationNodeDto;
    parentId: string;
    parentLabel: string;
}

/** Points de stockage actifs avec leur chemin parent — seuls les parents actifs peuvent recevoir un nouveau nœud. */
function listerStockages(noeuds: PhysicalLocationNodeDto[], parent: { id: string; label: string } | null, sortie: Stockage[]): Stockage[] {
    for (const n of noeuds) {
        if (n.status !== 'ACTIVE') continue;
        if (n.storagePoint) {
            if (parent) sortie.push({ noeud: n, parentId: parent.id, parentLabel: parent.label });
            continue;
        }
        const label = parent ? `${parent.label} › ${n.name}` : n.name;
        listerStockages(n.children, { id: n.id, label }, sortie);
    }
    return sortie;
}

/** Regroupe par chemin parent, le plus fréquent d'abord. */
function parChemin(stockages: Stockage[]): { id: string; label: string; nombre: number }[] {
    const groupes = new Map<string, { id: string; label: string; nombre: number }>();
    for (const s of stockages) {
        const g = groupes.get(s.parentId) ?? { id: s.parentId, label: s.parentLabel, nombre: 0 };
        g.nombre++;
        groupes.set(s.parentId, g);
    }
    return [...groupes.values()].sort((a, b) => b.nombre - a.nombre || a.label.localeCompare(b.label));
}

/**
 * Chemins existants où proposer de créer le point de stockage d'un lot dont le dossier n'est lié à aucun emplacement.
 * Dans l'ordre :
 *  1. là où sont rangés les dossiers voisins — on remonte les dossiers parents du plus proche au plus lointain et on
 *     s'arrête au premier niveau où des points de stockage sont liés à un dossier de ce sous-arbre ;
 *  2. à défaut, là où se trouvent les points de stockage réservés au type de document du lot.
 * Liste vide : rien de pertinent, l'appelant retombe sur « tous les chemins existants ».
 */
export function proposerChemins(
    arbre: PhysicalLocationNodeDto[],
    dossiers: DossierArbreNodeDto[],
    dossierId: number | null,
    typeDocumentId: number | null,
    maximum = 3,
): PropositionChemin[] {
    const stockages = listerStockages(arbre, null, []);
    const propositions: PropositionChemin[] = [];
    const dejaVus = new Set<string>();
    const ajouter = (id: string, label: string, raison: string) => {
        if (propositions.length < maximum && !dejaVus.has(id)) {
            dejaVus.add(id);
            propositions.push({ id, label, raison });
        }
    };

    if (dossierId != null) {
        const parId = new Map(dossiers.map(d => [d.id, d]));
        const enfantsDe = new Map<number, number[]>();
        dossiers.forEach(d => {
            if (d.parentId != null) enfantsDe.set(d.parentId, [...(enfantsDe.get(d.parentId) ?? []), d.id]);
        });
        const sousArbre = (racine: number): Set<number> => {
            const ids = new Set<number>([racine]);
            const pile = [racine];
            while (pile.length) {
                for (const e of enfantsDe.get(pile.pop()!) ?? []) {
                    if (!ids.has(e)) { ids.add(e); pile.push(e); }
                }
            }
            return ids;
        };

        // Dossiers parents, du plus proche au plus lointain (garde-fou contre un cycle de données).
        const ancetres: number[] = [];
        for (let p = parId.get(dossierId)?.parentId ?? null; p != null && !ancetres.includes(p); p = parId.get(p)?.parentId ?? null) {
            ancetres.push(p);
        }

        for (const a of ancetres) {
            const ids = sousArbre(a);
            ids.delete(dossierId);
            const lies = stockages.filter(s => s.noeud.modeContrainte === 'DOSSIER' && s.noeud.dossierId != null && ids.has(s.noeud.dossierId));
            if (lies.length === 0) continue;
            const direct = a === parId.get(dossierId)?.parentId;
            const nom = parId.get(a)?.nom ?? '';
            const voisins = [...new Set(lies.map(s => s.noeud.dossierNom).filter((n): n is string => !!n))].slice(0, 2).join(', ');
            parChemin(lies).forEach(g => ajouter(
                g.id, g.label,
                direct && voisins ? `comme les dossiers voisins (${voisins})` : `comme les dossiers de « ${nom} »`));
            break;
        }
    }

    if (propositions.length === 0 && typeDocumentId != null) {
        const lies = stockages.filter(s => s.noeud.modeContrainte === 'TYPE_UNIQUE' && s.noeud.typeDocumentAccepteId === typeDocumentId);
        parChemin(lies).forEach(g => ajouter(g.id, g.label, 'là où est déjà rangé ce type de document'));
    }

    return propositions;
}
