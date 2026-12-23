package made.archive.audit.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.audit.entite.AuditChainConfig;

public interface AuditChainConfigRepository extends JpaRepository<AuditChainConfig, Long>
{
}
