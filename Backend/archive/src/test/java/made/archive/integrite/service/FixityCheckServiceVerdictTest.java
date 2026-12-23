package made.archive.integrite.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import made.archive.integrite.entite.CheckResult;
import made.archive.document.entite.Document;
import made.archive.document.entite.DocumentStatus;
import made.archive.integrite.entite.FixityCheckResult;
import made.archive.notification.entite.NotificationType;
import made.archive.document.repository.DataTypeRepository;
import made.archive.document.repository.DocumentRepository;
import made.archive.integrite.repository.FixityCheckResultRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.audit.service.AuditLogService;
import made.archive.integrite.service.PreuveIntegriteService.Constat;
import made.archive.integrite.service.PreuveIntegriteService.Verdict;
import made.archive.notification.service.NotificationService;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.stockage.service.StorageService;

import made.archive.document.service.DocumentService;
import made.archive.recherche.service.MeilisearchService;
import made.archive.ocr.service.OcrService;
/** Ce que le contrôle d'intégrité fait de chaque verdict de l'arbitre : corruption, preuve altérée, ou rien. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FixityCheckServiceVerdictTest
{
    @Mock StorageService storageService;
    @Spy HashService hashService = new HashService();
    @Mock DocumentRepository documentRepository;
    @Mock FixityCheckResultRepository fixityCheckResultRepository;
    @Mock DocumentEncryptionService documentEncryptionService;
    @Mock NotificationService notificationService;
    @Mock UniteOrganisationnelleService uniteOrganisationnelleService;
    @Mock DocumentService documentService;
    @Mock UserRepository userRepository;
    @Mock AuditLogService auditLogService;
    @Mock MeilisearchService meilisearchService;
    @Mock PreuveIntegriteService preuveIntegriteService;
    @Mock AlerteIntegriteService alerteIntegriteService;
    @Mock made.archive.cryptographie.service.ControleCleChiffrementService controleCle;
    @Mock OcrService ocrService;
    @Mock DataTypeRepository dataTypeRepository;
    @InjectMocks FixityCheckService service;

    private Document document;

    @BeforeEach
    void init() throws Exception
    {
        document = new Document();
        document.setId(UUID.randomUUID());
        document.setTitre("Facture");
        document.setStatus(DocumentStatus.ACTIVE);
        document.setStorageKey("pdfa/x.pdf");
        when(documentRepository.findAllById(any())).thenReturn(List.of(document));
        service.delaiConfirmationAbsenceMs = 0;
        when(storageService.presence(anyString())).thenReturn(StorageService.Presence.PRESENT);
        when(storageService.download(anyString())).thenAnswer(i -> new ByteArrayInputStream(new byte[] { 1 }));
        when(documentEncryptionService.decrypt(any())).thenReturn("contenu".getBytes());
        when(fixityCheckResultRepository.findByDocumentId(any())).thenReturn(Optional.empty());
        when(preuveIntegriteService.authentifierEmpreinte(any())).thenReturn(
            new PreuveIntegriteService.Reference(PreuveIntegriteService.EtatReference.AUTHENTIQUE, List.of()));
    }

    @Test
    void etape1_une_empreinte_enregistree_alteree_ne_bloque_pas_l_etape_2_et_le_verdict_vient_de_l_arbitre()
    {
        when(preuveIntegriteService.authentifierEmpreinte(any())).thenReturn(new PreuveIntegriteService.Reference(
            PreuveIntegriteService.EtatReference.ALTEREE, List.of("la signature du hash ne correspond pas")));
        verdict(Verdict.PREUVE_ALTEREE, "Fichier conforme mais preuves en base altérées");

        service.verifyDocumentsByIds(List.of(document.getId()));

        // le fichier est quand même relu et jugé : l'étape 1 signale, elle ne remplace pas le verdict
        verify(storageService).download(anyString());
        verify(preuveIntegriteService).evaluer(any(), anyString());
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
    }

    private void verdict(Verdict v, String raison)
    {
        when(preuveIntegriteService.evaluer(any(), anyString())).thenReturn(new Constat(v, raison, false));
    }

    @Test
    void ok_aucuneAlerteEtLeDocumentResteActif()
    {
        verdict(Verdict.OK, null);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(alerteIntegriteService, never()).documentPreuveAlteree(any(), anyString());
        verify(notificationService, never()).notifier(any(), any(), anyString());
    }

    @Test
    void cleDeChiffrementDifferente_neCorrompPasLesDocuments_etSuspendLeControle()
    {
        org.mockito.Mockito.doThrow(new made.archive.cryptographie.exception.CleChiffrementException("clé différente"))
            .when(controleCle).exigerCleValide();

        assertThatThrownBy(() -> service.verifyDocumentsByIds(List.of(document.getId())))
            .isInstanceOf(made.archive.cryptographie.exception.CleChiffrementException.class);

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(alerteIntegriteService).cleChiffrementAnormale("clé différente");
        verify(storageService, never()).download(anyString());
        verify(meilisearchService, never()).deleteDocument(anyString());
        verify(notificationService, never()).notifier(any(), any(), anyString());
    }

    @Test
    void echecDeDechiffrementCauseParLaCle_neMarquePasCorrompu()
    {
        when(documentEncryptionService.decrypt(any()))
            .thenThrow(new made.archive.cryptographie.exception.CleChiffrementException("clé différente"));

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(alerteIntegriteService).cleChiffrementAnormale("clé différente");
        verify(meilisearchService, never()).deleteDocument(anyString());
    }

    @Test
    void echecDeDechiffrementAvecCleValide_resteUneVraieCorruption()
    {
        when(documentEncryptionService.decrypt(any())).thenThrow(new made.archive.commun.exception.BusinessException("tag GCM invalide"));

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.CORRUPTED);
    }

    @Test
    void fichierAltere_marqueCorrompuEtRetireDeLIndex()
    {
        verdict(Verdict.FICHIER_ALTERE, "fichier non conforme");

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.CORRUPTED);
        verify(meilisearchService).deleteDocument(document.getId().toString());
        verify(alerteIntegriteService, never()).documentPreuveAlteree(any(), anyString());
    }

    @Test
    void preuveAlteree_neCorrompPasLeDocument_etAlerteSeulementLAdministration()
    {
        verdict(Verdict.PREUVE_ALTEREE, "empreinte en base falsifiée");

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);          // pas de faux "corrompu"
        verify(meilisearchService, never()).deleteDocument(anyString());            // reste trouvable
        verify(alerteIntegriteService).documentPreuveAlteree(document, "empreinte en base falsifiée");
        verify(notificationService, never()).notifier(any(), any(), anyString());   // pas d'alerte aux utilisateurs
    }

    @Test
    void preuveAlteree_laMemeAnomalieNEstSignaleeQuUneFois()
    {
        verdict(Verdict.PREUVE_ALTEREE, "empreinte en base falsifiée");
        FixityCheckResult deja = new FixityCheckResult();
        deja.setResult(CheckResult.PREUVE_ALTEREE);
        deja.setRaison("empreinte en base falsifiée");
        when(fixityCheckResultRepository.findByDocumentId(any())).thenReturn(Optional.of(deja));

        service.verifyDocumentsByIds(List.of(document.getId()));

        verify(alerteIntegriteService, never()).documentPreuveAlteree(any(), anyString());
        assertThat(deja.getResult()).isEqualTo(CheckResult.PREUVE_ALTEREE);

        // une anomalie DIFFÉRENTE est de nouveau signalée
        verdict(Verdict.PREUVE_ALTEREE, "signature invalide");
        service.verifyDocumentsByIds(List.of(document.getId()));
        verify(alerteIntegriteService, times(1)).documentPreuveAlteree(document, "signature invalide");
    }

    // ── Fichier absent du stockage / stockage en panne ───────────────────────────────────────────────────────

    private Document autreDocument(String cle)
    {
        Document d = new Document();
        d.setId(UUID.randomUUID());
        d.setTitre("Doc " + cle);
        d.setStatus(DocumentStatus.ACTIVE);
        d.setStorageKey(cle);
        return d;
    }

    @Test
    void fichierAbsentConfirme_marqueIntrouvablePasCorrompu_notifieEtRetireDeLIndex()
    {
        when(storageService.presence("pdfa/x.pdf")).thenReturn(StorageService.Presence.ABSENT);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.MISSING);
        verify(notificationService).notifier(any(), eq(NotificationType.DOCUMENT_INTROUVABLE), anyString());
        verify(notificationService, never()).notifier(any(), eq(NotificationType.DOCUMENT_CORROMPU), anyString());
        verify(storageService, never()).download(anyString());
        verify(meilisearchService).deleteDocument(document.getId().toString());
        verify(storageService, times(2)).presence("pdfa/x.pdf");      // constat, puis confirmation
    }

    @Test
    void absenceNonConfirmee_fichierReapparu_estControleNormalement()
    {
        when(storageService.presence("pdfa/x.pdf"))
            .thenReturn(StorageService.Presence.ABSENT, StorageService.Presence.PRESENT);
        verdict(Verdict.OK, null);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(storageService).download("pdfa/x.pdf");
        verify(meilisearchService, never()).deleteDocument(anyString());
    }

    @Test
    void stockageInjoignable_neMarquePersonne_etAlerteLAdministration()
    {
        when(storageService.presence(anyString())).thenReturn(StorageService.Presence.INDISPONIBLE);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(alerteIntegriteService).stockageAnormal(anyString());
        verify(storageService, never()).download(anyString());
        verify(meilisearchService, never()).deleteDocument(anyString());
        verify(notificationService, never()).notifier(any(), any(), anyString());
    }

    @Test
    void stockageInjoignable_interromptLeLotSansAttendreChaqueDocument()
    {
        Document deuxieme = autreDocument("pdfa/y.pdf");
        when(documentRepository.findAllById(any())).thenReturn(List.of(document, deuxieme));
        when(storageService.presence(anyString())).thenReturn(StorageService.Presence.INDISPONIBLE);

        service.verifyDocumentsByIds(List.of(document.getId(), deuxieme.getId()));

        verify(storageService, times(1)).presence(anyString());        // le second document n'est même pas sondé
        verify(alerteIntegriteService, times(1)).stockageAnormal(anyString());
        assertThat(deuxieme.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
    }

    @Test
    void stockageTombeEntreLesDeuxConstats_annuleLaConfirmation()
    {
        when(storageService.presence("pdfa/x.pdf"))
            .thenReturn(StorageService.Presence.ABSENT, StorageService.Presence.INDISPONIBLE);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(alerteIntegriteService).stockageAnormal(anyString());
    }

    @Test
    void absencesEnMasse_coupeCircuit_aucunDocumentMarque()
    {
        service.seuilAbsencesLot = 3;
        List<Document> docs = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) docs.add(autreDocument("pdfa/" + i + ".pdf"));
        when(documentRepository.findAllById(any())).thenReturn(docs);
        when(storageService.presence(anyString())).thenReturn(StorageService.Presence.ABSENT);

        service.verifyDocumentsByIds(docs.stream().map(Document::getId).toList());

        docs.forEach(d -> assertThat(d.getStatus()).isEqualTo(DocumentStatus.ACTIVE));
        verify(alerteIntegriteService).stockageAnormal(org.mockito.ArgumentMatchers.contains("3 fichiers"));
        verify(meilisearchService, never()).deleteDocument(anyString());
        verify(notificationService, never()).notifier(any(), any(), anyString());
    }

    @Test
    void absencesEnNombreSousLeSeuil_sontToutesMarquees()
    {
        service.seuilAbsencesLot = 3;
        Document deuxieme = autreDocument("pdfa/y.pdf");
        when(documentRepository.findAllById(any())).thenReturn(List.of(document, deuxieme));
        when(storageService.presence(anyString())).thenReturn(StorageService.Presence.ABSENT);

        service.verifyDocumentsByIds(List.of(document.getId(), deuxieme.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.MISSING);
        assertThat(deuxieme.getStatus()).isEqualTo(DocumentStatus.MISSING);
        verify(alerteIntegriteService, never()).stockageAnormal(anyString());
    }

    @Test
    void documentIntrouvable_toujoursAbsent_resteIntrouvableSansNouvelleNotification()
    {
        document.setStatus(DocumentStatus.MISSING);
        when(storageService.presence("pdfa/x.pdf")).thenReturn(StorageService.Presence.ABSENT);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.MISSING);
        verify(notificationService, never()).notifier(any(), any(), anyString());
    }

    @Test
    void documentIntrouvable_fichierRetrouveIntact_redevientActifEtEstReindexe()
    {
        document.setStatus(DocumentStatus.MISSING);
        verdict(Verdict.OK, null);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
        verify(meilisearchService).indexDocument(eq(document), any(), any());
        verify(notificationService).notifier(any(), eq(NotificationType.DOCUMENT_RETROUVE), anyString());
    }

    @Test
    void documentIntrouvable_fichierRetrouveAltere_devientCorrompu()
    {
        document.setStatus(DocumentStatus.MISSING);
        verdict(Verdict.FICHIER_ALTERE, "empreinte différente");

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.CORRUPTED);
        verify(meilisearchService, never()).indexDocument(any(), any(), any());
    }

    @Test
    void documentCorrompu_nEstJamaisRevalide()
    {
        document.setStatus(DocumentStatus.CORRUPTED);
        verdict(Verdict.OK, null);

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.CORRUPTED);
        verify(storageService, never()).download(anyString());
    }

    @Test
    void documentCorrompu_sesAttestationsActivesSontPurgees()
    {
        verdict(Verdict.FICHIER_ALTERE, "fichier non conforme");

        service.verifyDocumentsByIds(List.of(document.getId()));

        verify(documentService).purgerAttestationSiExiste(eq(document), anyString());
    }

    @Test
    void documentIntegre_sesAttestationsNeSontPasTouchees()
    {
        verdict(Verdict.OK, null);

        service.verifyDocumentsByIds(List.of(document.getId()));

        verify(documentService, never()).purgerAttestationSiExiste(any(), anyString());
    }

    @Test
    void echecDeLaPurgeDesAttestations_n_empecheJamaisLEnregistrementDeLaCorruption()
    {
        verdict(Verdict.FICHIER_ALTERE, "fichier non conforme");
        org.mockito.Mockito.doThrow(new RuntimeException("base indisponible"))
            .when(documentService).purgerAttestationSiExiste(any(), anyString());

        service.verifyDocumentsByIds(List.of(document.getId()));

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.CORRUPTED);
    }

    @Test
    void fichierAbsentConfirme_purgeAussiLesAttestations()
    {
        when(storageService.presence("pdfa/x.pdf")).thenReturn(StorageService.Presence.ABSENT);

        service.verifyDocumentsByIds(List.of(document.getId()));

        verify(documentService).purgerAttestationSiExiste(eq(document), anyString());
    }
}
