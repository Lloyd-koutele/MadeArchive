package made.archive.signature.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.notification.entite.NotificationType;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.signature.entite.DemandeSignature;
import made.archive.signature.repository.DemandeSignatureRepository;
import made.archive.signature.service.PerimetreSignatureService.Perimetre;
import made.archive.signature.service.PerimetreSignatureService.Signataire;
import made.archive.utilisateur.entite.User;

/**
 * Un document à signature obligatoire reste masqué tant qu'il n'est pas signé : un oubli bloque toute l'unité. Au bout de
 * cinq jours, le responsable et son suppléant sont relancés ; au bout de dix, l'administrateur de l'unité l'est aussi.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RelanceSignatureService
{
    private final DemandeSignatureRepository demandes;
    private final PerimetreSignatureService perimetres;
    private final UniteOrganisationnelleService unites;
    private final DemandeSignatureService demandeService;

    @Scheduled(cron = "0 0 8 * * *")
    public void relancerChaqueJour()
    {
        try
        {
            relancer();
        }
        catch (RuntimeException e)
        {
            log.error("[Signature] Relances impossibles : {}", e.getMessage(), e);
        }
    }

    /** @return le nombre de documents relancés */
    @Transactional
    public int relancer()
    {
        Instant maintenant = Instant.now();
        LocalDate jour = LocalDate.now();
        List<DemandeSignature> retards = demandes.findEnRetard(maintenant.minus(Duration.ofDays(DemandeSignatureService.JOURS_RETARD)))
            .stream()
            .filter(d -> d.getDerniereRelanceLe() == null
                || !d.getDerniereRelanceLe().isAfter(jour.minusDays(DemandeSignatureService.JOURS_RETARD)))
            .toList();
        if (retards.isEmpty())
        {
            return 0;
        }
        Perimetre perimetre = perimetres.charger();
        Map<UUID, User> personnes = new HashMap<>();
        Map<UUID, Integer> parSignataire = new HashMap<>();
        Map<UUID, Integer> parAdministrateur = new HashMap<>();
        Instant limiteAdministrateur = maintenant.minus(Duration.ofDays(2L * DemandeSignatureService.JOURS_RETARD));
        for (DemandeSignature d : retards)
        {
            Long uoId = d.getUniteOrganisationnelle().getId();
            List<User> signataires = perimetre.signataires(uoId, d.getDeposant().getId()).stream().map(Signataire::personne).toList();
            compter(signataires, personnes, parSignataire);
            if (signataires.isEmpty() || d.getSoumiseLe().isBefore(limiteAdministrateur))
            {
                compter(unites.getAdminUOAvecAutoriteSur(uoId), personnes, parAdministrateur);
            }
        }
        parSignataire.forEach((id, n) -> demandeService.notifier(List.of(personnes.get(id)), NotificationType.SIGNATURE_RELANCE,
            n + " document(s) attendent votre signature depuis plus de " + DemandeSignatureService.JOURS_RETARD + " jours. Ils restent masqués."));
        parAdministrateur.forEach((id, n) -> demandeService.notifier(List.of(personnes.get(id)), NotificationType.SIGNATURE_RELANCE,
            n + " document(s) de votre périmètre restent masqués faute de signature. Relancez le responsable ou désignez un suppléant."));
        demandes.marquerRelancees(retards.stream().map(DemandeSignature::getId).toList(), jour);
        log.info("[Signature] {} document(s) en retard relancé(s)", retards.size());
        return retards.size();
    }

    private static void compter(List<User> destinataires, Map<UUID, User> personnes, Map<UUID, Integer> compte)
    {
        for (User u : destinataires)
        {
            personnes.put(u.getId(), u);
            compte.merge(u.getId(), 1, Integer::sum);
        }
    }
}
