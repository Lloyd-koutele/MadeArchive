package made.archive.signature.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.signature.entite.ElementLotSignature;

public interface ElementLotSignatureRepository extends JpaRepository<ElementLotSignature, Long>
{
    List<ElementLotSignature> findByLotIdOrderById(UUID lotId);
}
