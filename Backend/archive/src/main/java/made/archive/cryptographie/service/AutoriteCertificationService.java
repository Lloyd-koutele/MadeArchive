package made.archive.cryptographie.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import made.archive.commun.exception.BusinessException;
import made.archive.cryptographie.entite.CertificatSignature;
import made.archive.cryptographie.entite.CertificatSignature.Genre;
import made.archive.cryptographie.repository.CertificatSignatureRepository;

/**
 * Autorité de certification INTERNE : donne à chaque signataire un certificat à son nom (prénom, nom, unité), que tout
 * lecteur PDF affiche. Sa clé et celles des signataires sont créées dans le HSM et n'en sortent jamais.
 *
 * Portée : ces certificats prouvent l'identité telle que MadeArchive la connaît. Un lecteur PDF extérieur ne les dira
 * « de confiance » que si le certificat de l'autorité y a été installé ; ce ne sont pas des certificats qualifiés.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AutoriteCertificationService
{
    public static final String ALIAS_AUTORITE = "madearchive-autorite";
    private static final String ALGORITHME = "SHA256withRSA";
    private static final Duration DUREE_AUTORITE = Duration.ofDays(365L * 20);
    private static final Duration DUREE_SIGNATAIRE = Duration.ofDays(365L * 3);

    /** Un certificat proche de son terme est renouvelé (même clé) plutôt qu'utilisé jusqu'au dernier jour. */
    private static final Duration MARGE_RENOUVELLEMENT = Duration.ofDays(30);

    private final HsmKeyStoreService hsm;
    private final CertificatSignatureRepository certificats;
    private final SecureRandom alea = new SecureRandom();

    /** De quoi signer au nom d'une personne : l'alias de sa clé dans le HSM et sa chaîne de certificats. */
    public record IdentiteSignature(Long certificatId, String aliasCle, X509Certificate certificat, X509Certificate autorite) {}

    public static String aliasSignataire(UUID utilisateurId)
    {
        return "signataire-" + utilisateurId;
    }

    /**
     * Identité de signature d'une personne, créée à la première utilisation. Un nouveau certificat est émis pour la MÊME clé
     * si son nom ou son unité a changé, ou si l'actuel arrive à terme ; les anciens restent en base (signatures passées).
     */
    public synchronized IdentiteSignature identiteDe(UUID utilisateurId, String prenom, String nom, String unite)
    {
        X509Certificate autorite = autorite();
        String alias = aliasSignataire(utilisateurId);
        X500Name sujet = new X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, "MadeArchive")
            .addRDN(BCStyle.OU, unite)
            .addRDN(BCStyle.CN, prenom + " " + nom)
            .addRDN(BCStyle.SERIALNUMBER, utilisateurId.toString())
            .build();

        PublicKey cle = hsm.provisionnerCle(alias);
        CertificatSignature actuel = certificats.findFirstByUtilisateurIdAndRevoqueLeIsNullOrderByIdDesc(utilisateurId).orElse(null);
        if (actuel != null && actuel.getSujet().equals(sujet.toString())
            && actuel.getExpireLe().isAfter(Instant.now().plus(MARGE_RENOUVELLEMENT)))
        {
            X509Certificate certificat = lire(actuel.getPem());
            if (certificat.getPublicKey().equals(cle) && emisParAutorite(certificat))
            {
                return new IdentiteSignature(actuel.getId(), alias, certificat, autorite);
            }
            log.error("[Autorite] Certificat {} de {} incohérent avec sa clé du HSM : il n'est pas utilisé", actuel.getId(), utilisateurId);
        }

        CertificatSignature emis = emettre(Genre.SIGNATAIRE, utilisateurId, alias, sujet, cle, autorite, DUREE_SIGNATAIRE);
        log.info("[Autorite] Certificat de signature émis pour {} (série {})", utilisateurId, emis.getNumeroSerie());
        return new IdentiteSignature(emis.getId(), alias, lire(emis.getPem()), autorite);
    }

    /** Certificat de l'autorité, créé (avec sa clé) à la première utilisation. */
    public synchronized X509Certificate autorite()
    {
        PublicKey cle = hsm.provisionnerCle(ALIAS_AUTORITE);
        CertificatSignature existant = certificats.findFirstByGenreOrderByIdDesc(Genre.AUTORITE).orElse(null);
        if (existant != null)
        {
            X509Certificate certificat = lire(existant.getPem());
            if (certificat.getPublicKey().equals(cle))
            {
                return certificat;
            }
            log.error("[Autorite] Le certificat enregistré ne correspond pas à la clé de l'autorité du HSM : un nouveau est émis");
        }
        X500Name nom = new X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, "MadeArchive")
            .addRDN(BCStyle.CN, "MadeArchive - Autorite de certification interne")
            .build();
        return lire(emettre(Genre.AUTORITE, null, ALIAS_AUTORITE, nom, cle, null, DUREE_AUTORITE).getPem());
    }

    /** Vrai si ce certificat a bien été signé par la clé de l'autorité présente dans le HSM (jamais celle de la base). */
    public boolean emisParAutorite(X509Certificate certificat)
    {
        return hsm.clePublique(ALIAS_AUTORITE).map(cle ->
        {
            try
            {
                certificat.verify(cle);
                return true;
            }
            catch (Exception e)
            {
                return false;
            }
        }).orElse(false);
    }

    /** Compte supprimé : clé privée détruite, certificats marqués révoqués. Les signatures déjà produites restent vérifiables. */
    public void revoquer(UUID utilisateurId)
    {
        hsm.revoquerCle(aliasSignataire(utilisateurId));
        Instant maintenant = Instant.now();
        certificats.findByUtilisateurIdAndRevoqueLeIsNull(utilisateurId).forEach(c ->
        {
            c.setRevoqueLe(maintenant);
            certificats.save(c);
        });
    }

    /** Date de révocation d'un certificat émis ici, s'il a été révoqué. */
    public Instant revoqueLe(X509Certificate certificat)
    {
        return certificats.findByNumeroSerie(certificat.getSerialNumber().toString(16))
            .map(CertificatSignature::getRevoqueLe).orElse(null);
    }

    /** Signataire BouncyCastle dont le calcul est fait par le HSM. */
    ContentSigner signataire(String alias)
    {
        ByteArrayOutputStream tampon = new ByteArrayOutputStream();
        AlgorithmIdentifier algorithme = new DefaultSignatureAlgorithmIdentifierFinder().find(ALGORITHME);
        return new ContentSigner()
        {
            @Override
            public AlgorithmIdentifier getAlgorithmIdentifier()
            {
                return algorithme;
            }

            @Override
            public OutputStream getOutputStream()
            {
                return tampon;
            }

            @Override
            public byte[] getSignature()
            {
                return hsm.signerDonnees(alias, tampon.toByteArray());
            }
        };
    }

    private CertificatSignature emettre(Genre genre, UUID utilisateurId, String alias, X500Name sujet, PublicKey cle,
        X509Certificate certificatEmetteur, Duration duree)
    {
        try
        {
            Instant debut = Instant.now().minus(Duration.ofMinutes(5));   // tolère un léger décalage d'horloge
            Instant fin = debut.plus(duree);
            BigInteger serie = new BigInteger(127, alea).add(BigInteger.ONE);
            boolean autorite = genre == Genre.AUTORITE;

            JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(
                autorite ? sujet : new JcaX509CertificateHolder(certificatEmetteur).getSubject(),
                serie, Date.from(debut), Date.from(fin), sujet, cle);
            JcaX509ExtensionUtils extensions = new JcaX509ExtensionUtils();
            b.addExtension(Extension.basicConstraints, true, new BasicConstraints(autorite));
            b.addExtension(Extension.keyUsage, true, new KeyUsage(autorite
                ? KeyUsage.keyCertSign | KeyUsage.cRLSign
                : KeyUsage.digitalSignature | KeyUsage.nonRepudiation));
            b.addExtension(Extension.subjectKeyIdentifier, false, extensions.createSubjectKeyIdentifier(cle));
            b.addExtension(Extension.authorityKeyIdentifier, false, extensions.createAuthorityKeyIdentifier(
                autorite ? cle : certificatEmetteur.getPublicKey()));
            X509CertificateHolder emis = b.build(signataire(ALIAS_AUTORITE));

            CertificatSignature c = new CertificatSignature();
            c.setGenre(genre);
            c.setUtilisateurId(utilisateurId);
            c.setAliasCle(alias);
            c.setSujet(sujet.toString());
            c.setNumeroSerie(serie.toString(16));
            c.setPem("-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(emis.getEncoded())
                + "\n-----END CERTIFICATE-----\n");
            c.setEmisLe(debut);
            c.setExpireLe(fin);
            return certificats.save(c);
        }
        catch (BusinessException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new BusinessException("Impossible d'émettre le certificat de signature", e);
        }
    }

    private static X509Certificate lire(String pem)
    {
        try
        {
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        }
        catch (Exception e)
        {
            throw new BusinessException("Certificat de signature illisible", e);
        }
    }
}
