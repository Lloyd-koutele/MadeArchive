package made.archive.document.entite;

/**
 * Ce qu'un type de document exige de son responsable d'unité. La visibilité en découle : OBLIGATOIRE = le document reste
 * masqué jusqu'à la signature ; FACULTATIVE = il est archivé et visible tout de suite, marqué « Non signé ».
 */
public enum ExigenceSignature
{
    AUCUNE,
    FACULTATIVE,
    OBLIGATOIRE
}
