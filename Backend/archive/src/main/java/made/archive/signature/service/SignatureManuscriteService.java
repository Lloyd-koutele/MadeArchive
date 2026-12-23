package made.archive.signature.service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import made.archive.audit.entite.AuditAction;
import made.archive.audit.entite.AuditCible;
import made.archive.audit.service.AuditLogService;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.signature.entite.SignatureManuscrite;
import made.archive.signature.repository.SignatureManuscriteRepository;
import made.archive.signature.service.ImageSignatureService.ImageSignature;
import made.archive.utilisateur.entite.User;

/**
 * Image de la signature de chacun : chiffrée, et lisible par son seul propriétaire (aucune méthode ne la donne à un autre).
 * La changer ne touche pas les documents déjà signés : l'image y est incorporée.
 */
@Service
@RequiredArgsConstructor
public class SignatureManuscriteService
{
    private final SignatureManuscriteRepository images;
    private final ImageSignatureService nettoyage;
    private final DocumentEncryptionService chiffrement;
    private final AuditLogService audit;

    @Transactional(readOnly = true)
    public Optional<byte[]> image(UUID utilisateurId)
    {
        return images.findById(utilisateurId).map(i -> chiffrement.decrypt(i.getImageChiffree()));
    }

    @Transactional(readOnly = true)
    public boolean existe(UUID utilisateurId)
    {
        return images.existsById(utilisateurId);
    }

    @Transactional
    public ImageSignature enregistrer(User utilisateur, byte[] fichier, int intensite)
    {
        ImageSignature image = nettoyage.nettoyer(fichier, intensite);
        SignatureManuscrite ligne = images.findById(utilisateur.getId()).orElseGet(SignatureManuscrite::new);
        ligne.setUtilisateurId(utilisateur.getId());
        ligne.setImageChiffree(chiffrement.encrypt(image.png()));
        ligne.setModifieeLe(Instant.now());
        images.save(ligne);
        journaliser(utilisateur, "Signature manuscrite enregistrée par " + utilisateur.getEmail());
        return image;
    }

    @Transactional
    public void supprimer(User utilisateur)
    {
        if (images.existsById(utilisateur.getId()))
        {
            images.deleteById(utilisateur.getId());
            journaliser(utilisateur, "Signature manuscrite supprimée par " + utilisateur.getEmail());
        }
    }

    private void journaliser(User utilisateur, String description)
    {
        audit.log(utilisateur, AuditAction.SIGNATURE_MANUSCRITE_MODIFIEE, AuditCible.UTILISATEUR,
            utilisateur.getId().toString(), null, description, true);
    }
}
