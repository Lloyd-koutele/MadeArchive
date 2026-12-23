package made.archive.signature.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.signature.entite.SignatureDocument;

public interface SignatureDocumentRepository extends JpaRepository<SignatureDocument, Long>
{
    List<SignatureDocument> findByDocumentIdOrderById(UUID documentId);
}
