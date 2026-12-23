import { useSyncExternalStore } from 'react';
import api from '../api';
import type { FinalizeUploadRequestDto, MetaDataValueDto } from '../document/DocumentService';

/** Miroir de made.archive.signature.dto.SignatureDtos (backend). */

/** Position en proportion de la page affichée (0 à 1), depuis le coin supérieur gauche ; page 1 = première, 0 = dernière. */
export interface Placement { page: number; x: number; y: number; largeur: number; hauteur: number }

export const PLACEMENT_PAR_DEFAUT: Placement = { page: 0, x: 0.58, y: 0.82, largeur: 0.34, hauteur: 0.1 };

export interface Compteurs {
    signataire: boolean;
    obligatoires: number; enRetard: number; facultatives: number;
    aCorriger: number; enAttente: number;
    imageEnregistree: boolean; joursRetard: number;
}

export type ModeSignature = 'NUMERIQUE' | 'NUMERIQUE_IMAGE';
export type ExigenceSignature = 'AUCUNE' | 'FACULTATIVE' | 'OBLIGATOIRE';
export type Vue = 'OBLIGATOIRES' | 'FACULTATIVES' | 'MES_DEPOTS' | 'SUPERVISION';

export interface Demande {
    id: string;
    obligatoire: boolean;
    statut: 'EN_ATTENTE' | 'EN_COURS' | 'A_CORRIGER' | 'SIGNEE' | 'ABANDONNEE' | 'ECARTEE';
    titre: string;
    typeDocumentId: number; typeDocumentNom: string;
    uoId: number; uoNom: string;
    deposant: string;
    prive: boolean;
    soumiseLe: string;
    joursAttente: number;
    enRetard: boolean;
    motifRefus: string | null;
    refuseeLe: string | null;
    lotAutorise: boolean;
    mode: ModeSignature;
    documentId: string | null;
    derniereErreur: string | null;
    /** Dépôt d'un collègue absent, à reprendre avant de pouvoir le corriger. */
    aReprendre: boolean;
}

export interface PageDemandes { content: Demande[]; page: number; size: number; totalElements: number; totalPages: number }

export interface Evenement { genre: string; acteur: string; motif: string | null; empreinte: string | null; survenuLe: string }

export interface DetailDemande {
    demande: Demande;
    placement: Placement;
    historique: Evenement[];
    metaData: MetaDataValueDto[];
    saisie: FinalizeUploadRequestDto | null;
    peutSigner: boolean; peutCorriger: boolean; peutReprendre: boolean;
}

export interface Lot {
    id: string; total: number; signes: number; echecs: number; termine: boolean; creeLe: string;
    details: { demandeId: string; titre: string; erreur: string }[];
}

export interface Personne { id: string; nom: string; prenom: string; unite: string }

export interface Suppleance {
    id: number; titulaire: Personne; suppleant: Personne; debut: string; fin: string; enVigueur: boolean; creePar: string;
}

export interface SignatureVerifiee {
    signataire: string; fonction: string | null; signeeLe: string | null;
    valide: boolean; integre: boolean; emetteurReconnu: boolean; certificatValideALaDate: boolean;
    numeroSerie: string; avecImage: boolean; parLot: boolean;
}

export interface SignaturesDocument { etat: string | null; signatures: SignatureVerifiee[]; historique: Evenement[] }

export interface ApercuImage { png: string; largeur: number; hauteur: number }

const appeler = async <T>(requete: Promise<{ data: T }>): Promise<T> => {
    try {
        return (await requete).data;
    } catch (e) {
        const erreur = e as { response?: { data?: { message?: string } }; message?: string };
        throw new Error(erreur.response?.data?.message ?? erreur.message ?? 'Erreur du serveur', { cause: e });
    }
};

/** Un appel qui change le nombre de documents à traiter : tous les compteurs affichés sont relus. */
const modifier = async <T>(requete: Promise<{ data: T }>): Promise<T> => {
    try {
        return await appeler(requete);
    } finally {
        rafraichirCompteurs();
    }
};

const BASE = '/signature';

export const listerDemandes = (vue: Vue, filtres: { recherche?: string; typeId?: number | null; page?: number; size?: number } = {}) =>
    appeler<PageDemandes>(api.get(`${BASE}/demandes`, {
        params: {
            vue, page: filtres.page ?? 0, size: filtres.size ?? 50,
            ...(filtres.recherche?.trim() && { recherche: filtres.recherche.trim() }),
            ...(filtres.typeId && { typeId: filtres.typeId }),
        },
    }));

/** Toutes les demandes d'une vue, page après page (sélection de « tout le résultat » pour un lot). */
export const listerToutesDemandes = async (vue: Vue, filtres: { recherche?: string; typeId?: number | null }, max: number) => {
    const toutes: Demande[] = [];
    for (let page = 0; ; page++) {
        const r = await listerDemandes(vue, { ...filtres, page, size: 200 });
        toutes.push(...r.content);
        if (page + 1 >= r.totalPages || toutes.length >= max) return toutes.slice(0, max);
    }
};

export const getDemande = (id: string) => appeler<DetailDemande>(api.get(`${BASE}/demandes/${id}`));

/** URL blob: du PDF ; à libérer par l'appelant (URL.revokeObjectURL). */
export const getDemandePdfUrl = async (id: string) =>
    URL.createObjectURL(await appeler<Blob>(api.get(`${BASE}/demandes/${id}/pdf`, { responseType: 'blob' })));

export const signerDemande = (id: string, motDePasse: string, placement: Placement | null) =>
    modifier<{ documentId: string }>(api.post(`${BASE}/demandes/${id}/signer`, { motDePasse, placement }));
export const refuserDemande = (id: string, motif: string) => modifier<void>(api.post(`${BASE}/demandes/${id}/refuser`, { motif }));
export const ecarterDemande = (id: string) => modifier<void>(api.post(`${BASE}/demandes/${id}/ecarter`));
export const corrigerDemande = (id: string, requete: Omit<FinalizeUploadRequestDto, 'sessionId'> & { sessionId: string | null }) =>
    modifier<void>(api.post(`${BASE}/demandes/${id}/corriger`, requete));
export const abandonnerDemande = (id: string, motif: string) => modifier<void>(api.post(`${BASE}/demandes/${id}/abandonner`, { motif }));
export const reprendreDemande = (id: string) => modifier<void>(api.post(`${BASE}/demandes/${id}/reprendre`));

export const lancerLot = (demandes: string[], motDePasse: string) => modifier<Lot>(api.post(`${BASE}/lots`, { demandes, motDePasse }));
export const getLot = (id: string) => appeler<Lot>(api.get(`${BASE}/lots/${id}`));
export const getDernierLot = async (): Promise<Lot | null> => (await appeler<Lot | ''>(api.get(`${BASE}/lots/dernier`))) || null;

const formulaireImage = (image: Blob, intensite: number) => {
    const f = new FormData();
    f.append('fichier', image, 'signature');
    f.append('intensite', String(intensite));
    return f;
};
const MULTIPART = { headers: { 'Content-Type': 'multipart/form-data' } };

/** URL blob: de la signature enregistrée, ou null. À libérer par l'appelant. */
export const getImageSignatureUrl = async (): Promise<string | null> => {
    const blob = await appeler<Blob>(api.get(`${BASE}/image`, { responseType: 'blob' }));
    return blob && blob.size > 0 ? URL.createObjectURL(blob) : null;
};
export const apercuImage = (image: Blob, intensite: number) =>
    appeler<ApercuImage>(api.post(`${BASE}/image/apercu`, formulaireImage(image, intensite), MULTIPART));
export const enregistrerImage = (image: Blob, intensite: number) =>
    modifier<ApercuImage>(api.post(`${BASE}/image`, formulaireImage(image, intensite), MULTIPART));
export const supprimerImage = () => modifier<void>(api.delete(`${BASE}/image`));

export const getSuppleances = () => appeler<Suppleance[]>(api.get(`${BASE}/suppleances`));
export const getTitulaires = () => appeler<Personne[]>(api.get(`${BASE}/suppleances/titulaires`));
export const getCandidats = (titulaireId: string) => appeler<Personne[]>(api.get(`${BASE}/suppleances/candidats`, { params: { titulaireId } }));
export const creerSuppleance = (s: { titulaireId: string; suppleantId: string; debut: string; fin: string }) =>
    modifier<Suppleance>(api.post(`${BASE}/suppleances`, s));
export const annulerSuppleance = (id: number) => modifier<void>(api.delete(`${BASE}/suppleances/${id}`));

export const getSignaturesDocument = (documentId: string) => appeler<SignaturesDocument>(api.get(`${BASE}/documents/${documentId}`));

// ── Compteurs : une seule lecture partagée par le menu, le message d'accueil et les onglets ──

const PERIODE_MS = 60_000;
let compteurs: Compteurs | null = null;
let minuterie: ReturnType<typeof setInterval> | null = null;
let lecture: Promise<void> | null = null;
let aRelire = false;
const abonnes = new Set<() => void>();

export function rafraichirCompteurs(): Promise<void> {
    if (lecture) {
        // Une lecture est déjà partie, peut-être avant l'action qui vient de se terminer : on relira juste après.
        aRelire = true;
        return lecture;
    }
    lecture = appeler<Compteurs>(api.get(`${BASE}/compteurs`))
        .then(c => { compteurs = c; abonnes.forEach(a => a()); })
        .catch(() => { /* le menu garde le dernier nombre connu */ })
        .finally(() => {
            lecture = null;
            if (aRelire) { aRelire = false; void rafraichirCompteurs(); }
        });
    return lecture;
}

const abonner = (rappel: () => void) => {
    abonnes.add(rappel);
    if (abonnes.size === 1) {
        void rafraichirCompteurs();
        minuterie = setInterval(() => void rafraichirCompteurs(), PERIODE_MS);
    }
    return () => {
        abonnes.delete(rappel);
        if (abonnes.size === 0 && minuterie) { clearInterval(minuterie); minuterie = null; }
    };
};

/** null tant que la première lecture n'est pas revenue. */
export const useCompteursSignature = (): Compteurs | null => useSyncExternalStore(abonner, () => compteurs);
