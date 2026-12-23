package made.archive.signature.service;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import made.archive.commun.exception.BusinessException;
import made.archive.utilisateur.entite.User;
import made.archive.utilisateur.repository.UserRepository;
import made.archive.utilisateur.security.ClientIpResolver;
import made.archive.utilisateur.service.LoginAttemptService;

/** Mot de passe redemandé au moment de signer : une session laissée ouverte ne suffit pas. Mêmes blocages qu'à la connexion. */
@Service
@RequiredArgsConstructor
public class ConfirmationIdentiteService
{
    private final UserRepository utilisateurs;
    private final PasswordEncoder encodeur;
    private final LoginAttemptService tentatives;
    private final ClientIpResolver adresses;

    public void verifier(User utilisateur, String motDePasse)
    {
        String ip = adresses.resolve();
        tentatives.verifierAvantConnexion(utilisateur.getEmail(), ip);
        // Relu en base : l'utilisateur de la session vient d'un cache qui n'a pas l'empreinte du mot de passe.
        String empreinte = utilisateurs.findById(utilisateur.getId()).map(User::getPassword).orElse(null);
        if (motDePasse == null || motDePasse.isEmpty() || empreinte == null || !encodeur.matches(motDePasse, empreinte))
        {
            tentatives.enregistrerEchec(utilisateur.getEmail(), ip);
            throw new BusinessException("Mot de passe incorrect : rien n'a été signé");
        }
        tentatives.reinitialiserApresSucces(utilisateur.getEmail(), ip);
    }
}
