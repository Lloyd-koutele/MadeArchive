package made.archive.cryptographie.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import made.archive.cryptographie.entite.CertificatSignature;
import made.archive.cryptographie.entite.CertificatSignature.Genre;

public interface CertificatSignatureRepository extends JpaRepository<CertificatSignature, Long>
{
    Optional<CertificatSignature> findFirstByGenreOrderByIdDesc(Genre genre);

    Optional<CertificatSignature> findFirstByUtilisateurIdAndRevoqueLeIsNullOrderByIdDesc(UUID utilisateurId);

    List<CertificatSignature> findByUtilisateurIdAndRevoqueLeIsNull(UUID utilisateurId);

    Optional<CertificatSignature> findByNumeroSerie(String numeroSerie);
}
