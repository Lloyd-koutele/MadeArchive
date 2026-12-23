package made.archive.signature.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import made.archive.signature.entite.SuppleanceSignature;

public interface SuppleanceSignatureRepository extends JpaRepository<SuppleanceSignature, Long>
{
    /** Suppléances en vigueur ce jour, entre deux comptes actifs. */
    @Query("""
        SELECT s FROM SuppleanceSignature s JOIN FETCH s.titulaire t JOIN FETCH s.suppleant u
        WHERE s.annuleeLe IS NULL AND s.debut <= :jour AND s.fin >= :jour AND t.actif = true AND u.actif = true
        """)
    List<SuppleanceSignature> findEnVigueur(@Param("jour") LocalDate jour);

    @Query("""
        SELECT s FROM SuppleanceSignature s JOIN FETCH s.titulaire JOIN FETCH s.suppleant JOIN FETCH s.creePar
        WHERE s.annuleeLe IS NULL AND s.fin >= :jour ORDER BY s.debut
        """)
    List<SuppleanceSignature> findAVenirOuEnVigueur(@Param("jour") LocalDate jour);
}
