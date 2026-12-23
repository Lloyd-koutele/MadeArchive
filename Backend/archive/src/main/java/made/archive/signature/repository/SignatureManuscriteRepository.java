package made.archive.signature.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.signature.entite.SignatureManuscrite;

public interface SignatureManuscriteRepository extends JpaRepository<SignatureManuscrite, UUID>
{
}
