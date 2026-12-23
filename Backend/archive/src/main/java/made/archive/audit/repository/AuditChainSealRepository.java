package made.archive.audit.repository;

import made.archive.audit.entite.AuditChainSeal;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditChainSealRepository extends JpaRepository<AuditChainSeal, Long>
{
    AuditChainSeal findTopByOrderByIdDesc();

    java.util.List<AuditChainSeal> findAllByOrderByIdAsc();

    /** Dernier scellement RÉUSSI (jeton RFC 3161 obtenu) — voir AuditChainService.scellerSiNecessaire. */
    AuditChainSeal findTopByHorodatageTokenIsNotNullOrderByIdDesc();
}
