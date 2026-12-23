import { useEffect, useRef, useState } from 'react';
import type { PointerEvent, KeyboardEvent, ReactNode } from 'react';
import * as pdfjsLib from 'pdfjs-dist';
import type { PDFDocumentProxy } from 'pdfjs-dist';
import pdfWorkerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
import type { Placement } from '../services/signature/SignatureService';

pdfjsLib.GlobalWorkerOptions.workerSrc = pdfWorkerUrl;

const LARGEUR_MIN = 0.08;
const HAUTEUR_MIN = 0.03;

const borner = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v));

/** Cadre de signature que l'on déplace et redimensionne sur la page (souris, doigt, ou flèches du clavier). */
export function CadreSignature({ placement, onChange, children }: {
    placement: Placement;
    onChange: (p: Placement) => void;
    children?: ReactNode;
}) {
    const geste = useRef<{ x: number; y: number; depart: Placement; taille: boolean; l: number; h: number } | null>(null);

    const commencer = (e: PointerEvent<HTMLDivElement>) => {
        const page = e.currentTarget.parentElement!.getBoundingClientRect();
        geste.current = {
            x: e.clientX, y: e.clientY, depart: placement, l: page.width, h: page.height,
            taille: (e.target as HTMLElement).dataset.poignee === '1',
        };
        e.currentTarget.setPointerCapture(e.pointerId);
        e.preventDefault();
        e.currentTarget.focus();
    };

    const bouger = (e: PointerEvent<HTMLDivElement>) => {
        const g = geste.current;
        if (!g) return;
        const dx = (e.clientX - g.x) / g.l;
        const dy = (e.clientY - g.y) / g.h;
        const d = g.depart;
        onChange(g.taille
            ? { ...d, largeur: borner(d.largeur + dx, LARGEUR_MIN, 1 - d.x), hauteur: borner(d.hauteur + dy, HAUTEUR_MIN, 1 - d.y) }
            : { ...d, x: borner(d.x + dx, 0, 1 - d.largeur), y: borner(d.y + dy, 0, 1 - d.hauteur) });
    };

    const auClavier = (e: KeyboardEvent) => {
        const sens = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key];
        if (!sens) return;
        e.preventDefault();
        const [dx, dy] = sens.map(v => v * 0.01);
        onChange(e.shiftKey
            ? { ...placement, largeur: borner(placement.largeur + dx, LARGEUR_MIN, 1 - placement.x),
                hauteur: borner(placement.hauteur + dy, HAUTEUR_MIN, 1 - placement.y) }
            : { ...placement, x: borner(placement.x + dx, 0, 1 - placement.largeur), y: borner(placement.y + dy, 0, 1 - placement.hauteur) });
    };

    return (
        <div
            className="sig-cadre"
            role="group"
            tabIndex={0}
            aria-label="Emplacement de la signature : flèches pour déplacer, Maj + flèches pour redimensionner"
            style={{
                left: `${placement.x * 100}%`, top: `${placement.y * 100}%`,
                width: `${placement.largeur * 100}%`, height: `${placement.hauteur * 100}%`,
            }}
            onPointerDown={commencer}
            onPointerMove={bouger}
            onPointerUp={() => { geste.current = null; }}
            onPointerCancel={() => { geste.current = null; }}
            onKeyDown={auClavier}
        >
            {children}
            <span className="sig-cadre-poignee" data-poignee="1" />
        </div>
    );
}

/** Ce que contiendra le cadre : l'image, puis les lignes nom / fonction / date, comme dans le PDF signé. */
export function ContenuCadre({ imageUrl }: { imageUrl: string | null }) {
    return (
        <>
            {imageUrl
                ? <img src={imageUrl} alt="Votre signature" draggable={false} />
                : <span className="sig-cadre-vide">Signature</span>}
            <span className="sig-cadre-texte">Nom, fonction et date</span>
        </>
    );
}

/** Une page de PDF à la fois, avec le cadre de signature par-dessus. */
export function PlacementSurPdf({ url, placement, onChange, imageUrl }: {
    url: string;
    placement: Placement;
    onChange: (p: Placement) => void;
    imageUrl: string | null;
}) {
    const [pdf, setPdf] = useState<PDFDocumentProxy | null>(null);
    const [erreur, setErreur] = useState(false);
    const toile = useRef<HTMLCanvasElement>(null);
    const total = pdf?.numPages ?? 0;
    const page = total === 0 ? 1 : placement.page === 0 ? total : Math.min(placement.page, total);

    useEffect(() => {
        let annule = false;
        const chargement = pdfjsLib.getDocument({ url });
        chargement.promise.then(p => { if (!annule) setPdf(p); }).catch(() => { if (!annule) setErreur(true); });
        return () => { annule = true; setPdf(null); setErreur(false); void chargement.destroy(); };
    }, [url]);

    useEffect(() => {
        if (!pdf || !toile.current) return;
        let annule = false;
        let tache: ReturnType<Awaited<ReturnType<PDFDocumentProxy['getPage']>>['render']> | null = null;
        void pdf.getPage(page).then(p => {
            const canvas = toile.current;
            if (annule || !canvas) return;
            const base = p.getViewport({ scale: 1 });
            // Assez fin pour lire le texte autour du cadre, sans dépasser ce que le navigateur sait dessiner.
            const vue = p.getViewport({ scale: Math.min(3, 1400 / base.width) });
            canvas.width = vue.width;
            canvas.height = vue.height;
            tache = p.render({ canvas, canvasContext: canvas.getContext('2d')!, viewport: vue });
            tache.promise.catch(() => { /* page changée pendant le dessin */ });
        }).catch(() => { if (!annule) setErreur(true); });
        return () => { annule = true; tache?.cancel(); };
    }, [pdf, page]);

    if (erreur) return <p className="sig-vide">Impossible d'afficher ce document.</p>;

    const aller = (n: number) => onChange({ ...placement, page: n });

    return (
        <div className="sig-placement">
            <div className="sig-placement-barre">
                <button type="button" onClick={() => aller(page - 1)} disabled={page <= 1} aria-label="Page précédente">
                    <i className="fa-solid fa-chevron-left" />
                </button>
                <span>Page {page} / {total || '…'}</span>
                <button type="button" onClick={() => aller(page + 1)} disabled={page >= total} aria-label="Page suivante">
                    <i className="fa-solid fa-chevron-right" />
                </button>
                <span className="sig-aide">Glissez le cadre à l'endroit voulu, tirez son coin pour l'agrandir</span>
            </div>
            <div className="sig-placement-defile">
                <div className="sig-page">
                    <canvas ref={toile} />
                    {pdf && (
                        <CadreSignature placement={placement} onChange={onChange}>
                            <ContenuCadre imageUrl={imageUrl} />
                        </CadreSignature>
                    )}
                </div>
            </div>
        </div>
    );
}
