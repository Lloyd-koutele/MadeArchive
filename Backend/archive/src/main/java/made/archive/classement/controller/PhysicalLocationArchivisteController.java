package made.archive.classement.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.extern.slf4j.Slf4j;
import made.archive.classement.dto.PhysicalLocationArborescenceRequestDto;
import made.archive.classement.dto.PhysicalLocationCreateDto;
import made.archive.classement.dto.PhysicalLocationTreeNodeDto;
import made.archive.classement.dto.PhysicalLocationUpdateDto;
import made.archive.commun.exception.AccessDeniedException;
import made.archive.commun.exception.BusinessException;
import made.archive.utilisateur.security.UserDetailsImpl;
import made.archive.classement.service.PhysicalLocationService;

/**
 * Gestion (écriture) COMPLÈTE de l'arbre de localisation physique PAR
 * L'ARCHIVISTE — créer, modifier, déplacer, convertir, désactiver/réactiver,
 * supprimer. Revu le 09/2026 : géré par ADMIN/ADMIN_UO à l'origine, puis
 * seule la création leur avait été retirée dans un premier temps, avant ce
 * passage complet — ADMIN/ADMIN_UO n'ont plus AUCUN droit d'écriture ici,
 * uniquement la lecture (voir PhysicalLocationLectureController). Même
 * modèle que les Dossiers (voir DossierController, sous /api/archiviste/dossiers).
 *
 * Contrôleur séparé de tout ce qui vit sous /api/admin_uo/**, obligatoire :
 * la règle d'autorisation d'URL de SecurityConfig
 * (.requestMatchers("/api/admin_uo/**").hasRole("ADMIN_UO")) s'évalue AVANT
 * même d'atteindre un @Secured de méthode, et ROLE_ARCHIVISTE n'implique pas
 * ROLE_ADMIN_UO dans la hiérarchie (voir SecurityConfig.roleHierarchy) — un
 * @Secured("ROLE_ARCHIVISTE") sous /api/admin_uo/** resterait du code mort, un
 * ARCHIVISTE étant déjà rejeté avant.
 *
 * Chaque méthode de service (PhysicalLocationService.creer/modifier/deplacer/...)
 * vérifie déjà, en interne, qu'un ARCHIVISTE n'agit que dans SA PROPRE UO (voir
 * PhysicalLocationService.estArchivisteDeUO) ; ce contrôleur n'ajoute aucune
 * logique d'autorisation propre, seulement le bon rôle/préfixe d'URL.
 *
 * Base : /api/archiviste/physical-locations
 */
@Slf4j
@RestController
@RequestMapping("/api/archiviste/physical-locations")
public class PhysicalLocationArchivisteController
{
    private final PhysicalLocationService service;

    public PhysicalLocationArchivisteController(PhysicalLocationService service)
    {
        this.service = service;
    }

    @Secured("ROLE_ARCHIVISTE")
    @PostMapping
    public ResponseEntity<?> creer(@RequestBody PhysicalLocationCreateDto dto,
                                    @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.creer(dto, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PostMapping("/arborescence")
    public ResponseEntity<?> creerArborescence(@RequestBody PhysicalLocationArborescenceRequestDto dto,
                                                @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.creerArborescence(dto, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}")
    public ResponseEntity<?> modifier(@PathVariable UUID id,
                                       @RequestBody PhysicalLocationUpdateDto dto,
                                       @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.modifier(id, dto, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/arborescence")
    public ResponseEntity<?> mettreAJourArborescence(@PathVariable UUID id,
                                                       @RequestBody PhysicalLocationTreeNodeDto dto,
                                                       @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.mettreAJourArborescence(id, dto, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/deplacer")
    public ResponseEntity<?> deplacer(@PathVariable UUID id,
                                       @RequestParam(required = false) UUID nouveauParentId,
                                       @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.deplacer(id, nouveauParentId, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/type-stockage")
    public ResponseEntity<?> changerTypeStockage(@PathVariable UUID id,
                                                  @RequestParam boolean storagePoint,
                                                  @RequestParam(required = false) Integer capaciteMax,   // obligatoire pour devenir point de stockage
                                                  @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.changerTypeStockage(id, storagePoint, capaciteMax, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    /** capaciteMax obligatoire (entier d'au moins 1) : pas d'emplacement illimité — voir PhysicalLocationService.definirCapacite. */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/capacite")
    public ResponseEntity<?> definirCapacite(@PathVariable UUID id,
                                              @RequestParam(required = false) Integer capaciteMax,   // refus explicite du service si absent
                                              @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.definirCapacite(id, capaciteMax, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    /** Voir PhysicalLocationService.definirContrainte. */
    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/contrainte")
    public ResponseEntity<?> definirContrainte(@PathVariable UUID id,
                                                @RequestParam String modeContrainte,
                                                @RequestParam(required = false) Long typeDocumentId,
                                                @RequestParam(required = false) Long dossierId,
                                                @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(
                service.definirContrainte(id, modeContrainte, typeDocumentId, dossierId, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/desactiver")
    public ResponseEntity<?> desactiver(@PathVariable UUID id,
                                         @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.desactiver(id, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @PutMapping("/{id}/reactiver")
    public ResponseEntity<?> reactiver(@PathVariable UUID id,
                                        @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            return ResponseEntity.ok(service.reactiver(id, principal.getUser()));
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    @Secured("ROLE_ARCHIVISTE")
    @DeleteMapping("/{id}")
    public ResponseEntity<?> supprimer(@PathVariable UUID id,
                                        @AuthenticationPrincipal UserDetailsImpl principal)
    {
        try
        {
            service.supprimer(id, principal.getUser());
            return ResponseEntity.noContent().build();
        }
        catch (AccessDeniedException e)
        {
            return ResponseEntity.status(403).body(e.getMessage());
        }
        catch (BusinessException e)
        {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
        catch (Exception e)
        {
            return erreurInattendue(e);
        }
    }

    /** Filet de sécurité : toute erreur imprévue est journalisée et renvoyée proprement (500 + message), jamais propagée
     *  telle quelle à l'utilisateur ni laissée faire échouer la requête sans réponse exploitable. */
    private ResponseEntity<?> erreurInattendue(Exception e)
    {
        log.error("[Emplacements] Erreur inattendue : {}", e.getMessage(), e);
        return ResponseEntity.status(500).body("Erreur interne lors du traitement de l'emplacement — réessayez ou contactez un administrateur");
    }
}
