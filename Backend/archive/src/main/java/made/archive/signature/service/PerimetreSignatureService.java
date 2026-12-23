package made.archive.signature.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import made.archive.organisation.dto.UOParentIdPair;
import made.archive.organisation.entite.MembreUniteOrganisationnelle;
import made.archive.organisation.repository.MembreUORepository;
import made.archive.organisation.service.UOTreeCacheService;
import made.archive.signature.entite.SuppleanceSignature;
import made.archive.signature.repository.SuppleanceSignatureRepository;
import made.archive.utilisateur.entite.Role_Name;
import made.archive.utilisateur.entite.User;

/**
 * Qui peut signer quoi — SEUL endroit où cette règle est écrite.
 *
 * Un document est signé par le responsable de son unité ou par son suppléant du moment. Personne ne signe ce qu'il a déposé
 * lui-même. S'il ne reste alors personne dans l'unité, on remonte à l'unité parente la plus proche qui a quelqu'un.
 */
@Service
@RequiredArgsConstructor
public class PerimetreSignatureService
{
    private final MembreUORepository membres;
    private final UOTreeCacheService arbre;
    private final SuppleanceSignatureRepository suppleances;

    /** Personne habilitée à signer ; titulaire = le responsable qu'elle remplace, null si elle est elle-même responsable. */
    public record Signataire(User personne, User titulaire, String unite)
    {
        public String fonction()
        {
            return titulaire == null
                ? "Responsable de l'unité " + unite
                : "Suppléant de " + titulaire.getPrenom() + " " + titulaire.getNom() + ", responsable de l'unité " + unite;
        }
    }

    /** Photographie des responsables, suppléants et unités : une seule lecture pour examiner des centaines de documents. */
    public static final class Perimetre
    {
        private final Map<Long, Long> parents = new HashMap<>();
        private final Map<Long, List<Signataire>> parUnite = new HashMap<>();
        private final Map<String, List<Signataire>> memo = new HashMap<>();

        public List<Signataire> signataires(Long uoId, UUID deposantId)
        {
            return memo.computeIfAbsent(uoId + "/" + deposantId, cle ->
            {
                Long unite = uoId;
                // Garde-fou de profondeur : une boucle dans l'arbre ne doit pas bloquer l'application.
                for (int i = 0; unite != null && i < 100; i++)
                {
                    List<Signataire> trouves = parUnite.getOrDefault(unite, List.of()).stream()
                        .filter(s -> !s.personne().getId().equals(deposantId))
                        .toList();
                    if (!trouves.isEmpty())
                    {
                        return trouves;
                    }
                    unite = parents.get(unite);
                }
                return List.of();
            });
        }

        public Optional<Signataire> signataire(Long uoId, UUID deposantId, UUID utilisateurId)
        {
            return signataires(uoId, deposantId).stream().filter(s -> s.personne().getId().equals(utilisateurId)).findFirst();
        }

        /** Unités dont cette personne pourrait avoir des documents à signer (les siennes et leurs sous-unités). Vide : elle n'est pas signataire. */
        public Set<Long> unitesPossibles(UUID utilisateurId)
        {
            Set<Long> siennes = new HashSet<>();
            parUnite.forEach((uoId, liste) ->
            {
                if (liste.stream().anyMatch(s -> s.personne().getId().equals(utilisateurId)))
                {
                    siennes.add(uoId);
                }
            });
            Set<Long> resultat = new HashSet<>(siennes);
            if (!siennes.isEmpty())
            {
                parents.keySet().stream().filter(uoId -> descendDe(uoId, siennes)).forEach(resultat::add);
            }
            return resultat;
        }

        private boolean descendDe(Long uoId, Collection<Long> ancetres)
        {
            Long unite = uoId;
            for (int i = 0; unite != null && i < 100; i++)
            {
                if (ancetres.contains(unite))
                {
                    return true;
                }
                unite = parents.get(unite);
            }
            return false;
        }
    }

    @Transactional(readOnly = true)
    public Perimetre charger()
    {
        Perimetre p = new Perimetre();
        for (UOParentIdPair liaison : arbre.chargerLiaisons())
        {
            p.parents.put(liaison.id(), liaison.parentId());
        }
        Map<UUID, List<SuppleanceSignature>> parTitulaire = new HashMap<>();
        for (SuppleanceSignature s : suppleances.findEnVigueur(LocalDate.now()))
        {
            parTitulaire.computeIfAbsent(s.getTitulaire().getId(), cle -> new ArrayList<>()).add(s);
        }
        Map<Long, Map<UUID, Signataire>> parUnite = new HashMap<>();
        for (MembreUniteOrganisationnelle m : membres.findActifsParRole(Role_Name.RESPONSABLE_UO))
        {
            Long uoId = m.getUniteOrganisationnelle().getId();
            String unite = m.getUniteOrganisationnelle().getNom();
            Map<UUID, Signataire> liste = parUnite.computeIfAbsent(uoId, cle -> new LinkedHashMap<>());
            // Un responsable de l'unité qui est aussi suppléant d'un collègue y signe en son propre nom.
            liste.put(m.getUser().getId(), new Signataire(m.getUser(), null, unite));
            for (SuppleanceSignature s : parTitulaire.getOrDefault(m.getUser().getId(), List.of()))
            {
                liste.putIfAbsent(s.getSuppleant().getId(), new Signataire(s.getSuppleant(), m.getUser(), unite));
            }
        }
        parUnite.forEach((uoId, liste) -> p.parUnite.put(uoId, List.copyOf(liste.values())));
        return p;
    }
}
