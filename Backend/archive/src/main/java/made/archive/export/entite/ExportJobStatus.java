package made.archive.export.entite;

/** Cycle de vie d'un {@link ExportJob} — voir DocumentExportService. */
public enum ExportJobStatus
{
    EN_ATTENTE,
    EN_COURS,
    PRET,
    ECHEC
}
