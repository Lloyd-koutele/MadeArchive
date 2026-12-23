import { useEffect, useRef, useState } from 'react';
import SignaturePad from 'signature_pad';
import { useConfirm } from '../notifications/ConfirmProvider';
import { useNotify } from '../notifications/NotificationProvider';
import { apercuImage, enregistrerImage, getImageSignatureUrl, supprimerImage } from '../services/signature/SignatureService';
import { messageDe } from './util';

const INTENSITE = 50;

/** Signature manuscrite de l'utilisateur : dessinée ou importée, toujours enregistrée sans fond. */
function MaSignature() {
    const notify = useNotify();
    const confirm = useConfirm();
    const [actuelle, setActuelle] = useState<string | null>(null);
    const [chargee, setChargee] = useState(false);
    const [version, setVersion] = useState(0);
    const [mode, setMode] = useState<'dessin' | 'import'>('dessin');
    /** Image de départ (dessin ou fichier) en cours de vérification. */
    const [source, setSource] = useState<Blob | null>(null);
    const [intensite, setIntensite] = useState(INTENSITE);
    const [apercu, setApercu] = useState<string | null>(null);
    const [erreur, setErreur] = useState<string | null>(null);
    const [enCours, setEnCours] = useState(false);

    useEffect(() => {
        let url: string | null = null;
        let annule = false;
        getImageSignatureUrl()
            .then(u => { if (annule) { if (u) URL.revokeObjectURL(u); } else { url = u; setActuelle(u); } })
            .catch(e => { if (!annule) notify.error(messageDe(e, 'Signature illisible')); })
            .finally(() => { if (!annule) setChargee(true); });
        return () => { annule = true; if (url) URL.revokeObjectURL(url); };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [version]);

    // Le nettoyage du fond est refait par le serveur à chaque réglage : l'aperçu est exactement ce qui sera enregistré.
    useEffect(() => {
        if (!source) return;
        let annule = false;
        const attendre = setTimeout(() => {
            setEnCours(true);
            apercuImage(source, intensite)
                .then(a => { if (!annule) { setApercu(`data:image/png;base64,${a.png}`); setErreur(null); } })
                .catch(e => { if (!annule) { setApercu(null); setErreur(messageDe(e, 'Image inutilisable')); } })
                .finally(() => { if (!annule) setEnCours(false); });
        }, 250);
        return () => { annule = true; clearTimeout(attendre); };
    }, [source, intensite]);

    const recommencer = () => { setSource(null); setApercu(null); setErreur(null); setIntensite(INTENSITE); setEnCours(false); };

    const valider = async () => {
        if (!source) return;
        setEnCours(true);
        try {
            await enregistrerImage(source, intensite);
            notify.success('Signature enregistrée. Elle servira aux prochaines signatures.');
            recommencer();
            setVersion(v => v + 1);
        } catch (e) {
            notify.error(messageDe(e, 'Enregistrement impossible'));
            setEnCours(false);
        }
    };

    const supprimer = async () => {
        if (!await confirm({
            title: 'Supprimer ma signature', danger: true, confirmLabel: 'Supprimer',
            message: 'Les documents déjà signés ne changent pas. Il faudra en enregistrer une autre pour les types qui la demandent.',
        })) return;
        try {
            await supprimerImage();
            setActuelle(null);
            setVersion(v => v + 1);
        } catch (e) {
            notify.error(messageDe(e, 'Suppression impossible'));
        }
    };

    return (
        <section className="sig-ma-signature">
            <h2>Ma signature</h2>

            {chargee && actuelle && !source && (
                <div className="sig-actuelle">
                    <img src={actuelle} alt="Votre signature enregistrée" />
                    <button type="button" className="sig-lien" onClick={supprimer}>Supprimer</button>
                </div>
            )}

            {source ? (
                <div className="sig-apercu">
                    <p>Voici le résultat sur un document :</p>
                    <div className="sig-specimen">
                        <span /><span /><span /><span />
                        <div className="sig-specimen-pied">
                            <p>Le responsable de l'unité</p>
                            {apercu
                                ? <img src={apercu} alt="Aperçu de votre signature sans fond" />
                                : <p className="sig-vide">{enCours ? 'Nettoyage du fond…' : ''}</p>}
                        </div>
                    </div>
                    {erreur && <div className="sig-alerte"><span>{erreur}</span></div>}
                    <label className="sig-curseur">
                        Intensité du nettoyage
                        <input type="range" min={0} max={100} step={5} value={intensite} onChange={e => setIntensite(Number(e.target.value))} />
                        <span className="sig-aide">Augmentez s'il reste du fond, baissez si le trait s'efface.</span>
                    </label>
                    <div className="sig-actions">
                        <button type="button" className="btn-cancel" onClick={recommencer}>Reprendre une autre image</button>
                        <button type="button" className="btn-confirm" onClick={valider} disabled={!apercu || enCours}>Valider</button>
                    </div>
                </div>
            ) : (
                <>
                    <h3>{actuelle ? 'La remplacer' : 'Enregistrer ma signature'}</h3>
                    <div className="uo-tabs">
                        <button className={`uo-tab ${mode === 'dessin' ? 'active' : ''}`} onClick={() => setMode('dessin')}>Dessiner</button>
                        <button className={`uo-tab ${mode === 'import' ? 'active' : ''}`} onClick={() => setMode('import')}>Importer une image</button>
                    </div>
                    {mode === 'dessin'
                        ? <Dessin onTermine={setSource} />
                        : (
                            <label className="sig-import">
                                <i className="fa-solid fa-image" />
                                <span>Choisir une photo ou un scan de votre signature</span>
                                <span className="sig-aide">PNG ou JPEG, 8 Mo au plus. Le fond est retiré automatiquement.</span>
                                <input type="file" accept="image/png,image/jpeg" onChange={e => {
                                    const f = e.target.files?.[0];
                                    if (f) setSource(f);
                                    e.target.value = '';
                                }} />
                            </label>
                        )}
                </>
            )}
        </section>
    );
}

function Dessin({ onTermine }: { onTermine: (image: Blob) => void }) {
    const toile = useRef<HTMLCanvasElement>(null);
    const pad = useRef<SignaturePad | null>(null);
    const [vide, setVide] = useState(true);

    useEffect(() => {
        const canvas = toile.current!;
        // Trait bleu nuit sur fond transparent : l'image exportée n'a déjà aucun fond.
        const p = new SignaturePad(canvas, { penColor: 'rgb(18, 32, 110)', minWidth: 1, maxWidth: 3.2 });
        pad.current = p;
        const ajuster = () => {
            const ratio = Math.max(window.devicePixelRatio || 1, 2);
            const largeur = Math.round(canvas.offsetWidth * ratio);
            const hauteur = Math.round(canvas.offsetHeight * ratio);
            if (largeur === 0 || (canvas.width === largeur && canvas.height === hauteur)) return;
            const traits = p.toData();
            canvas.width = largeur;
            canvas.height = hauteur;
            canvas.getContext('2d')!.scale(ratio, ratio);
            p.fromData(traits);   // changer la taille efface la zone : on redessine
        };
        ajuster();
        const observateur = new ResizeObserver(ajuster);
        observateur.observe(canvas);
        const fini = () => setVide(p.isEmpty());
        p.addEventListener('endStroke', fini);
        return () => { observateur.disconnect(); p.removeEventListener('endStroke', fini); p.off(); };
    }, []);

    return (
        <div className="sig-dessin">
            <canvas ref={toile} aria-label="Zone de dessin de la signature" />
            <div className="sig-actions">
                <button type="button" className="btn-cancel" disabled={vide} onClick={() => { pad.current?.clear(); setVide(true); }}>Effacer</button>
                <button type="button" className="btn-confirm" disabled={vide}
                    onClick={() => toile.current?.toBlob(b => { if (b) onTermine(b); }, 'image/png')}>
                    Continuer
                </button>
            </div>
        </div>
    );
}

export default MaSignature;
