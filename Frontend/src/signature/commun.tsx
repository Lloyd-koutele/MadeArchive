import type { Evenement } from '../services/signature/SignatureService';
import { dateHeure } from './util';

const GENRES: Record<string, string> = {
    SOUMISSION: 'Déposé, en attente de signature',
    REFUS: 'Refusé',
    CORRECTION: 'Corrigé et soumis à nouveau',
    SIGNATURE: 'Signé',
    ABANDON: 'Abandonné',
    ECART: 'Laissé non signé',
};

export function Historique({ evenements }: { evenements: Evenement[] }) {
    if (evenements.length === 0) return null;
    return (
        <ol className="sig-historique">
            {evenements.map((e, i) => (
                <li key={i}>
                    <strong>{GENRES[e.genre] ?? e.genre}</strong> par {e.acteur}, le {dateHeure(e.survenuLe)}
                    {e.motif && <span className="sig-historique-motif">{e.motif}</span>}
                </li>
            ))}
        </ol>
    );
}

export function SignatureBadge({ etat }: { etat?: string | null }) {
    if (!etat) return null;
    const signe = etat === 'SIGNE';
    return (
        <span className={`sig-badge ${signe ? 'sig-badge-signe' : 'sig-badge-non-signe'}`}>
            {signe && <i className="fa-solid fa-signature" />}
            {signe ? 'Signé' : 'Non signé'}
        </span>
    );
}
