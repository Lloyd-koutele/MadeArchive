import { useId } from 'react';
import type { ExigenceSignature } from '../services/signature/SignatureService';
import type { ReglageSignatureType } from './reglage';
import { CadreSignature, ContenuCadre } from './ZonePlacement';
import '../Style/signature/Signature.css';

const EXIGENCES: { valeur: ExigenceSignature; nom: string; effet: string }[] = [
    { valeur: 'AUCUNE', nom: 'Aucune', effet: 'Le document est archivé et visible tout de suite.' },
    { valeur: 'FACULTATIVE', nom: 'Facultative', effet: 'Visible tout de suite, marqué « Non signé ». La version signée le remplace si le responsable signe.' },
    { valeur: 'OBLIGATOIRE', nom: 'Obligatoire', effet: 'Masqué jusqu\'à la signature : seuls l\'archiviste et le responsable le voient.' },
];

/** Signature attendue du responsable d'unité pour un type de document. */
function ReglageSignature({ valeur, onChange, existant = false }: {
    valeur: ReglageSignatureType; onChange: (r: ReglageSignatureType) => void; existant?: boolean;
}) {
    const id = useId();
    return (
        <fieldset className="sig-reglage">
            <legend>Signature du responsable d'unité</legend>
            <div className="sig-choix">
                {EXIGENCES.map(e => (
                    <label key={e.valeur}>
                        <input type="radio" name={`${id}-exigence`} checked={valeur.exigence === e.valeur}
                            onChange={() => onChange({ ...valeur, exigence: e.valeur })} />
                        {e.nom}
                    </label>
                ))}
            </div>
            <p className="sig-aide">
                {EXIGENCES.find(e => e.valeur === valeur.exigence)!.effet}
                {existant && ' Un changement ne concerne que les prochains dépôts.'}
            </p>
            {valeur.exigence !== 'AUCUNE' && (
                <>
                    <div className="sig-choix">
                        <label>
                            <input type="radio" name={`${id}-mode`} checked={valeur.mode === 'NUMERIQUE'}
                                onChange={() => onChange({ ...valeur, mode: 'NUMERIQUE' })} />
                            Numérique seule
                        </label>
                        <label>
                            <input type="radio" name={`${id}-mode`} checked={valeur.mode === 'NUMERIQUE_IMAGE'}
                                onChange={() => onChange({ ...valeur, mode: 'NUMERIQUE_IMAGE' })} />
                            Numérique et manuscrite
                        </label>
                    </div>
                    <label className="sig-case">
                        <input type="checkbox" checked={valeur.lotAutorise} onChange={e => onChange({ ...valeur, lotAutorise: e.target.checked })} />
                        Peut être signé par lot
                    </label>
                    {valeur.mode === 'NUMERIQUE_IMAGE' && (
                        <div className="sig-reglage-place">
                            <div className="sig-feuille">
                                <span /><span /><span /><span /><span />
                                <CadreSignature placement={valeur.placement} onChange={p => onChange({ ...valeur, placement: p })}>
                                    <ContenuCadre imageUrl={null} />
                                </CadreSignature>
                            </div>
                            <div>
                                <label className="sig-etiquette">
                                    Page à signer
                                    <select className="sig-champ" value={valeur.placement.page}
                                        onChange={e => onChange({ ...valeur, placement: { ...valeur.placement, page: Number(e.target.value) } })}>
                                        <option value={0}>Dernière page</option>
                                        <option value={1}>Première page</option>
                                        {valeur.placement.page > 1 && <option value={valeur.placement.page}>Page {valeur.placement.page}</option>}
                                    </select>
                                </label>
                                <p className="sig-aide">Glissez le cadre à l'endroit habituel de la signature. Le responsable pourra le déplacer pour chaque document.</p>
                            </div>
                        </div>
                    )}
                </>
            )}
        </fieldset>
    );
}

export default ReglageSignature;
