import { useState } from 'react';
import { createPortal } from 'react-dom';
import { useCompteursSignature } from '../services/signature/SignatureService';
import { pluriel } from './util';

/** Posé par la connexion (voir authService.loginUser), retiré à la fermeture : le message s'affiche une fois par connexion. */
const CLE_ACCUEIL = 'accueilSignature';

/** Message d'accueil : ce qu'il y a à signer, ou ce qui est à corriger côté archiviste. */
function AccueilSignature() {
    const compteurs = useCompteursSignature();
    const [aAfficher, setAAfficher] = useState(() => localStorage.getItem(CLE_ACCUEIL) === '1');
    if (!aAfficher || !compteurs) return null;

    const { signataire, obligatoires, enRetard, facultatives, aCorriger, joursRetard } = compteurs;
    const aSigner = signataire && obligatoires + facultatives > 0;
    if (!aSigner && aCorriger === 0) return null;

    const fermer = () => { localStorage.removeItem(CLE_ACCUEIL); setAAfficher(false); };
    const ouvrir = (adresse: string) => { localStorage.removeItem(CLE_ACCUEIL); window.location.assign(adresse); };

    return createPortal(
        <div className="confirm-overlay">
            <div className="confirm-dialog sig-accueil" role="alertdialog" aria-label="Signatures" aria-describedby="sig-accueil-texte">
                <div className="confirm-dialog-header">
                    <i className="fa-solid fa-signature" />
                    <h3>{aSigner ? 'Documents à signer' : 'Documents à corriger'}</h3>
                </div>
                <div id="sig-accueil-texte" className="confirm-dialog-message">
                    {signataire && obligatoires > 0 && (
                        <p>
                            <strong>{pluriel(obligatoires, 'document à signer obligatoirement', 'documents à signer obligatoirement')}</strong>
                            {enRetard > 0 && `, dont ${enRetard} en attente depuis plus de ${joursRetard} jours`}.
                        </p>
                    )}
                    {signataire && facultatives > 0 && (
                        <p>
                            {obligatoires > 0
                                ? pluriel(facultatives, 'autre document peut être signé', 'autres documents peuvent être signés')
                                : pluriel(facultatives, 'document peut être signé', 'documents peuvent être signés')}, sans obligation.
                        </p>
                    )}
                    {aCorriger > 0 && <p><strong>{pluriel(aCorriger, 'document refusé', 'documents refusés')}</strong> à corriger.</p>}
                </div>
                <div className="confirm-dialog-actions">
                    <button type="button" className="confirm-btn-cancel" onClick={fermer}>Plus tard</button>
                    {aCorriger > 0 && (
                        <button type="button" className={aSigner ? 'confirm-btn-cancel' : 'confirm-btn-confirm'}
                            onClick={() => ouvrir('/archiviste?onglet=signatures')}>Voir les refus</button>
                    )}
                    {aSigner && (
                        <button type="button" className="confirm-btn-confirm" onClick={() => ouvrir('/responsable')} autoFocus>
                            Voir les documents à signer
                        </button>
                    )}
                </div>
            </div>
        </div>,
        document.body,
    );
}

export default AccueilSignature;
