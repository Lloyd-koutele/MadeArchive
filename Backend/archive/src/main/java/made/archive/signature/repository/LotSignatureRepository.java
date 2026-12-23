package made.archive.signature.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.signature.entite.LotSignature;

public interface LotSignatureRepository extends JpaRepository<LotSignature, UUID>
{
    Optional<LotSignature> findFirstBySignataireIdOrderByCreeLeDesc(UUID signataireId);
}
