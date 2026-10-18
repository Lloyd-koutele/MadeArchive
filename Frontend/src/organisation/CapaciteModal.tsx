import Modal from '../Page/Modal';

interface CapaciteModalProps {
    isOpen: boolean;
    onClose: () => void;
    title: string;
    /** Ligne d'explication sous le titre (ex. nombre de documents déjà rattachés). */
    detail?: string;
    valeur: string;
    onChange: (valeur: string) => void;
    onConfirm: () => void;
    confirmLabel?: string;
    saving?: boolean;
    /** Plancher imposé par le contenu : nombre de documents déjà rattachés (la capacité ne peut pas passer en dessous). */
    minimum?: number;
}

/**
 * Saisie de la capacité maximale d'un point de stockage : un nombre de documents d'au moins 1, jamais vide —
 * il n'existe pas d'emplacement « illimité » (voir PhysicalLocationService.capaciteObligatoire côté serveur).
 * Le nombre est affiché en grand et centré ; le bouton reste inactif tant qu'aucun nombre valide n'est saisi.
 */
function CapaciteModal({ isOpen, onClose, title, detail, valeur, onChange, onConfirm, confirmLabel = 'OK', saving = false, minimum = 1 }: CapaciteModalProps) {
    const nombre = Number(valeur);
    const plancher = Math.max(1, minimum);
    const saisi = valeur.trim() !== '' && Number.isInteger(nombre);
    const sousLePlancher = saisi && nombre < plancher;
    const valide = saisi && nombre >= plancher;

    return (
        <Modal isOpen={isOpen} onClose={onClose} title={title}>
            <form
                className="pl-form pl-capacite-form"
                onSubmit={(e) => { e.preventDefault(); if (valide && !saving) onConfirm(); }}
            >
                <label htmlFor="capacite-max">
                    <span className="pl-capacite-libelle">Nombre maximal de documents</span>
                    {detail && <span className="pl-capacite-detail">{detail}</span>}
                </label>
                <input
                    id="capacite-max"
                    className="pl-capacite-input"
                    type="number"
                    min={plancher}
                    step={1}
                    inputMode="numeric"
                    required
                    autoFocus
                    value={valeur}
                    onChange={(e) => onChange(e.target.value)}
                />
                {sousLePlancher && (
                    <p className="pl-capacite-erreur" role="alert">
                        {minimum > 1
                            ? `Impossible : ${minimum} document(s) sont déjà rattachés à cet emplacement. Saisissez au moins ${minimum}.`
                            : 'Saisissez au moins 1 document.'}
                    </p>
                )}
                <div className="pl-form-actions pl-capacite-actions">
                    <button type="submit" className="sidebar-btn" disabled={!valide || saving}>
                        {saving ? <><i className="fa-solid fa-spinner fa-spin" /> Enregistrement…</> : confirmLabel}
                    </button>
                </div>
            </form>
        </Modal>
    );
}

export default CapaciteModal;
