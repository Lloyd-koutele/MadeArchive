import { useEffect, useState } from 'react';
import Pagination from '../hooks/Pagination';
import { listerDemandes } from '../services/signature/SignatureService';
import type { PageDemandes } from '../services/signature/SignatureService';
import { attente, messageDe } from './util';
import Suppleances from './Suppleances';

/** Administrateur d'unité : ce qui attend une signature (sans accès au contenu), et les suppléances. */
function SuiviSignatures() {
    const [page, setPage] = useState(0);
    const [resultat, setResultat] = useState<PageDemandes | null>(null);
    const [erreur, setErreur] = useState<string | null>(null);

    useEffect(() => {
        let annule = false;
        listerDemandes('SUPERVISION', { page })
            .then(r => { if (!annule) { setResultat(r); setErreur(null); } })
            .catch(e => { if (!annule) setErreur(messageDe(e, 'Liste indisponible')); });
        return () => { annule = true; };
    }, [page]);

    return (
        <>
            <section className="sig-page-liste">
                <h2>Documents en attente de signature</h2>
                {erreur && <p className="sig-vide">{erreur}</p>}
                {!erreur && !resultat && <p className="sig-vide"><i className="fa-solid fa-spinner fa-spin" /> Chargement…</p>}
                {resultat && resultat.content.length === 0 && <p className="sig-vide">Aucun document n'attend de signature.</p>}
                {resultat && resultat.content.length > 0 && (
                    <div className="sig-table-cadre">
                        <table className="sig-table">
                            <thead><tr><th>Document</th><th>Type</th><th>Unité</th><th>Déposé par</th><th>État</th></tr></thead>
                            <tbody>
                                {resultat.content.map(d => (
                                    <tr key={d.id}>
                                        <td>{d.titre}</td><td>{d.typeDocumentNom}</td><td>{d.uoNom}</td><td>{d.deposant}</td>
                                        <td className={d.enRetard ? 'sig-retard' : ''}>
                                            {d.statut === 'A_CORRIGER' ? 'Refusé, chez l\'archiviste' : `En attente ${attente(d.joursAttente)}`}
                                        </td>
                                    </tr>
                                ))}
                            </tbody>
                        </table>
                    </div>
                )}
                <Pagination currentPage={page + 1} totalPages={resultat?.totalPages ?? 1} onChange={(p: number) => setPage(p - 1)} />
            </section>
            <Suppleances choisirTitulaire />
        </>
    );
}

export default SuiviSignatures;
