package made.archive.integrite.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.core.userdetails.UserDetails;

import made.archive.commun.config.AppProperties;
import made.archive.integrite.dto.RapportVerificationDto;
import made.archive.integrite.entite.Attestation;
import made.archive.document.entite.Document;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.integrite.repository.AttestationRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.audit.service.AuditLogService;

import made.archive.document.service.DocumentService;
/** Une attestation n'est émise qu'après une vraie vérification d'intégrité du document, dont le résultat est conservé. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AttestationServiceTest
{
    @Mock AttestationRepository attestationRepository;
    @Mock UserRepository userRepository;
    @Mock DocumentService documentService;
    @Mock AttestationPdfService attestationPdfService;
    @Mock AuditLogService auditLogService;
    @Mock AppProperties appProperties;
    @Mock VerificationDocumentService verificationDocumentService;
    @Mock UserDetails userDetails;
    @InjectMocks AttestationService service;

    private final UUID documentId = UUID.randomUUID();
    private Document doc;

    private Document document()
    {
        return doc;
    }

    @BeforeEach
    void init()
    {
        doc = new Document();
        doc.setId(documentId);
        doc.setTitre("Bulletin");
        User user = new User();
        user.setEmail("archiviste@esp.sn");
        when(userDetails.getUsername()).thenReturn("archiviste@esp.sn");
        when(userRepository.findByEmail("archiviste@esp.sn")).thenReturn(Optional.of(user));
        when(documentService.resolveDocumentPourAttestation(documentId, userDetails)).thenReturn(doc);
        when(appProperties.getAppDomain()).thenReturn("madearchive.sn");
    }

    private void verdict(String verdict, boolean degrade)
    {
        when(verificationDocumentService.verifier(eq(documentId), eq(userDetails), eq(false))).thenReturn(
            RapportVerificationDto.builder().verdict(verdict).degrade(degrade).conclusion("détail interne").build());
    }

    @Test
    void document_conforme_attestation_emise_avec_la_date_et_le_resultat_de_la_verification()
    {
        verdict(RapportVerificationDto.CONFORME, false);

        service.genererNouvelle(documentId, userDetails);

        ArgumentCaptor<Attestation> saisie = ArgumentCaptor.forClass(Attestation.class);
        verify(attestationRepository).save(saisie.capture());
        assertThat(saisie.getValue().getVerifieLe()).isNotNull();
        assertThat(saisie.getValue().getVerdictVerification()).isEqualTo("CONFORME");
    }

    @Test
    void verification_degradee_attestation_emise_mais_marquee_degradee()
    {
        verdict(RapportVerificationDto.CONFORME, true);

        service.genererNouvelle(documentId, userDetails);

        ArgumentCaptor<Attestation> saisie = ArgumentCaptor.forClass(Attestation.class);
        verify(attestationRepository).save(saisie.capture());
        assertThat(saisie.getValue().getVerdictVerification()).isEqualTo("DEGRADE");
    }

    @Test
    void fichier_altere_aucune_attestation_et_aucun_detail_donne_a_l_utilisateur()
    {
        verdict(RapportVerificationDto.FICHIER_ALTERE, false);

        assertThatThrownBy(() -> service.genererNouvelle(documentId, userDetails))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("n'est pas confirmée")
            .hasMessageNotContaining("détail interne");
        verify(attestationRepository, never()).save(any());
        verify(auditLogService, never()).log(any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void preuves_alterees_aucune_attestation()
    {
        verdict(RapportVerificationDto.PREUVES_ALTEREES, false);

        assertThatThrownBy(() -> service.genererNouvelle(documentId, userDetails))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("n'est pas confirmée");
        verify(attestationRepository, never()).save(any());
    }

    @Test
    void stockage_ou_cle_indisponible_aucune_attestation_et_message_de_nouvel_essai()
    {
        verdict(RapportVerificationDto.NON_VERIFIABLE, false);

        assertThatThrownBy(() -> service.genererNouvelle(documentId, userDetails))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Réessayez plus tard");
        verify(attestationRepository, never()).save(any());
    }

    @Test
    void document_corrompu_aucune_attestation_et_aucune_verification_inutile()
    {
        document().setStatus(made.archive.document.entite.DocumentStatus.CORRUPTED);

        assertThatThrownBy(() -> service.genererNouvelle(documentId, userDetails))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("n'est plus confirmée");
        verify(verificationDocumentService, never()).verifier(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(attestationRepository, never()).save(any());
    }

    @Test
    void attestation_deja_emise_refusee_si_le_document_est_devenu_corrompu()
    {
        Attestation attestation = new Attestation();
        attestation.setToken("jeton");
        attestation.setDocument(document());
        attestation.setExpireLe(java.time.LocalDateTime.now().plusDays(1));
        when(attestationRepository.findByToken("jeton")).thenReturn(Optional.of(attestation));

        document().setStatus(made.archive.document.entite.DocumentStatus.CORRUPTED);

        assertThatThrownBy(() -> service.genererPdfPourToken("jeton"))
            .isInstanceOf(BusinessException.class).hasMessageContaining("n'est plus confirmée");
        assertThatThrownBy(() -> service.resolveDocumentPourToken("jeton"))
            .isInstanceOf(BusinessException.class).hasMessageContaining("n'est plus confirmée");
        verify(attestationPdfService, never()).genererPdf(any());
    }
}
