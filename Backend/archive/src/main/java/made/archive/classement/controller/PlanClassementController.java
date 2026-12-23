package made.archive.classement.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.classement.dto.PlanClassementArbreRequestDto;
import made.archive.classement.dto.PlanClassementNoeudRequestDto;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.utilisateur.security.UserDetailsImpl;
import made.archive.classement.service.PlanClassementService;

/**
 * Plan de classement de l'UO de l'archiviste — lecture ET écriture réservées à
 * ROLE_ARCHIVISTE (sous /api/archiviste, pas /api/admin_uo : cette seconde règle d'URL
 * exige ROLE_ADMIN_UO avant même d'atteindre @Secured, voir
 * PhysicalLocationArchivisteController). L'autorité réelle (archiviste de CETTE UO)
 * est vérifiée dans PlanClassementService.
 */
@Slf4j
@RestController
@RequestMapping("/api/archiviste/plan-classement")
@RequiredArgsConstructor
public class PlanClassementController
{
    private final PlanClassementService service;

    @Secured("ROLE_ARCHIVISTE")
    @GetMapping("/uo/{uoId}")
    public ResponseEntity<?> getArbre(@PathVariable Long uoId, @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.getArbre(uoId, principal.getUser()));
    }

    @Secured("ROLE_ARCHIVISTE")
    @PostMapping
    public ResponseEntity<?> creer(@RequestBody PlanClassementNoeudRequestDto dto,
                                   @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.creer(dto, principal.getUser()));
    }

    /** Crée une activité avec toute sa descendance (organigramme de création). */
    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/arborescence")
    public ResponseEntity<?> creerArborescence(@RequestBody PlanClassementArbreRequestDto dto,
                                               @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.creerArborescence(dto, principal.getUser()));
    }

    /** Met à jour une activité et sa descendance (libellés, nouvelles sous-activités). */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/arborescence")
    public ResponseEntity<?> mettreAJourArborescence(@PathVariable Long id,
                                                     @RequestBody PlanClassementArbreRequestDto.Noeud node,
                                                     @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.mettreAJourArborescence(id, node, principal.getUser()));
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}")
    public ResponseEntity<?> modifier(@PathVariable Long id, @RequestBody PlanClassementNoeudRequestDto dto,
                                      @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.modifier(id, dto, principal.getUser()));
    }

    /** parentId absent = déplacer à la racine. */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/deplacer")
    public ResponseEntity<?> deplacer(@PathVariable Long id, @RequestParam(required = false) Long parentId,
                                      @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> service.deplacer(id, parentId, principal.getUser()));
    }

    @Secured("ROLE_ARCHIVISTE")
    @DeleteMapping("/{id}")
    public ResponseEntity<?> supprimer(@PathVariable Long id, @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> { service.supprimer(id, principal.getUser()); return java.util.Map.of("success", true); });
    }

    /** noeudId absent = détacher le type de toute activité. Modifiable même si le type a des documents. */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/types/{typeId}")
    public ResponseEntity<?> rattacherType(@PathVariable Long typeId, @RequestParam(required = false) Long noeudId,
                                           @AuthenticationPrincipal UserDetailsImpl principal)
    {
        return executer(() -> {
            service.rattacherType(typeId, noeudId, principal.getUser());
            return java.util.Map.of("success", true);
        });
    }

    private ResponseEntity<?> executer(java.util.function.Supplier<Object> action)
    {
        try
        {
            return ResponseEntity.ok(action.get());
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(java.util.Map.of("message", e.getMessage()));
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage()));
        }
        catch (Exception e)
        {
            log.error("[PlanClassement] Erreur inattendue : {}", e.getMessage(), e);
            return ResponseEntity.status(500).body(java.util.Map.of("message",
                "Erreur interne lors du traitement du plan de classement — réessayez ou contactez un administrateur"));
        }
    }
}
