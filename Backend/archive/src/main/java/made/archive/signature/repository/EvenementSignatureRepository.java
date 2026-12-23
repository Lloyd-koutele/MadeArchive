package made.archive.signature.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.signature.entite.EvenementSignature;

public interface EvenementSignatureRepository extends JpaRepository<EvenementSignature, Long>
{
    List<EvenementSignature> findByDemandeIdOrderById(UUID demandeId);
}
