package made.archive.signature.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import made.archive.signature.entite.DemandeSignature;
import made.archive.signature.entite.StatutDemande;

public interface DemandeSignatureRepository extends JpaRepository<DemandeSignature, UUID>
{
    @Query("""
        SELECT d FROM DemandeSignature d
        JOIN FETCH d.uniteOrganisationnelle
        JOIN FETCH d.typeDocument
        JOIN FETCH d.deposant
        LEFT JOIN FETCH d.document
        WHERE d.id = :id
        """)
    Optional<DemandeSignature> findCompleteById(@Param("id") UUID id);

    /** En attente de signature dans ces unités. Une facultative ne compte plus si son document a été remplacé, supprimé ou abîmé. */
    @Query("""
        SELECT d FROM DemandeSignature d
        JOIN FETCH d.uniteOrganisationnelle
        JOIN FETCH d.typeDocument
        JOIN FETCH d.deposant
        LEFT JOIN FETCH d.document
        LEFT JOIN d.document doc
        WHERE d.statut IN (made.archive.signature.entite.StatutDemande.EN_ATTENTE, made.archive.signature.entite.StatutDemande.EN_COURS)
          AND d.uniteOrganisationnelle.id IN :uoIds
          AND (d.obligatoire = true
               OR (doc.status = made.archive.document.entite.DocumentStatus.ACTIVE AND doc.derniereVersion = true))
        ORDER BY d.soumiseLe
        """)
    List<DemandeSignature> findASigner(@Param("uoIds") Collection<Long> uoIds);

    /** Dépôts à signature obligatoire encore ouverts d'une unité : en attente de signature ou à corriger. */
    @Query("""
        SELECT d FROM DemandeSignature d
        JOIN FETCH d.uniteOrganisationnelle
        JOIN FETCH d.typeDocument
        JOIN FETCH d.deposant
        LEFT JOIN FETCH d.document
        WHERE d.obligatoire = true AND d.uniteOrganisationnelle.id IN :uoIds AND d.statut IN :statuts
        ORDER BY d.soumiseLe
        """)
    List<DemandeSignature> findObligatoires(@Param("uoIds") Collection<Long> uoIds, @Param("statuts") Collection<StatutDemande> statuts);

    @Query("""
        SELECT d FROM DemandeSignature d
        JOIN FETCH d.uniteOrganisationnelle
        JOIN FETCH d.typeDocument
        JOIN FETCH d.deposant
        LEFT JOIN FETCH d.document
        WHERE d.obligatoire = true AND d.statut = made.archive.signature.entite.StatutDemande.EN_ATTENTE AND d.soumiseLe < :limite
        """)
    List<DemandeSignature> findEnRetard(@Param("limite") Instant limite);

    /** Demande dont ce document est issu (version signée) ou qui le propose à la signature. */
    @Query("SELECT d FROM DemandeSignature d WHERE d.documentSigne.id = :documentId OR d.document.id = :documentId ORDER BY d.creeLe DESC")
    List<DemandeSignature> findByDocumentConcerne(@Param("documentId") UUID documentId);

    @Modifying
    @Query("UPDATE DemandeSignature d SET d.derniereRelanceLe = :jour WHERE d.id IN :ids")
    void marquerRelancees(@Param("ids") Collection<UUID> ids, @Param("jour") LocalDate jour);
}
