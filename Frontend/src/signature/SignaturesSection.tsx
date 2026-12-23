import { useEffect, useState } from 'react';
import { getSignaturesDocument } from '../services/signature/SignatureService';
import type { SignaturesDocument, SignatureVerifiee } from '../services/signature/SignatureService';
import { dateHeure, messageDe } from './util';

const constat = (s: SignatureVerifiee): string => {
    if (s.valide) return 'Signature valide';
    if (!s.integre) return 'Signature non valide : le fichier a été modifié après la signature';
    if (!s.emetteurReconnu) return 'Certificat non reconnu par l\'autorité de MadeArchive';
    if (!s.certificatValideALaDate) return 'Certificat expiré ou révoqué au moment de la signature';
    return 'Signature non valide : elle ne couvre pas tout le fichier';
};

/** Signatures d'un document archivé : relues dans le PDF et recontrôlées par le serveur à chaque ouverture. */
function SignaturesSection({ documentId, etat }: { documentId: string; etat?: string | null }) {
    const [donnees, setDonnees] = useState<SignaturesDocument | null>(null);
    const [erreur, setErreur] = useState<string | null>(null);

    useEffect(() => {
        if (etat !== 'SIGNE') return;
        let annule = false;
        getSignaturesDocument(documentId)
            .then(d => { if (!annule) setDonnees(d); })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Signatures illisibles')); });
        return () => { annule = true; setDonnees(null); setErreur(null); };
    }, [documentId, etat]);

    if (etat !== 'SIGNE') return null;
    return (
        <div className="sig-section">
            <strong>Signature du responsable</strong>
            {erreur && <span className="sig-retard">{erreur}</span>}
            {!erreur && !donnees && <span className="sig-aide">Vérification…</span>}
            {donnees?.signatures.length === 0 && <span className="sig-retard">Aucune signature trouvée dans le fichier</span>}
            {donnees?.signatures.map((s, i) => (
                <div key={i} className={`sig-verifiee ${s.valide ? '' : 'sig-verifiee-ko'}`}>
                    <i className={`fa-solid ${s.valide ? 'fa-circle-check' : 'fa-triangle-exclamation'}`} />
                    <div>
                        <span><strong>{s.signataire}</strong>{s.fonction && `, ${s.fonction}`}</span>
                        <span>Le {dateHeure(s.signeeLe)}{s.parLot && ', dans un lot'}</span>
                        <span>{constat(s)}</span>
                        <span className="sig-aide">Certificat n° {s.numeroSerie}</span>
                    </div>
                </div>
            ))}
        </div>
    );
}

export default SignaturesSection;
