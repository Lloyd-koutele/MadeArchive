// services/organisation/PlanClassementService.ts
import api from '../api';

/** Miroir de made.archive.dto.PlanClassementNoeudDto. */
export interface PlanClassementNoeudDto {
    id: number;
    code: string;
    libelle: string;
    parentId: number | null;
    /** Types de documents directement rattachés à ce nœud (hors sous-activités). */
    nbTypes: number;
    /** Documents dont l'activité effective est ce nœud (la leur, ou celle de leur type). */
    nbDocuments: number;
    /** true si ce nœud ou l'une de ses sous-activités a des documents : plus modifiable ni supprimable. */
    verrouille: boolean;
    children: PlanClassementNoeudDto[];
}

/** Nœud aplati pour un <select> : libellé indenté + chemin complet. */
export interface PlanClassementOption {
    id: number;
    label: string;
    chemin: string;
    profondeur: number;
}

const erreur = (error: any): never => {
    throw error.response?.data?.message ? new Error(error.response.data.message) : error;
};

/** GET /api/archiviste/plan-classement/uo/{uoId} — arbre complet du plan de l'UO (archiviste de cette UO). */
export const getPlanClassement = async (uoId: number): Promise<PlanClassementNoeudDto[]> => {
    try {
        return (await api.get(`/archiviste/plan-classement/uo/${uoId}`)).data;
    } catch (e) { return erreur(e); }
};

/** Brouillon d'activité (organigramme de création) : pas de code, le serveur le génère (01, 01.1, 01.1.1…). */
export interface PlanClassementBrouillon {
    /** Absent = nouvelle activité ; renseigné = activité existante (mise à jour). */
    id?: number;
    libelle: string;
    children: PlanClassementBrouillon[];
}

/** Crée une activité avec toute sa descendance en un seul appel. parentId null = racine du plan. */
export const creerArborescencePlanClassement = async (
    uoId: number, parentId: number | null, node: PlanClassementBrouillon,
): Promise<PlanClassementNoeudDto> => {
    try {
        return (await api.post('/archiviste/plan-classement/arborescence', { uoId, parentId, node })).data;
    } catch (e) { return erreur(e); }
};

/** Met à jour une activité et sa descendance (libellés, nouvelles sous-activités) en un seul appel. */
export const mettreAJourArborescencePlanClassement = async (
    id: number, node: PlanClassementBrouillon,
): Promise<PlanClassementNoeudDto> => {
    try {
        return (await api.put(`/archiviste/plan-classement/${id}/arborescence`, node)).data;
    } catch (e) { return erreur(e); }
};

/** parentId null = déplacer à la racine du plan. */
export const deplacerNoeudPlanClassement = async (id: number, parentId: number | null): Promise<void> => {
    try {
        await api.put(`/archiviste/plan-classement/${id}/deplacer`, null, { params: parentId != null ? { parentId } : {} });
    } catch (e) { erreur(e); }
};

export const supprimerNoeudPlanClassement = async (id: number): Promise<void> => {
    try {
        await api.delete(`/archiviste/plan-classement/${id}`);
    } catch (e) { erreur(e); }
};

/**
 * Rattache (noeudId) ou détache (null) un type de document à une activité de
 * son UO — possible à tout moment, même si le type a déjà des documents (voir
 * PlanClassementService.rattacherType côté serveur).
 */
export const rattacherTypeAActivite = async (typeId: number, noeudId: number | null): Promise<void> => {
    try {
        await api.put(`/archiviste/plan-classement/types/${typeId}`, null, { params: noeudId != null ? { noeudId } : {} });
    } catch (e) { erreur(e); }
};

/** Aplatit l'arbre en liste ordonnée (parents avant enfants) pour un <select>. */
export const aplatirPlanClassement = (
    noeuds: PlanClassementNoeudDto[], prefixeChemin = '', profondeur = 0,
): PlanClassementOption[] =>
    noeuds.flatMap(n => {
        const chemin = `${prefixeChemin}${n.code} ${n.libelle}`;
        return [
            { id: n.id, label: `${'  '.repeat(profondeur)}${n.code} ${n.libelle}`, chemin, profondeur },
            ...aplatirPlanClassement(n.children, `${chemin} › `, profondeur + 1),
        ];
    });
