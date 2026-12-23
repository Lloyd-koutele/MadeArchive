import { useId, useState } from 'react';
import { MOTIF_MIN } from './util';

/** Saisie d'un motif obligatoire : le bouton reste inactif tant que le texte est trop court (le serveur revérifie). */
export function ActionMotif({ libelle, aide, bouton, onValider, onAnnuler, enCours }: {
    libelle: string; aide: string; bouton: string;
    onValider: (motif: string) => void; onAnnuler: () => void; enCours: boolean;
}) {
    const [motif, setMotif] = useState('');
    const id = useId();
    const manque = MOTIF_MIN - motif.trim().length;
    return (
        <form className="sig-bloc" onSubmit={e => { e.preventDefault(); if (manque <= 0) onValider(motif.trim()); }}>
            <label htmlFor={id}>{libelle}</label>
            <textarea id={id} rows={4} maxLength={1000} value={motif} onChange={e => setMotif(e.target.value)} autoFocus placeholder={aide} />
            <span className="sig-aide">{manque > 0 ? `Encore ${manque} caractère${manque > 1 ? 's' : ''} au minimum` : ' '}</span>
            <div className="sig-actions">
                <button type="button" className="btn-cancel" onClick={onAnnuler} disabled={enCours}>Annuler</button>
                <button type="submit" className="btn-confirm sig-btn-danger" disabled={manque > 0 || enCours}>{bouton}</button>
            </div>
        </form>
    );
}

/** Le mot de passe est redemandé pour signer : une session laissée ouverte ne suffit pas. */
export function ActionMotDePasse({ titre, bouton, onValider, onAnnuler, enCours }: {
    titre: string; bouton: string; onValider: (motDePasse: string) => void; onAnnuler: () => void; enCours: boolean;
}) {
    const [motDePasse, setMotDePasse] = useState('');
    const id = useId();
    return (
        <form className="sig-bloc" onSubmit={e => { e.preventDefault(); if (motDePasse) onValider(motDePasse); }}>
            <strong>{titre}</strong>
            <label htmlFor={id}>Votre mot de passe</label>
            <input id={id} type="password" className="sig-champ" autoComplete="current-password" autoFocus
                value={motDePasse} onChange={e => setMotDePasse(e.target.value)} disabled={enCours} />
            <div className="sig-actions">
                <button type="button" className="btn-cancel" onClick={onAnnuler} disabled={enCours}>Annuler</button>
                <button type="submit" className="btn-confirm" disabled={!motDePasse || enCours}>
                    {enCours ? <><i className="fa-solid fa-spinner fa-spin" /> Signature…</> : bouton}
                </button>
            </div>
        </form>
    );
}
