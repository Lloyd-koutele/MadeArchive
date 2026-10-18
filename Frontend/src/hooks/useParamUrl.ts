import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';

/**
 * Une valeur de l'interface (onglet affiché, vue…) conservée dans l'adresse de la page : `?cle=valeur`. Elle survit
 * donc à un rafraîchissement et à un changement d'onglet, et l'adresse peut être copiée. La valeur par défaut
 * n'apparaît pas dans l'adresse. Une valeur inconnue (adresse modifiée à la main) retombe sur la valeur par défaut.
 * Le changement REMPLACE l'entrée d'historique (changer d'onglet n'empile pas des dizaines de « page précédente »).
 *
 * @param effacer clés à retirer de l'adresse quand cette valeur change (facultatif). Les dashboards n'en passent pas :
 *                la position ouverte dans un onglet est conservée dans l'adresse pendant qu'on visite un autre onglet.
 */
export function useParamUrl<T extends string>(
    cle: string,
    defaut: T,
    valides: readonly T[],
    effacer: readonly string[] = [],
): [T, (valeur: T) => void] {
    const [params, setParams] = useSearchParams();
    const brut = params.get(cle) as T | null;
    const valeur = brut != null && valides.includes(brut) ? brut : defaut;

    const changer = useCallback((nouvelle: T) => {
        setParams(prec => {
            const n = new URLSearchParams(prec);
            if (nouvelle === defaut) n.delete(cle); else n.set(cle, nouvelle);
            effacer.forEach(k => n.delete(k));
            return n;
        }, { replace: true });
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [cle, defaut, setParams]);

    return [valeur, changer];
}

/**
 * Retire de l'adresse la position ouverte dans un onglet (dossier, type…). Changer d'onglet ne l'efface PAS — c'est
 * ce qui permet de revenir exactement où l'on était — mais elle n'a plus de sens quand le contexte change
 * (autre unité organisationnelle sélectionnée, par exemple).
 */
export function useEffacerPosition(): () => void {
    const [, setParams] = useSearchParams();
    return useCallback(() => {
        setParams(prec => {
            const n = new URLSearchParams(prec);
            ['dossier', 'type', 'typeDoc'].forEach(k => n.delete(k));
            return n;
        }, { replace: true });
    }, [setParams]);
}
