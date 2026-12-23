import { useCallback, useEffect, useState } from 'react';
import Pagination from '../hooks/Pagination';
import { useNotify } from '../notifications/NotificationProvider';
import Modal from '../Page/Modal';
import {
    getDernierLot, getLot, lancerLot, listerDemandes, listerToutesDemandes, rafraichirCompteurs, useCompteursSignature,
} from '../services/signature/SignatureService';
import type { Demande, Lot, PageDemandes } from '../services/signature/SignatureService';
import { ActionMotDePasse } from './ActionMotif';
import { attente, messageDe, pluriel } from './util';
import DemandeASigner from './DemandeASigner';

type Onglet = 'OBLIGATOIRES' | 'FACULTATIVES';
const LOT_MAX = 1000;

/** Documents à signer : obligatoires (les plus anciens d'abord) et facultatifs, un par un ou par lot. */
function ASigner({ onMaSignature }: { onMaSignature: () => void }) {
    const notify = useNotify();
    const compteurs = useCompteursSignature();
    const [onglet, setOnglet] = useState<Onglet>('OBLIGATOIRES');
    const [saisie, setSaisie] = useState('');
    const [recherche, setRecherche] = useState('');
    const [typeId, setTypeId] = useState<number | null>(null);
    const [types, setTypes] = useState<Map<number, string>>(new Map());
    const [page, setPage] = useState(0);
    const [resultat, setResultat] = useState<PageDemandes | null>(null);
    const [erreur, setErreur] = useState<string | null>(null);
    const [version, setVersion] = useState(0);
    const [choix, setChoix] = useState<Map<string, Demande>>(new Map());
    const [ouverte, setOuverte] = useState<string | null>(null);
    const [confirmation, setConfirmation] = useState(false);
    const [enCours, setEnCours] = useState(false);
    const [lot, setLot] = useState<Lot | null>(null);

    const recharger = useCallback(() => setVersion(v => v + 1), []);

    useEffect(() => {
        const attendre = setTimeout(() => { setRecherche(saisie); setPage(0); }, 300);
        return () => clearTimeout(attendre);
    }, [saisie]);

    useEffect(() => {
        let annule = false;
        listerDemandes(onglet, { recherche, typeId, page })
            .then(r => {
                if (annule) return;
                // La dernière page peut se vider après des signatures : on revient à la précédente.
                if (r.content.length === 0 && page > 0) { setPage(Math.max(0, r.totalPages - 1)); return; }
                setErreur(null);
                setResultat(r);
                setTypes(prec => {
                    const n = new Map(prec);
                    r.content.forEach(d => n.set(d.typeDocumentId, d.typeDocumentNom));
                    return n.size === prec.size ? prec : n;
                });
            })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Liste indisponible')); });
        return () => { annule = true; };
    }, [onglet, recherche, typeId, page, version]);

    // Un lot continue sur le serveur même page fermée : on retrouve le dernier en revenant.
    useEffect(() => {
        getDernierLot().then(l => { if (l && !l.termine) setLot(l); }).catch(() => { /* sans suivi, la liste reste juste */ });
    }, []);

    const lotId = lot && !lot.termine ? lot.id : null;
    useEffect(() => {
        if (!lotId) return;
        let annule = false;
        const suivi = setInterval(() => {
            getLot(lotId).then(l => {
                if (annule) return;
                setLot(l);
                if (l.termine) { recharger(); void rafraichirCompteurs(); }
            }).catch(() => { /* coupure passagère : on réessaie au tour suivant */ });
        }, 1500);
        return () => { annule = true; clearInterval(suivi); };
    }, [lotId, recharger]);

    const changerOnglet = (o: Onglet) => {
        setOnglet(o); setPage(0); setChoix(new Map()); setTypeId(null); setTypes(new Map()); setResultat(null);
    };

    const basculer = (d: Demande) => setChoix(prec => {
        const n = new Map(prec);
        if (n.has(d.id)) n.delete(d.id); else n.set(d.id, d);
        return n;
    });

    const lignes = resultat?.content ?? [];
    const signables = lignes.filter(d => d.lotAutorise);
    const pageCochee = signables.length > 0 && signables.every(d => choix.has(d.id));

    const basculerPage = () => setChoix(prec => {
        const n = new Map(prec);
        signables.forEach(d => { if (pageCochee) n.delete(d.id); else n.set(d.id, d); });
        return n;
    });

    const toutChoisir = async () => {
        setEnCours(true);
        try {
            const toutes = await listerToutesDemandes(onglet, { recherche, typeId }, LOT_MAX);
            setChoix(new Map(toutes.filter(d => d.lotAutorise).map(d => [d.id, d])));
        } catch (e) {
            notify.error(messageDe(e, 'Sélection impossible'));
        } finally {
            setEnCours(false);
        }
    };

    const lancer = async (motDePasse: string) => {
        setEnCours(true);
        try {
            setLot(await lancerLot([...choix.keys()], motDePasse));
            setChoix(new Map());
            setConfirmation(false);
        } catch (e) {
            notify.error(messageDe(e, 'Lot impossible'));
        } finally {
            setEnCours(false);
        }
    };

    const imageRequise = [...choix.values()].some(d => d.mode === 'NUMERIQUE_IMAGE') && compteurs?.imageEnregistree === false;

    return (
        <section className="sig-page-liste">
            <div className="uo-tabs">
                <button className={`uo-tab ${onglet === 'OBLIGATOIRES' ? 'active' : ''}`} onClick={() => changerOnglet('OBLIGATOIRES')}>
                    Obligatoires{compteurs ? ` (${compteurs.obligatoires})` : ''}
                </button>
                <button className={`uo-tab ${onglet === 'FACULTATIVES' ? 'active' : ''}`} onClick={() => changerOnglet('FACULTATIVES')}>
                    Facultatives{compteurs ? ` (${compteurs.facultatives})` : ''}
                </button>
            </div>

            {lot && <SuiviLot lot={lot} onFermer={() => setLot(null)} />}

            <div className="sig-filtres">
                <input type="search" className="sig-champ" placeholder="Titre, type ou archiviste" aria-label="Rechercher"
                    value={saisie} onChange={e => setSaisie(e.target.value)} />
                <select className="sig-champ" aria-label="Type de document" value={typeId ?? ''}
                    onChange={e => { setTypeId(e.target.value ? Number(e.target.value) : null); setPage(0); }}>
                    <option value="">Tous les types</option>
                    {[...types].map(([id, nom]) => <option key={id} value={id}>{nom}</option>)}
                </select>
            </div>

            {erreur && <p className="sig-vide">{erreur}</p>}
            {!erreur && !resultat && <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Chargement…</p>}
            {!erreur && resultat && lignes.length === 0 && (
                <p className="sig-vide">
                    {recherche || typeId ? 'Aucun document ne correspond à ces filtres.'
                        : onglet === 'OBLIGATOIRES' ? 'Aucun document n\'attend votre signature.' : 'Aucun document facultatif à signer.'}
                </p>
            )}

            {lignes.length > 0 && (
                <div className="sig-table-cadre">
                    <table className="sig-table">
                        <thead>
                            <tr>
                                <th className="sig-col-choix">
                                    <input type="checkbox" checked={pageCochee} onChange={basculerPage} disabled={signables.length === 0}
                                        aria-label="Choisir toute la page" />
                                </th>
                                <th>Document</th><th>Type</th><th>Déposé par</th><th>En attente</th><th />
                            </tr>
                        </thead>
                        <tbody>
                            {lignes.map(d => (
                                <tr key={d.id}>
                                    <td className="sig-col-choix">
                                        <input type="checkbox" checked={choix.has(d.id)} onChange={() => basculer(d)} disabled={!d.lotAutorise}
                                            title={d.lotAutorise ? undefined : 'Ce type de document se signe un par un'}
                                            aria-label={`Choisir ${d.titre}`} />
                                    </td>
                                    <td>
                                        <button type="button" className="sig-titre" onClick={() => setOuverte(d.id)}>{d.titre}</button>
                                        {d.motifRefus && <span className="sig-sous">Corrigé après votre refus</span>}
                                        {d.derniereErreur && <span className="sig-sous sig-retard">{d.derniereErreur}</span>}
                                    </td>
                                    <td>{d.typeDocumentNom}</td>
                                    <td>{d.deposant}</td>
                                    <td className={d.enRetard ? 'sig-retard' : ''}>{attente(d.joursAttente)}</td>
                                    <td><button type="button" className="btn-cancel sig-petit" onClick={() => setOuverte(d.id)}>Ouvrir</button></td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
            )}
            <Pagination currentPage={page + 1} totalPages={resultat?.totalPages ?? 1} onChange={(p: number) => setPage(p - 1)} />
            {choix.size > 0 && (
                <div className="sig-selection">
                    <strong>{pluriel(choix.size, 'document choisi', 'documents choisis')}</strong>
                    {resultat && resultat.totalElements > lignes.length && (
                        <button type="button" className="sig-lien" onClick={toutChoisir} disabled={enCours}>
                            Tout choisir ({Math.min(resultat.totalElements, LOT_MAX)})
                        </button>
                    )}
                    <button type="button" className="sig-lien" onClick={() => setChoix(new Map())}>Effacer</button>
                    <button type="button" className="btn-confirm" onClick={() => setConfirmation(true)} disabled={!!lotId || enCours}>
                        Signer la sélection
                    </button>
                </div>
            )}

            {ouverte && (
                <DemandeASigner id={ouverte} onClose={() => setOuverte(null)} onMaSignature={onMaSignature}
                    onTraitee={() => {
                        setChoix(prec => { const n = new Map(prec); n.delete(ouverte); return n; });
                        setOuverte(null);
                        recharger();
                    }} />
            )}

            {confirmation && (
                <Modal isOpen onClose={() => setConfirmation(false)} title={`Signer ${pluriel(choix.size, 'document', 'documents')}`}>
                    <ul className="sig-recap">
                        {[...choix.values()].slice(0, 8).map(d => <li key={d.id}>{d.titre}</li>)}
                        {choix.size > 8 && <li>et {choix.size - 8} de plus</li>}
                    </ul>
                    {imageRequise ? (
                        <div className="sig-bloc">
                            <span>Certains de ces documents demandent votre signature manuscrite, qui n'est pas encore enregistrée.</span>
                            <button type="button" className="btn-confirm" onClick={onMaSignature}>Enregistrer ma signature</button>
                        </div>
                    ) : (
                        <ActionMotDePasse titre="Chaque document sera signé séparément, à l'emplacement prévu par son type." bouton="Signer tout"
                            enCours={enCours} onAnnuler={() => setConfirmation(false)} onValider={lancer} />
                    )}
                </Modal>
            )}
        </section>
    );
}

function SuiviLot({ lot, onFermer }: { lot: Lot; onFermer: () => void }) {
    const traites = lot.signes + lot.echecs;
    return (
        <div className="sig-lot" role="status">
            <div className="sig-lot-tete">
                <strong>
                    {lot.termine ? 'Lot terminé : ' : 'Signature en cours : '}
                    {lot.signes}/{lot.total} signés{lot.echecs > 0 && `, ${pluriel(lot.echecs, 'échec', 'échecs')}`}
                </strong>
                {lot.termine
                    ? <button type="button" className="sig-lien" onClick={onFermer}>Fermer</button>
                    : <span className="sig-aide">Vous pouvez quitter cette page, la signature continue.</span>}
            </div>
            <progress max={lot.total} value={traites} />
            {lot.details.length > 0 && (
                <ul>{lot.details.map(e => <li key={e.demandeId}><strong>{e.titre}</strong> : {e.erreur}</li>)}</ul>
            )}
        </div>
    );
}

export default ASigner;
