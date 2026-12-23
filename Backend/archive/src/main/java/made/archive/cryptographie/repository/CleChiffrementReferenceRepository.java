package made.archive.cryptographie.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.cryptographie.entite.CleChiffrementReference;

public interface CleChiffrementReferenceRepository extends JpaRepository<CleChiffrementReference, Long>
{
}
