import { PLACEMENT_PAR_DEFAUT } from '../services/signature/SignatureService';
import type { ExigenceSignature, ModeSignature, Placement } from '../services/signature/SignatureService';
import type { TypeDocumentDto } from '../services/document/TypedocumentService';

export interface ReglageSignatureType { exigence: ExigenceSignature; mode: ModeSignature; lotAutorise: boolean; placement: Placement }

export const REGLAGE_PAR_DEFAUT: ReglageSignatureType = {
    exigence: 'AUCUNE', mode: 'NUMERIQUE', lotAutorise: true, placement: PLACEMENT_PAR_DEFAUT,
};

export const reglageDe = (t: TypeDocumentDto): ReglageSignatureType => ({
    exigence: t.signatureExigence ?? 'AUCUNE',
    mode: t.signatureMode ?? 'NUMERIQUE',
    lotAutorise: t.signatureLotAutorise ?? true,
    placement: t.signatureX == null ? PLACEMENT_PAR_DEFAUT : {
        page: t.signaturePage ?? 0, x: t.signatureX, y: t.signatureY!, largeur: t.signatureLargeur!, hauteur: t.signatureHauteur!,
    },
});

export const champsSignature = (r: ReglageSignatureType) => ({
    signatureExigence: r.exigence, signatureMode: r.mode, signatureLotAutorise: r.lotAutorise,
    signaturePage: r.placement.page, signatureX: r.placement.x, signatureY: r.placement.y,
    signatureLargeur: r.placement.largeur, signatureHauteur: r.placement.hauteur,
});
