import { useEffect, useState } from 'react';
import Modal from '../Page/Modal';
import PdfViewer from '../components/PdfViewer';
import { useNotify } from '../notifications/NotificationProvider';
import {
    ecarterDemande, getDemande, getDemandePdfUrl, getImageSignatureUrl, refuserDemande, signerDemande,
} from '../services/signature/SignatureService';
import type { DetailDemande, Placement } from '../services/signature/SignatureService';
import { ActionMotDePasse, ActionMotif } from './ActionMotif';
import { Historique } from './commun';
import { attente, dateHeure, messageDe } from './util';
import { PlacementSurPdf } from './ZonePlacement';

type Etape = 'lecture' | 'signer' | 'refuser';

/** Lecture d'un document à signer, placement de la signature, puis signature ou refus. */
function DemandeASigner({ id, onClose, onTraitee, onMaSignature }: {
    id: string; onClose: () => void; onTraitee: () => void; onMaSignature: () => void;
}) {
    const notify = useNotify();
    const [detail, setDetail] = useState<DetailDemande | null>(null);
    const [pdfUrl, setPdfUrl] = useState<string | null>(null);
    const [imageUrl, setImageUrl] = useState<string | null>(null);
    const [placement, setPlacement] = useState<Placement | null>(null);
    const [etape, setEtape] = useState<Etape>('lecture');
    const [enCours, setEnCours] = useState(false);
    const [erreur, setErreur] = useState<string | null>(null);

    useEffect(() => {
        let annule = false;
        const urls: string[] = [];
        const garder = (url: string | null, poser: (u: string | null) => void) => {
            if (!url) return;
            if (annule) URL.revokeObjectURL(url); else { urls.push(url); poser(url); }
        };
        getDemande(id)
            .then(async d => {
                if (annule) return;
                setDetail(d);
                setPlacement(d.placement);
                garder(await getDemandePdfUrl(id), setPdfUrl);
                if (d.demande.mode === 'NUMERIQUE_IMAGE') garder(await getImageSignatureUrl(), setImageUrl);
            })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Document introuvable')); });
        return () => { annule = true; urls.forEach(u => URL.revokeObjectURL(u)); };
    }, [id]);

    const executer = async (action: () => Promise<unknown>, succes: string) => {
        setEnCours(true);
        try {
            await action();
            notify.success(succes);
            onTraitee();
        } catch (e) {
            notify.error(messageDe(e, 'Action impossible'));
            setEnCours(false);
        }
    };

    const d = detail?.demande;
    const avecImage = d?.mode === 'NUMERIQUE_IMAGE';
    const imageManquante = avecImage && pdfUrl !== null && imageUrl === null;

    return (
        <Modal isOpen onClose={onClose} title={d?.titre ?? 'Document à signer'} size="large">
            {erreur && <p className="sig-vide">{erreur}</p>}
            {!erreur && !detail && <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Chargement…</p>}
            {detail && d && (
                <div className="sig-examen">
                    <div className="sig-examen-page">
                        {!pdfUrl || !placement
                            ? <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Ouverture du document…</p>
                            : avecImage && etape === 'signer'
                                ? <PlacementSurPdf url={pdfUrl} placement={placement} onChange={setPlacement} imageUrl={imageUrl} />
                                : <PdfViewer url={pdfUrl} className="import-preview-iframe" />}
                    </div>

                    <div className="sig-examen-cote">
                        <dl className="sig-infos">
                            <dt>Type</dt><dd>{d.typeDocumentNom}</dd>
                            <dt>Unité</dt><dd>{d.uoNom}</dd>
                            <dt>Déposé par</dt><dd>{d.deposant}, {attente(d.joursAttente)}</dd>
                            <dt>Accès</dt><dd>{d.prive ? 'Privé' : 'Public'}</dd>
                            {detail.metaData.filter(m => m.valeur).map(m => (
                                <div key={m.nom} className="sig-infos-ligne"><dt>{m.nom}</dt><dd>{m.valeur}</dd></div>
                            ))}
                        </dl>

                        {d.motifRefus && (
                            <div className="sig-alerte">
                                <strong>Déjà refusé le {dateHeure(d.refuseeLe)}</strong>
                                <span>{d.motifRefus}</span>
                            </div>
                        )}
                        {d.derniereErreur && <div className="sig-alerte"><strong>Dernier essai en échec</strong><span>{d.derniereErreur}</span></div>}

                        {etape === 'lecture' && detail.peutSigner && (
                            <div className="sig-bloc">
                                {imageManquante ? (
                                    <>
                                        <span>Ce type de document demande votre signature manuscrite. Enregistrez-la une fois, elle servira ensuite partout.</span>
                                        <button type="button" className="btn-confirm" onClick={onMaSignature}>Enregistrer ma signature</button>
                                    </>
                                ) : (
                                    <button type="button" className="btn-confirm" disabled={!pdfUrl} onClick={() => setEtape('signer')}>
                                        <i className="fa-solid fa-signature" /> Signer
                                    </button>
                                )}
                                {d.obligatoire ? (
                                    <button type="button" className="btn-cancel" onClick={() => setEtape('refuser')}>Refuser et renvoyer à l'archiviste</button>
                                ) : (
                                    <button type="button" className="btn-cancel" disabled={enCours}
                                        onClick={() => executer(() => ecarterDemande(id), 'Document laissé non signé')}>
                                        Ne pas signer
                                    </button>
                                )}
                            </div>
                        )}
                        {etape === 'signer' && (
                            <ActionMotDePasse
                                titre={avecImage ? 'Placez votre signature, puis confirmez' : 'Confirmer la signature numérique'}
                                bouton="Signer" enCours={enCours} onAnnuler={() => setEtape('lecture')}
                                onValider={mdp => executer(() => signerDemande(id, mdp, avecImage ? placement : null),
                                    d.obligatoire ? 'Document signé : il est maintenant dans les archives' : 'Document signé : la version signée est archivée')}
                            />
                        )}
                        {etape === 'refuser' && (
                            <ActionMotif
                                libelle="Motif du refus" aide="Ce que l'archiviste doit corriger" bouton="Refuser" enCours={enCours}
                                onAnnuler={() => setEtape('lecture')}
                                onValider={motif => executer(() => refuserDemande(id, motif), `Document renvoyé à ${d.deposant}`)}
                            />
                        )}
                        <Historique evenements={detail.historique} />
                    </div>
                </div>
            )}
        </Modal>
    );
}

export default DemandeASigner;
