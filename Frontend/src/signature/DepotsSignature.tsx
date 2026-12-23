import { useCallback, useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import PdfViewer from '../components/PdfViewer';
import MetaDataField from '../document/MetadaField';
import Pagination from '../hooks/Pagination';
import { useNotify } from '../notifications/NotificationProvider';
import Modal from '../Page/Modal';
import { getAllTypeDocuments, getOcrPreviewPdfUrl, uploadDocumentOcrPreview } from '../services/document/DocumentService';
import type { MetaDataDto } from '../services/document/DocumentService';
import {
    abandonnerDemande, corrigerDemande, getDemande, getDemandePdfUrl, listerDemandes, reprendreDemande,
} from '../services/signature/SignatureService';
import type { DetailDemande, PageDemandes } from '../services/signature/SignatureService';
import { ActionMotif } from './ActionMotif';
import { Historique } from './commun';
import { attente, dateHeure, messageDe } from './util';

/** Dépôts de l'archiviste encore hors des archives : en attente de signature, ou refusés et à corriger. */
function DepotsSignature() {
    const [page, setPage] = useState(0);
    const [resultat, setResultat] = useState<PageDemandes | null>(null);
    const [erreur, setErreur] = useState<string | null>(null);
    const [version, setVersion] = useState(0);
    const [ouverte, setOuverte] = useState<string | null>(null);
    const recharger = useCallback(() => setVersion(v => v + 1), []);

    useEffect(() => {
        let annule = false;
        listerDemandes('MES_DEPOTS', { page })
            .then(r => {
                if (annule) return;
                if (r.content.length === 0 && page > 0) { setPage(Math.max(0, r.totalPages - 1)); return; }
                setResultat(r);
                setErreur(null);
            })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Liste indisponible')); });
        return () => { annule = true; };
    }, [page, version]);

    if (erreur) return <p className="sig-vide">{erreur}</p>;
    if (!resultat) return <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Chargement…</p>;
    if (resultat.content.length === 0) return <p className="sig-vide">Aucun de vos dépôts n'attend de signature.</p>;

    return (
        <section className="sig-page-liste">
            <p className="sig-intro">Ces documents entreront dans les archives une fois signés. D'ici là, vous et le responsable êtes seuls à les voir.</p>
            <div className="sig-table-cadre">
                <table className="sig-table">
                    <thead><tr><th>Document</th><th>Type</th><th>État</th><th /></tr></thead>
                    <tbody>
                        {resultat.content.map(d => (
                            <tr key={d.id}>
                                <td>
                                    <button type="button" className="sig-titre" onClick={() => setOuverte(d.id)}>{d.titre}</button>
                                    {d.aReprendre && <span className="sig-sous">Déposé par {d.deposant}, qui ne peut plus s'en occuper</span>}
                                </td>
                                <td>{d.typeDocumentNom}</td>
                                <td>
                                    {d.statut === 'A_CORRIGER'
                                        ? <><strong className="sig-retard">Refusé, à corriger</strong><span className="sig-sous">{d.motifRefus}</span></>
                                        : <>En attente de signature {attente(d.joursAttente)}</>}
                                </td>
                                <td>
                                    <button type="button" className="btn-cancel sig-petit" onClick={() => setOuverte(d.id)}>
                                        {d.aReprendre ? 'Reprendre' : d.statut === 'A_CORRIGER' ? 'Corriger' : 'Ouvrir'}
                                    </button>
                                </td>
                            </tr>
                        ))}
                    </tbody>
                </table>
            </div>
            <Pagination currentPage={page + 1} totalPages={resultat.totalPages} onChange={(p: number) => setPage(p - 1)} />
            {ouverte && <Depot id={ouverte} onClose={() => setOuverte(null)} onTraite={() => { setOuverte(null); recharger(); }} onChange={recharger} />}
        </section>
    );
}

function Depot({ id, onClose, onTraite, onChange }: { id: string; onClose: () => void; onTraite: () => void; onChange: () => void }) {
    const notify = useNotify();
    const [detail, setDetail] = useState<DetailDemande | null>(null);
    const [champs, setChamps] = useState<MetaDataDto[]>([]);
    const [erreur, setErreur] = useState<string | null>(null);
    const [titre, setTitre] = useState('');
    const [valeurs, setValeurs] = useState<Record<string, string>>({});
    const [pdfUrl, setPdfUrl] = useState<string | null>(null);
    /** Fichier de remplacement déjà analysé (session OCR), pas encore soumis. */
    const [remplacement, setRemplacement] = useState<{ sessionId: string; nom: string } | null>(null);
    const [analyse, setAnalyse] = useState(false);
    const [abandon, setAbandon] = useState(false);
    const [enCours, setEnCours] = useState(false);
    const [version, setVersion] = useState(0);

    useEffect(() => {
        let annule = false;
        Promise.all([getDemande(id), getAllTypeDocuments().catch(() => [])])
            .then(([d, types]) => {
                if (annule) return;
                setDetail(d);
                setTitre(d.saisie?.documentUploadDto.titre ?? d.demande.titre);
                setValeurs(Object.fromEntries(d.metaData.map(m => [m.nom, m.valeur ?? ''])));
                setChamps(types.find(t => t.id === d.demande.typeDocumentId)?.metaData
                    ?? d.metaData.map(m => ({ nom: m.nom, obligatoire: false, metaDataType: m.typeValeur })));
            })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Document introuvable')); });
        return () => { annule = true; };
    }, [id, version]);

    const sessionId = remplacement?.sessionId;
    useEffect(() => {
        let annule = false;
        let url: string | null = null;
        (sessionId ? getOcrPreviewPdfUrl(sessionId) : getDemandePdfUrl(id))
            .then(u => { if (annule) URL.revokeObjectURL(u); else { url = u; setPdfUrl(u); } })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Document illisible')); });
        return () => { annule = true; setPdfUrl(null); if (url) URL.revokeObjectURL(url); };
    }, [id, sessionId, version]);

    const remplacer = async (fichier: File) => {
        if (!detail) return;
        setAnalyse(true);
        try {
            const r = await uploadDocumentOcrPreview(fichier, detail.demande.typeDocumentId);
            setRemplacement({ sessionId: r.sessionId, nom: fichier.name });
            r.avertissements?.forEach(a => notify.warning(a));
            // Seulement les champs restés vides : ce que l'archiviste a déjà saisi prime.
            setValeurs(prec => {
                const n = { ...prec };
                Object.entries(r.metaDataSuggestions ?? {}).forEach(([k, v]) => { if (!n[k]) n[k] = v; });
                return n;
            });
        } catch (e) {
            notify.error(messageDe(e, 'Fichier refusé'));
        } finally {
            setAnalyse(false);
        }
    };

    const executer = async (action: () => Promise<unknown>, succes: string, apres: () => void) => {
        setEnCours(true);
        try {
            await action();
            notify.success(succes);
            apres();
        } catch (e) {
            notify.error(messageDe(e, 'Action impossible'));
        } finally {
            setEnCours(false);
        }
    };

    const soumettre = (e: FormEvent) => {
        e.preventDefault();
        const saisie = detail?.saisie;
        if (!saisie) return;
        void executer(() => corrigerDemande(id, {
            sessionId: remplacement?.sessionId ?? null,
            documentUploadDto: { ...saisie.documentUploadDto, titre: titre.trim() },
            metaDataValidated: champs.map(c => ({ nom: c.nom, valeur: valeurs[c.nom] ?? '', typeValeur: c.metaDataType })),
        }), 'Document corrigé et soumis à nouveau à la signature', onTraite);
    };

    const d = detail?.demande;
    return (
        <Modal isOpen onClose={onClose} title={d?.titre ?? 'Dépôt'} size="large">
            {erreur && <p className="sig-vide">{erreur}</p>}
            {!erreur && !detail && <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Chargement…</p>}
            {detail && d && (
                <div className="sig-examen">
                    <div className="sig-examen-page">
                        {pdfUrl ? <PdfViewer url={pdfUrl} className="import-preview-iframe" />
                            : <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Ouverture du document…</p>}
                    </div>
                    <div className="sig-examen-cote">
                        {d.statut === 'A_CORRIGER'
                            ? <div className="sig-alerte"><strong>Refusé le {dateHeure(d.refuseeLe)}</strong><span>{d.motifRefus}</span></div>
                            : <p className="sig-intro">En attente de signature {attente(d.joursAttente)}.</p>}

                        {detail.peutReprendre && (
                            <div className="sig-bloc">
                                <span>{d.deposant} ne peut plus s'en occuper. En le reprenant, vous devenez l'archiviste de ce document.</span>
                                <button type="button" className="btn-confirm" disabled={enCours}
                                    onClick={() => executer(() => reprendreDemande(id), 'Document repris', () => { setVersion(v => v + 1); onChange(); })}>
                                    Reprendre ce document
                                </button>
                            </div>
                        )}

                        {detail.peutCorriger && detail.saisie && !abandon && (
                            <form className="sig-correction" onSubmit={soumettre}>
                                <label className="sig-etiquette">
                                    Titre
                                    <input className="sig-champ" value={titre} onChange={e => setTitre(e.target.value)} required maxLength={255} />
                                </label>
                                {champs.map(c => (
                                    <MetaDataField key={c.nom} nom={c.nom} type={c.metaDataType} obligatoire={c.obligatoire}
                                        value={valeurs[c.nom] ?? ''} onChange={v => setValeurs(p => ({ ...p, [c.nom]: v }))} />
                                ))}
                                <div className="sig-remplacer">
                                    <label className={`btn-cancel ${analyse ? 'sig-inactif' : ''}`}>
                                        {analyse ? <><i className="fa-solid fa-spinner fa-spin" /> Analyse…</> : 'Remplacer le fichier'}
                                        <input type="file" disabled={analyse || enCours} onChange={e => {
                                            const f = e.target.files?.[0];
                                            if (f) void remplacer(f);
                                            e.target.value = '';
                                        }} />
                                    </label>
                                    {remplacement && (
                                        <span className="sig-aide">
                                            {remplacement.nom}{' '}
                                            <button type="button" className="sig-lien" onClick={() => setRemplacement(null)}>Garder l'ancien</button>
                                        </span>
                                    )}
                                </div>
                                <div className="sig-actions">
                                    <button type="button" className="btn-cancel" onClick={() => setAbandon(true)} disabled={enCours}>Abandonner</button>
                                    <button type="submit" className="btn-confirm" disabled={enCours || analyse || !titre.trim()}>Soumettre à nouveau</button>
                                </div>
                            </form>
                        )}
                        {abandon && (
                            <ActionMotif libelle="Pourquoi abandonner ce document ?" bouton="Abandonner le document" enCours={enCours}
                                aide="Il ne sera pas archivé et son fichier sera supprimé" onAnnuler={() => setAbandon(false)}
                                onValider={m => executer(() => abandonnerDemande(id, m), 'Document abandonné', onTraite)} />
                        )}
                        <Historique evenements={detail.historique} />
                    </div>
                </div>
            )}
        </Modal>
    );
}

export default DepotsSignature;
