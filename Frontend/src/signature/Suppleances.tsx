import { useCallback, useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { useConfirm } from '../notifications/ConfirmProvider';
import { useNotify } from '../notifications/NotificationProvider';
import { annulerSuppleance, creerSuppleance, getCandidats, getSuppleances, getTitulaires } from '../services/signature/SignatureService';
import type { Personne, Suppleance } from '../services/signature/SignatureService';
import { messageDe } from './util';

const nom = (p: Personne) => `${p.prenom} ${p.nom}`;
const jour = (iso: string) => new Date(`${iso}T00:00:00`).toLocaleDateString('fr-FR');
const aujourdhui = () => {
    const d = new Date();
    return new Date(d.getTime() - d.getTimezoneOffset() * 60_000).toISOString().slice(0, 10);
};

/** Qui signe à la place d'un responsable absent, et pendant quelle période. */
function Suppleances({ choisirTitulaire = false }: { choisirTitulaire?: boolean }) {
    const notify = useNotify();
    const confirm = useConfirm();
    const [liste, setListe] = useState<Suppleance[] | null>(null);
    const [titulaires, setTitulaires] = useState<Personne[]>([]);
    const [titulaireId, setTitulaireId] = useState('');
    const [candidats, setCandidats] = useState<Personne[]>([]);
    const [suppleantId, setSuppleantId] = useState('');
    const [debut, setDebut] = useState(aujourdhui);
    const [fin, setFin] = useState('');
    const [enCours, setEnCours] = useState(false);

    const charger = useCallback(() => {
        getSuppleances().then(setListe).catch(e => { setListe([]); notify.error(messageDe(e, 'Suppléances indisponibles')); });
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    useEffect(() => {
        charger();
        getTitulaires().then(t => { setTitulaires(t); if (t.length === 1) setTitulaireId(t[0].id); }).catch(() => setTitulaires([]));
    }, [charger]);

    useEffect(() => {
        if (!titulaireId) return;
        let annule = false;
        getCandidats(titulaireId).then(c => { if (!annule) setCandidats(c); })
            .catch(e => { if (!annule) notify.error(messageDe(e, 'Liste des personnes indisponible')); });
        return () => { annule = true; };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [titulaireId]);

    const creer = async (e: FormEvent) => {
        e.preventDefault();
        setEnCours(true);
        try {
            await creerSuppleance({ titulaireId, suppleantId, debut, fin });
            notify.success('Suppléance enregistrée');
            setSuppleantId('');
            setFin('');
            charger();
        } catch (err) {
            notify.error(messageDe(err, 'Suppléance impossible'));
        } finally {
            setEnCours(false);
        }
    };

    const annuler = async (s: Suppleance) => {
        if (!await confirm({
            title: 'Mettre fin à la suppléance', confirmLabel: 'Y mettre fin', danger: true,
            message: `${nom(s.suppleant)} ne pourra plus signer à la place de ${nom(s.titulaire)}. Ce qui est déjà signé reste valable.`,
        })) return;
        try {
            await annulerSuppleance(s.id);
            charger();
        } catch (e) {
            notify.error(messageDe(e, 'Annulation impossible'));
        }
    };

    return (
        <section className="sig-page-liste">
            <h2>Suppléances</h2>
            {titulaires.length === 0 ? (
                <p className="sig-vide">Aucun responsable d'unité à remplacer.</p>
            ) : (
                <form className="sig-suppleance" onSubmit={creer}>
                    {(choisirTitulaire || titulaires.length > 1) && (
                        <label className="sig-etiquette">
                            Responsable absent
                            <select className="sig-champ" value={titulaireId} onChange={e => { setTitulaireId(e.target.value); setSuppleantId(''); setCandidats([]); }} required>
                                <option value="">Choisir</option>
                                {titulaires.map(t => <option key={t.id} value={t.id}>{nom(t)} ({t.unite})</option>)}
                            </select>
                        </label>
                    )}
                    <label className="sig-etiquette">
                        Suppléant
                        <select className="sig-champ" value={suppleantId} onChange={e => setSuppleantId(e.target.value)} required disabled={!titulaireId}>
                            <option value="">Choisir</option>
                            {candidats.map(c => <option key={c.id} value={c.id}>{nom(c)} ({c.unite})</option>)}
                        </select>
                    </label>
                    <label className="sig-etiquette">Du<input type="date" className="sig-champ" value={debut} min={aujourdhui()} onChange={e => setDebut(e.target.value)} required /></label>
                    <label className="sig-etiquette">Au<input type="date" className="sig-champ" value={fin} min={debut} onChange={e => setFin(e.target.value)} required /></label>
                    <button type="submit" className="btn-confirm" disabled={enCours}>Enregistrer</button>
                </form>
            )}
            {liste && liste.length > 0 && (
                <div className="sig-table-cadre">
                    <table className="sig-table">
                        <thead><tr><th>Responsable</th><th>Suppléant</th><th>Période</th><th>Créée par</th><th /></tr></thead>
                        <tbody>
                            {liste.map(s => (
                                <tr key={s.id}>
                                    <td>{nom(s.titulaire)}<span className="sig-sous">{s.titulaire.unite}</span></td>
                                    <td>{nom(s.suppleant)}</td>
                                    <td>Du {jour(s.debut)} au {jour(s.fin)}{s.enVigueur && <span className="sig-sous">En ce moment</span>}</td>
                                    <td>{s.creePar}</td>
                                    <td><button type="button" className="btn-cancel sig-petit" onClick={() => annuler(s)}>Mettre fin</button></td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
            )}
        </section>
    );
}

export default Suppleances;
