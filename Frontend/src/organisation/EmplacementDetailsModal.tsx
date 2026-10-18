import { useEffect, useMemo, useState } from 'react';
import Modal from '../Page/Modal';
import { getContenuEmplacement } from '../services/organisation/PhysicalLocationService';
import type { PhysicalLocationNodeDto, PhysicalLocationContenuDto } from '../services/organisation/PhysicalLocationService';
import { getArbreDossiers, getDossierDetail } from '../services/organisation/DossierService';
import type { DossierArbreNodeDto, TypeAttenduDto } from '../services/organisation/DossierService';

interface EmplacementDetailsModalProps {
    isOpen: boolean;
    onClose: () => void;
    /** Emplacement dont on affiche les détails. */
    node: PhysicalLocationNodeDto | null;
    /** Arbre complet des emplacements de l'UO (déjà chargé par le panneau) : sert à retrouver la lignée. */
    arbre: PhysicalLocationNodeDto[];
    uoId: number | null;
}

/** Chemin racine → nœud demandé dans l'arbre, ou null s'il n'y figure pas. */
function cheminVers(arbre: PhysicalLocationNodeDto[], id: string): PhysicalLocationNodeDto[] | null {
    for (const n of arbre) {
        if (n.id === id) return [n];
        const sous = cheminVers(n.children ?? [], id);
        if (sous) return [n, ...sous];
    }
    return null;
}

/** Position affichée à plat : « A / B / C », le dernier élément (celui qu'on consulte) en valeur. */
function Position({ noms }: { noms: string[] }) {
    return (
        <p className="ed-ligne">
            {noms.map((nom, i) => (
                <span key={i}>
                    {i > 0 && <span className="ed-sep"> / </span>}
                    {i === noms.length - 1 ? <strong>{nom}</strong> : nom}
                </span>
            ))}
        </p>
    );
}

/**
 * Détails d'un emplacement physique (lecture seule), tout est affiché à plat.
 *  - Nœud chemin : sa position (jusqu'à la racine). Pas de liste d'enfants.
 *  - Point de stockage : sa position, sa capacité et son taux d'occupation, et « Ce qu'il contient » : le dossier ou le
 *    type de document auquel il est lié, le nombre de documents actuel, et la répartition réelle par type et par dossier.
 */
function EmplacementDetailsModal({ isOpen, onClose, node, arbre, uoId }: EmplacementDetailsModalProps) {
    const [contenu, setContenu] = useState<PhysicalLocationContenuDto | null>(null);
    const [arbreDossiers, setArbreDossiers] = useState<DossierArbreNodeDto[] | null>(null);
    const [typesAttendus, setTypesAttendus] = useState<TypeAttenduDto[]>([]);

    const chemin = useMemo(() => (node ? cheminVers(arbre, node.id) ?? [node] : []), [arbre, node]);
    const courant = chemin.length > 0 ? chemin[chemin.length - 1] : node;   // version à jour dans l'arbre

    const estStockage = !!courant?.storagePoint;
    const dossierLieId = estStockage && courant?.modeContrainte === 'DOSSIER' ? courant.dossierId ?? null : null;

    // Contenu réel (par type et par dossier) d'un point de stockage
    useEffect(() => {
        setContenu(null);
        if (!isOpen || !courant || !estStockage) return;
        let annule = false;
        getContenuEmplacement(courant.id).then(c => { if (!annule) setContenu(c); }).catch(() => { if (!annule) setContenu({ total: courant.nombreDocuments, parType: [], parDossier: [] }); });
        return () => { annule = true; };
    }, [isOpen, courant?.id, estStockage, courant?.nombreDocuments]);

    // Arbre des dossiers : pour nommer le dossier lié et ceux où se trouvent les documents
    const besoinDossiers = dossierLieId != null || (contenu?.parDossier.length ?? 0) > 0;
    useEffect(() => {
        if (!isOpen || !besoinDossiers || uoId == null) { setArbreDossiers(null); return; }
        let annule = false;
        getArbreDossiers(uoId).then(d => { if (!annule) setArbreDossiers(d); }).catch(() => { if (!annule) setArbreDossiers([]); });
        return () => { annule = true; };
    }, [isOpen, besoinDossiers, uoId]);

    // Types de documents attendus dans le dossier lié
    useEffect(() => {
        setTypesAttendus([]);
        if (!isOpen || dossierLieId == null) return;
        let annule = false;
        getDossierDetail(dossierLieId).then(d => { if (!annule) setTypesAttendus(d.typesAttendus ?? []); }).catch(() => {});
        return () => { annule = true; };
    }, [isOpen, dossierLieId]);

    const nomDossier = useMemo(() => {
        const parId = new Map((arbreDossiers ?? []).map(d => [d.id, d]));
        return (id: number): string | null => {
            const noms: string[] = [];
            let cur = parId.get(id);
            while (cur) {
                noms.unshift(cur.nom);
                cur = cur.parentId != null ? parId.get(cur.parentId) : undefined;
            }
            return noms.length > 0 ? noms.join(' / ') : null;
        };
    }, [arbreDossiers]);

    if (!courant) return null;
    const noms = chemin.map(n => n.name);
    const inactif = courant.status !== 'ACTIVE';
    const taux = courant.capaciteMax != null && courant.capaciteMax > 0
        ? Math.min(100, Math.round((courant.nombreDocuments / courant.capaciteMax) * 100)) : null;

    const dossierLie = dossierLieId != null ? nomDossier(dossierLieId) ?? courant.dossierNom ?? 'dossier non accessible' : null;
    const dossiersPresents = (contenu?.parDossier ?? []).map(d => ({ libelle: nomDossier(d.dossierId), nombre: d.nombre }));
    const nonNommes = dossiersPresents.filter(d => d.libelle == null).reduce((t, d) => t + d.nombre, 0);

    return (
        <Modal isOpen={isOpen} onClose={onClose} title={`Détails — "${courant.name}"`}>
            <div className="ed-details">
                <p className="ed-type">
                    <span className={`pl-type-tag ${estStockage ? 'stockage' : 'chemin'}`}>
                        <i className={`fa-solid ${estStockage ? 'fa-box' : 'fa-diagram-project'}`} />
                        {estStockage ? 'Point de stockage' : 'Nœud chemin'}
                    </span>
                    {inactif && <span className="pl-status-tag">Inactif</span>}
                </p>

                <section>
                    <h4>Position</h4>
                    <Position noms={noms} />
                </section>

                {estStockage && (
                    <>
                        <section>
                            <h4>Capacité</h4>
                            {courant.capaciteMax != null ? (
                                <>
                                    <p className="ed-capacite">
                                        <span className="ed-capacite-nombre">{courant.nombreDocuments}</span>
                                        <span className="ed-capacite-sur"> / {courant.capaciteMax} document(s)</span>
                                    </p>
                                    <div className="ed-jauge" role="img" aria-label={`Occupation : ${taux ?? 0} %`}>
                                        <div className={`ed-jauge-remplie ${taux === 100 ? 'plein' : ''}`} style={{ width: `${taux ?? 0}%` }} />
                                    </div>
                                    <p className="ed-note">{taux === 100 ? 'Plein' : `${courant.capaciteMax - courant.nombreDocuments} place(s) restante(s)`} ({taux} % occupé)</p>
                                </>
                            ) : (
                                <p className="ed-note">Capacité non renseignée ({courant.nombreDocuments} document(s)). Indiquez-la dans « Modifier ».</p>
                            )}
                        </section>

                        <section>
                            <h4>Ce qu'il contient</h4>
                            {courant.modeContrainte === 'DOSSIER' && (
                                <>
                                    <p className="ed-ligne">Dossier lié : <strong>{dossierLie}</strong></p>
                                    <p className="ed-ligne">
                                        Type(s) de document : {typesAttendus.length > 0
                                            ? <strong>{typesAttendus.map(t => t.nom).join(', ')}</strong>
                                            : <span className="ed-note">aucun type précisé pour ce dossier</span>}
                                    </p>
                                </>
                            )}
                            {courant.modeContrainte === 'TYPE_UNIQUE' && (
                                <p className="ed-ligne">Type de document lié : <strong>{courant.typeDocumentAccepteNom ?? 'non précisé'}</strong></p>
                            )}
                            {courant.modeContrainte !== 'DOSSIER' && courant.modeContrainte !== 'TYPE_UNIQUE' && (
                                <p className="ed-ligne">Aucune contrainte : tout type de document et tout dossier.</p>
                            )}

                            <p className="ed-ligne">Actuellement : <strong>{courant.nombreDocuments} document(s)</strong></p>
                            {contenu && contenu.parType.length > 0 && (
                                <p className="ed-ligne">Types présents : {contenu.parType.map(t => `${t.type} (${t.nombre})`).join(' · ')}</p>
                            )}
                            {contenu && contenu.parDossier.length > 0 && (
                                <p className="ed-ligne">
                                    Dossiers présents : {dossiersPresents.filter(d => d.libelle != null).map(d => `${d.libelle} (${d.nombre})`).join(' · ')}
                                    {nonNommes > 0 && `${dossiersPresents.some(d => d.libelle != null) ? ' · ' : ''}dossier(s) non accessible(s) (${nonNommes})`}
                                </p>
                            )}
                        </section>
                    </>
                )}
            </div>
        </Modal>
    );
}

export default EmplacementDetailsModal;
