package made.archive.signature.service;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.UUID;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.commun.exception.BusinessException;
import made.archive.cryptographie.service.DocumentEncryptionService;
import made.archive.integrite.service.HashService;
import made.archive.stockage.service.StorageService;

/** Fichiers déposés mais pas encore archivés : chiffrés comme les archives, sous un préfixe à part. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ZoneAttenteService
{
    private final StorageService stockage;
    private final DocumentEncryptionService chiffrement;
    private final HashService empreintes;

    /** Dépose et relit : on n'enregistre jamais une demande qui pointe vers un fichier absent ou abîmé. */
    public String deposer(byte[] pdfA)
    {
        String cle = "attente/" + LocalDate.now() + "/" + UUID.randomUUID() + ".pdf";
        byte[] chiffre = chiffrement.encrypt(pdfA);
        stockage.uploadBytes(chiffre, cle, "application/octet-stream");
        try
        {
            stockage.verifierDepot(cle, chiffre);
        }
        catch (RuntimeException e)
        {
            supprimer(cle);
            throw new BusinessException("Le fichier n'a pas pu être vérifié dans le stockage : rien n'a été enregistré. Réessayez.", e);
        }
        return cle;
    }

    /** @throws BusinessException si le fichier est illisible ou n'est plus celui qui a été déposé */
    public byte[] lire(String cle, String empreinteAttendue)
    {
        byte[] pdf;
        try (InputStream flux = stockage.download(cle))
        {
            pdf = chiffrement.decrypt(flux.readAllBytes());
        }
        catch (IOException | RuntimeException e)
        {
            throw new BusinessException("Le fichier en attente ne peut pas être lu dans le stockage", e);
        }
        if (!empreintes.calculateFromBytes(pdf).equals(empreinteAttendue))
        {
            throw new BusinessException("Le fichier en attente n'est plus identique à celui qui a été déposé : signature refusée");
        }
        return pdf;
    }

    public void supprimer(String cle)
    {
        if (cle == null)
        {
            return;
        }
        try
        {
            stockage.delete(cle);
        }
        catch (RuntimeException e)
        {
            log.warn("[Signature] Fichier d'attente {} non supprimé : {}", cle, e.getMessage());
        }
    }
}
