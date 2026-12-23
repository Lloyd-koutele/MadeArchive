package made.archive.ocr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.document.dto.DocumentSimilaireDto;
import made.archive.document.entite.Document;
import made.archive.cryptographie.entite.PkiKeyStatus;
import made.archive.document.entite.TypeDocument;
import made.archive.organisation.entite.UniteOrganisationnelle;
import made.archive.utilisateur.entite.User;
import made.archive.commun.exception.BusinessException;
import made.archive.conversion.exception.PdfAConversionException;
import made.archive.document.repository.DocumentRepository;
import made.archive.document.repository.TypeDocumentRepository;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.organisation.service.UniteOrganisationnelleService;
import made.archive.commun.util.NormalisationNoms;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;



import made.archive.document.service.DocumentService;
import made.archive.integrite.service.HashService;
import made.archive.conversion.service.LibreOfficeConversionService;
import made.archive.conversion.service.PdfAConversionService;
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentOcrService
{
    private final LibreOfficeConversionService libreOfficeConversionService;
    private final PdfAConversionService        pdfAConversionService;
    private final OcrService                   ocrService;
    private final HashService                  hashService;
    private final TypeDocumentRepository       typeDocumentRepository;
    private final DocumentRepository           documentRepository;
    private final UniteOrganisationnelleService uniteOrganisationnelleService;
    private final UserRepository               userRepository;
    private final OcrPositionalExtractionService ocrPositionalExtractionService;
    /** Uniquement pour resolveDocumentSiVisible (avertissement doc. similaire) — voir sa Javadoc. */
    private final DocumentService              documentService;
    /** Contrôle du type réel du fichier, AVANT toute conversion — voir ControleTypeFichierService. */
    private final made.archive.document.service.ControleTypeFichierService controleTypeFichierService;

    /**
     * Point d'entrée historique — upload navigateur (multipart/form-data).
     * Ne fait que lire le fichier puis déléguer à la surcharge sur bytes bruts.
     */
    public OcrSessionCache.OcrSessionData processOcrPreview(
        MultipartFile file,
        Long typeDocumentId,
        User uploadedBy)
        throws PdfAConversionException
    {
        try
        {
            return processOcrPreview(file.getOriginalFilename(), file.getBytes(), typeDocumentId, uploadedBy);
        }
        catch (PdfAConversionException | BusinessException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new BusinessException("Erreur OCR preview : " + e.getMessage(), e);
        }
    }

    /**
     * Cœur de la Phase 1 OCR — indépendant du transport (upload navigateur, dossier
     * local, import via lien…). Toute source de fichiers converge ici dès qu'elle dispose
     * du nom original et des bytes bruts.
     */
    public OcrSessionCache.OcrSessionData processOcrPreview(
        String originalFilename,
        byte[] originalBytes,
        Long typeDocumentId,
        User uploadedBy)
        throws PdfAConversionException
    {
        log.info("[OCR-Phase1] Démarrage pour type: {}, fichier: {}",
                 typeDocumentId, originalFilename);

        // Type réel (lu dans le contenu) comparé au type annoncé par le nom ; archives, formats non supportés, fichiers
        // corrompus ou piégés refusés ICI, avant toute conversion. Les avertissements (.doc/.docx échangés, extension
        // absente) suivent la session jusqu'à l'archiviste, qui valide en connaissance de cause.
        made.archive.document.service.ControleTypeFichierService.Resultat controleType =
            controleTypeFichierService.verifier(originalFilename, originalBytes, uploadedBy);

        try
        {
            // ── 2. SHA-256 du fichier ORIGINAL ──────────────────────────────
            String originalSha256 = hashService.calculateFromBytes(originalBytes);
            log.info("[OCR-Phase1] Original SHA-256 : {}", originalSha256);

            // ── 2b. Charger le TypeDocument (fail-fast s'il n'existe pas) ────
            TypeDocument typeDocument = typeDocumentRepository
                .findById(typeDocumentId)
                .orElseThrow(() -> new BusinessException(
                    "Type de document introuvable : " + typeDocumentId));

            // ── 2c. Anti-doublon PRÉCOCE, scopé par UO ───────────────────────
            // Remonté ici (avant conversion PDF/A + OCR, coûteuses) pour
            // prévenir l'utilisateur immédiatement, plutôt qu'à la Phase 2
            // après qu'il ait rempli toutes les métadonnées.
            UniteOrganisationnelle uo =
                uniteOrganisationnelleService.getUOActuelleEntite(uploadedBy.getId());
            if (documentRepository.existsByOriginalSha256AndUniteOrganisationnelle_Id(
                    originalSha256, uo.getId()))
            {
                throw new made.archive.document.exception.DoublonException(
                    "Ce document existe déjà en archive pour votre unité organisationnelle",
                    documentDejaArchive(originalSha256, uo.getId(), uploadedBy));
            }

            if (documentRepository.existeDepotEnAttenteDeSignature(originalSha256, uo.getId()))
            {
                throw new BusinessException(
                    "Ce fichier a déjà été déposé dans votre unité : il attend une signature ou une correction");
            }

            // ── 2d. Éligibilité PKI PRÉCOCE ───────────────────────────────────
            // Même logique que l'anti-doublon ci-dessus : sans ça, un archiviste
            // sans clé active remplissait tout le formulaire de métadonnées
            // avant de se faire recaler seulement à la Phase 2 (finalize).
            //
            // Re-fetch INDISPENSABLE : uploadedBy vient ici de
            // UserDetailsImpl.getUser() résolu par JwtAuthFilter via
            // AuthCacheService (cache Redis) — cet objet reconstruit ne porte
            // QUE id/email/nom/prenom/actif/sessionInvalidatedAt/roles (voir
            // AuthCacheService.toUserDetails), pas les champs PKI, qui
            // retombent donc silencieusement sur leur défaut Java
            // (PkiKeyStatus.NONE) quel que soit l'état réel en base. Sans ce
            // re-fetch, TOUT archiviste échoue systématiquement cette
            // vérification, même avec une clé ACTIVE en base.
            User uploadedByFrais = userRepository.findById(uploadedBy.getId())
                .orElseThrow(() -> new BusinessException("Utilisateur introuvable"));

            if (uploadedByFrais.getPkiKeyStatus() != PkiKeyStatus.ACTIVE
                || uploadedByFrais.getPkiKeyAlias() == null || uploadedByFrais.getPkiKeyAlias().isBlank())
            {
                throw new BusinessException(
                    "Vous ne possédez pas de clé de signature PKI active. "
                    + "Contactez un administrateur.");
            }

            // ── 3. Conversion en PDF via LibreOffice ─────────────────────────
            LibreOfficeConversionService.ConversionResult conversion =
                libreOfficeConversionService.convertToPdf(originalBytes, originalFilename);

            // ── 4. Conversion PDF/A RÉELLE + vérification (veraPDF, polices,
            //      lisibilité) — refuse le document plutôt que de l'étiqueter
            //      PDF/A sans qu'il le soit (voir PdfAConversionService) ──────
            PdfAConversionService.ResultatPdfA resultatPdfA =
                pdfAConversionService.convertirEtVerifier(conversion.pdfBytes(), originalFilename);
            byte[] pdfABytes = resultatPdfA.pdfBytes();

            // ── 4b. AVERTISSEMENT (pas un blocage) taille de police — voir
            //      mesurerPoliceMinimalePt. Seulement pertinent pour un tableur
            //      passé par singlePageSheets (voir LibreOfficeConversionService) :
            //      pour tout autre format, la mise en page n'a pas été retouchée
            //      par nos soins, une petite police y est un choix de l'auteur,
            //      pas un effet de bord de notre conversion.
            Double policeMinPt = conversion.singlePageSheetsApplied()
                ? mesurerPoliceMinimalePt(pdfABytes) : null;
            if (policeMinPt != null && policeMinPt < 8.0)
            {
                log.info("[OCR-Phase1] ⚠️ Police réduite à {}pt après mise à l'échelle sur une page ({})",
                    policeMinPt, originalFilename);
            }

            // ── 5. SHA-256 du PDF/A-3b ───────────────────────────────────────
            String pdfaSha256 = hashService.calculateFromBytes(pdfABytes);
            log.info("[OCR-Phase1] PDF/A SHA-256 : {}", pdfaSha256);

            // ── 6. OCR — guidé par le vocabulaire du type (attributs + valeurs
            //      déjà confirmées sur des documents précédents du même type) ─
            // Conserve aussi la position de chaque mot reconnu (voir
            // OcrPositionalExtractionService) : la regex apprise sur un document
            // précédent reste utile, mais chercher directement le NOM de chaque
            // champ comme libellé sur CE document fonctionne dès le premier
            // essai, et n'est pas affecté par une mise en page en colonnes qui
            // aurait éloigné un libellé de sa valeur dans le texte linéaire.
            OcrService.OcrExtractionResult extraction = ocrService.extractWithPositions(pdfABytes, typeDocument);
            String extractedText = extraction.texte();
            log.info("[OCR-Phase1] Texte : {} caractères, {} mot(s) positionné(s)",
                     extractedText != null ? extractedText.length() : 0, extraction.mots().size());

            // ── 7b. Hash du texte normalisé + AVERTISSEMENT (pas un blocage) de
            //      document similaire — voir Document.texteNormaliseSha256. Repère
            //      un même contenu archivé sous une autre FORME (ex. .docx uploadé
            //      une première fois, sa conversion PDF une autre fois) — ce que
            //      l'anti-doublon originalSha256 ci-dessus (étape 2c) ne peut jamais
            //      voir, les octets source étant totalement différents.
            String texteNormaliseSha256 = (extractedText != null && !extractedText.isBlank())
                ? hashService.calculateFromBytes(
                    NormalisationNoms.normaliser(extractedText).getBytes(StandardCharsets.UTF_8))
                : null;
            DocumentSimilaireDto documentSimilaire = texteNormaliseSha256 != null
                ? detecterDocumentSimilaire(texteNormaliseSha256, uo.getId(), uploadedByFrais)
                : null;
            if (documentSimilaire != null)
            {
                log.info("[OCR-Phase1] ⚠️ Document similaire détecté (visible par l'uploadeur) : {}",
                    documentSimilaire.getDocumentId());
            }

            // ── 8. Suggestions — positionnelles (ce document) + regex (héritées) ─
            // Le positionnel prime quand les deux trouvent quelque chose : ancré
            // sur CE document précis, il est généralement plus fiable qu'une
            // regex apprise sur un autre document du même type.
            boolean regexAlreadyGenerated = typeDocument.hasRegexGenerated();
            Map<String, String> regexMap = typeDocument.getExtractionRegexMap();
            Map<String, String> suggestionsRegex = calculateSuggestions(regexMap, extractedText);
            Map<String, String> suggestionsPositionnelles =
                typeDocument.getMetaData() != null
                    ? ocrPositionalExtractionService.extraire(extraction.mots(), typeDocument.getMetaData())
                    : Map.<String, String>of();

            Map<String, String> suggestions = new LinkedHashMap<>(suggestionsRegex);
            suggestions.putAll(suggestionsPositionnelles);

            if (!suggestionsPositionnelles.isEmpty())
            {
                log.info("[OCR-Phase1] ✅ {} suggestion(s) positionnelle(s) (libellé trouvé sur ce document)",
                         suggestionsPositionnelles.size());
            }

            if (suggestions.isEmpty() && extractedText != null && !extractedText.isBlank())
            {
                if (regexAlreadyGenerated)
                {
                    log.info("[OCR-Phase1] ✅ Regex chargées depuis TypeDocument mais " +
                             "aucune correspondance trouvée dans le texte OCR");
                }
                else
                {
                    log.info("[OCR-Phase1] Aucune suggestion — " +
                             "première utilisation du type (regex non encore générées). " +
                             "La génération regex aura lieu en Phase 2 après saisie des valeurs.");
                }
            }
            else
            {
                log.info("[OCR-Phase1] ✅ {} suggestion(s) au total ({} positionnelle(s), {} via regex existantes)",
                         suggestions.size(), suggestionsPositionnelles.size(), suggestionsRegex.size());
            }

            // ── 9. Construire la session avec les deux hashes ─────────────────
            OcrSessionCache.OcrSessionData sessionData = new OcrSessionCache.OcrSessionData();
            sessionData.typeDocumentId        = typeDocumentId;
            sessionData.proprietaireId        = uploadedBy != null ? uploadedBy.getId() : null;
            sessionData.pdfABytes             = pdfABytes;
            sessionData.originalBytes         = originalBytes;
            sessionData.originalFilename      = originalFilename;
            sessionData.avertissements        = controleType.avertissements();
            sessionData.extractedText         = extractedText;
            sessionData.suggestions           = suggestions;
            sessionData.originalSha256        = originalSha256;
            sessionData.pdfaSha256            = pdfaSha256;
            sessionData.texteNormaliseSha256  = texteNormaliseSha256;
            sessionData.documentSimilaire     = documentSimilaire;
            sessionData.regexAlreadyGenerated = regexAlreadyGenerated;
            sessionData.policeMinPt           = policeMinPt;

            return sessionData;
        }
        catch (BusinessException | PdfAConversionException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            log.error("[OCR-Phase1] ❌ Erreur : {}", e.getMessage(), e);
            throw new BusinessException(
                "Erreur OCR preview : " + e.getMessage(), e);
        }
    }

    /**
     * Plus petite taille de police (en points) trouvée dans le PDF, ou null
     * si la mesure échoue ou si le PDF ne contient aucun texte — jamais une
     * erreur bloquante, purement informatif (voir appelant). Utilisée pour
     * avertir l'archiviste quand singlePageSheets (voir
     * LibreOfficeConversionService) a réduit un tableau large au point de le
     * rendre difficilement lisible.
     */
    private Double mesurerPoliceMinimalePt(byte[] pdfBytes)
    {
        try (org.apache.pdfbox.pdmodel.PDDocument document =
                 org.apache.pdfbox.pdmodel.PDDocument.load(pdfBytes))
        {
            double[] min = { Double.MAX_VALUE };
            org.apache.pdfbox.text.PDFTextStripper stripper =
                new org.apache.pdfbox.text.PDFTextStripper()
            {
                @Override
                protected void writeString(String text, List<org.apache.pdfbox.text.TextPosition> textPositions)
                {
                    for (org.apache.pdfbox.text.TextPosition tp : textPositions)
                    {
                        if (tp.getUnicode() != null && !tp.getUnicode().isBlank())
                        {
                            min[0] = Math.min(min[0], tp.getFontSizeInPt());
                        }
                    }
                }
            };
            stripper.getText(document);
            return min[0] == Double.MAX_VALUE ? null : min[0];
        }
        catch (Exception e)
        {
            log.warn("[OCR-Phase1] Mesure de la taille de police impossible : {}", e.getMessage());
            return null;
        }
    }

    /**
     * Cherche, parmi les documents de cette UO ayant le même texte OCR
     * normalisé, le premier que l'utilisateur courant peut effectivement voir
     * — jamais un indice qu'un document existe s'il n'y a pas accès (Option A,
     * silence total, voir DocumentService.resolveDocumentSiVisible). En
     * général 0 ou 1 correspondance ; s'il y en a plusieurs, la première
     * visible suffit — le but est d'avertir, pas d'énumérer.
     */
    /** Le document déjà archivé avec ce fichier source, SEULEMENT si l'utilisateur peut le voir (sinon null, silence total). */
    private DocumentSimilaireDto documentDejaArchive(String originalSha256, Long uoId, User uploadeur)
    {
        return documentRepository.findByOriginalSha256AndUniteOrganisationnelle_Id(originalSha256, uoId)
            .flatMap(d -> documentService.resolveDocumentSiVisible(d.getId(), uploadeur))
            .map(d -> DocumentSimilaireDto.builder().documentId(d.getId().toString()).titre(d.getTitre()).build())
            .orElse(null);
    }

    private DocumentSimilaireDto detecterDocumentSimilaire(String texteNormaliseSha256, Long uoId, User uploadeur)
    {
        List<Document> candidats = documentRepository
            .findByTexteNormaliseSha256AndUniteOrganisationnelle_Id(texteNormaliseSha256, uoId);

        for (Document candidat : candidats)
        {
            Optional<Document> visible = documentService.resolveDocumentSiVisible(candidat.getId(), uploadeur);
            if (visible.isPresent())
            {
                Document doc = visible.get();
                return DocumentSimilaireDto.builder()
                    .documentId(doc.getId().toString())
                    .titre(doc.getTitre())
                    .build();
            }
        }
        return null;
    }


    private Map<String, String> calculateSuggestions(
        Map<String, String> regexMap,
        String extractedText)
    {
        Map<String, String> suggestions = new LinkedHashMap<>();

        if (extractedText == null || extractedText.isBlank())
        {
            log.debug("[OCR-Suggestions] Aucun texte extractible");
            return suggestions;
        }

        // ✅ Itérer sur la Map de regex au lieu de List<MetaData>
        for (Map.Entry<String, String> entry : regexMap.entrySet())
        {
            String fieldName = entry.getKey();
            String regex = entry.getValue();

            if (regex == null || regex.isBlank())
            {
                log.debug("[OCR-Suggestions] Regex vide pour '{}' → pas de suggestion",
                         fieldName);
                continue;
            }

            try
            {
                // Pattern.MULTILINE : sans ce flag, un ^/$ que le modèle emploie en
                // pensant ancrer chaque LIGNE (comme dans la plupart des langages)
                // n'ancre en réalité que le DÉBUT/FIN du texte entier en Java — la
                // regex ne matche alors jamais. Doit rester IDENTIQUE au flag utilisé
                // à la génération/validation (voir OllamaService.matchesKnownValue) :
                // une regex validée avec un flag doit se comporter pareil ici avec
                // le même flag, sinon la validation ne garantit plus rien en prod.
                Pattern pattern = Pattern.compile(regex, Pattern.MULTILINE);
                Matcher matcher = pattern.matcher(extractedText);

                if (matcher.find())
                {
                    // Préférer le groupe capturant (1) si présent, sinon match complet
                    String suggestion = matcher.groupCount() > 0
                            ? matcher.group(1)
                            : matcher.group();

                    if (suggestion != null && !suggestion.isBlank())
                    {
                        suggestions.put(fieldName, suggestion);
                        log.debug("[OCR-Suggestions] ✅ '{}' → '{}'",
                                 fieldName, suggestion);
                    }
                }
                else
                {
                    log.debug("[OCR-Suggestions] Regex '{}' : aucune correspondance",
                             fieldName);
                }
            }
            catch (Exception e)
            {
                log.warn("[OCR-Suggestions] ❌ Regex invalide pour '{}' : {} (Erreur: {})",
                         fieldName, regex, e.getMessage());
            }
        }

        return suggestions;
    }
}