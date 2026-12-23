package made.archive.classement.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.classement.entite.PhysicalLocation;

public interface PhysicalLocationRepository extends JpaRepository<PhysicalLocation, UUID>
{
    List<PhysicalLocation> findByParentId(UUID parentId);

    List<PhysicalLocation> findByParentIsNullAndUniteOrganisationnelleId(Long uniteOrganisationnelleId);

    /** Tous les nœuds d'une UO (tout statut confondu) — pour reconstruire l'arbre complet en mémoire. */
    List<PhysicalLocation> findByUniteOrganisationnelleId(Long uniteOrganisationnelleId);

    List<PhysicalLocation> findByUniteOrganisationnelleIdAndStoragePointTrueAndStatus(
        Long uniteOrganisationnelleId, made.archive.classement.entite.LocationStatus status);

    Optional<PhysicalLocation> findByIdAndUniteOrganisationnelleId(UUID id, Long uniteOrganisationnelleId);

    /** Tous les nœuds (storagePoint=true) liés à CE dossier précisément —
     *  plusieurs peuvent exister pour un même dossier volumineux, voir
     *  LocationModeContrainte.DOSSIER. */
    List<PhysicalLocation> findByDossierIdAndUniteOrganisationnelleId(Long dossierId, Long uniteOrganisationnelleId);

    /** Un emplacement n'accepte que l'un de ces dossiers — ils ne peuvent pas être supprimés. */
    boolean existsByDossierIdIn(java.util.Collection<Long> dossierIds);

    /** [id, nom, parentId] de tous les emplacements des UO données — projection plate pour l'export (hors session). */
    @org.springframework.data.jpa.repository.Query("SELECT l.id, l.name, l.parent.id FROM PhysicalLocation l WHERE l.uniteOrganisationnelle.id IN :uoIds")
    java.util.List<Object[]> findEmplacementsPourExport(@org.springframework.data.repository.query.Param("uoIds") java.util.Collection<Long> uoIds);
}
