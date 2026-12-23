export const MOTIF_MIN = 10;

export const dateHeure = (iso: string | null | undefined) =>
    iso ? new Date(iso).toLocaleString('fr-FR', { dateStyle: 'short', timeStyle: 'short' }) : '—';

export const pluriel = (n: number, un: string, plusieurs: string) => `${n} ${n > 1 ? plusieurs : un}`;

export const attente = (jours: number) => (jours <= 0 ? "aujourd'hui" : `depuis ${pluriel(jours, 'jour', 'jours')}`);

export const messageDe = (e: unknown, defaut: string) => (e instanceof Error && e.message ? e.message : defaut);
