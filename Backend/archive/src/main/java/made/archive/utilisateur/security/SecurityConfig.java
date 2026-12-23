package made.archive.utilisateur.security;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;

import made.archive.commun.config.AppProperties;
import made.archive.utilisateur.repository.UserRepository;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(securedEnabled = true)
public class SecurityConfig
{

    private final JwtService jwtService;
    private final AppProperties appProperties;

    public SecurityConfig(JwtService jwtService, AppProperties appProperties)
    {
        this.jwtService = jwtService;
        this.appProperties = appProperties;
    }

    /*
     * =========================
     * JWT FILTER
     * =========================
     */
    @Bean
    public JwtAuthFilter jwtAuthFilter(JwtService jwtService, AuthCacheService authCacheService)
    {
        return new JwtAuthFilter(jwtService, authCacheService);
    }

    /*
     * =========================
     * SECURITY FILTER CHAIN
     * =========================
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthFilter jwtAuthFilter) throws Exception {
        // Injection directe de 'jwtAuthFilter' en paramètre pour éviter le piège du userDetailsService(null)

        http
                // API REST + JWT → CSRF off
                .csrf(csrf -> csrf.disable())

                // CORS — seule source de vérité (voir made.archive.commun.config.AppProperties) :
                // une seconde configuration CORS existait en parallèle
                // (made.archive.config.CorsConfig, supprimée), en dur sur
                // localhost:5173 uniquement — c'est CELLE-CI, consultée par la
                // chaîne de filtres Spring Security, qui décide réellement,
                // pas l'autre. Un frontend servi ailleurs (Traefik, domaine
                // réel) se faisait rejeter en 403 malgré la correction de
                // l'autre config — bug découvert en dockerisant le frontend.
                .cors(cors -> cors.configurationSource(request -> {
                    CorsConfiguration config = new CorsConfiguration();
                    java.util.List<String> origines = new java.util.ArrayList<>(Arrays.asList(
                            "https://localhost:5174", "http://localhost:3000"));
                    // appDomain est un domaine NU (voir AppProperties) — jamais
                    // stocké avec un schéma, donc on préfixe "https://" ici, au
                    // seul endroit où une origine complète est réellement
                    // nécessaire.
                    if (appProperties.getAppDomain() != null && !appProperties.getAppDomain().isBlank())
                    {
                        origines.add("https://" + appProperties.getAppDomain());
                    }
                    if (appProperties.getCorsAdditionalOrigins() != null
                            && !appProperties.getCorsAdditionalOrigins().isBlank())
                    {
                        Arrays.stream(appProperties.getCorsAdditionalOrigins().split(","))
                                .map(String::trim)
                                .filter(origine -> !origine.isBlank())
                                .forEach(origines::add);
                    }
                    config.setAllowedOrigins(origines);
                    config.setAllowedMethods(Arrays.asList(
                            "GET", "POST", "PUT", "DELETE", "OPTIONS"));
                    config.setAllowedHeaders(Arrays.asList("*"));
                    config.setExposedHeaders(Arrays.asList("Authorization"));
                    config.setAllowCredentials(true);
                    return config;
                }))

                // Stateless
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // Gestion des erreurs
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> {
                            res.setStatus(401);
                            // charset=UTF-8 explicite : sans lui, HttpServletResponse retombe sur
                            // ISO-8859-1 et corrompt tout caractère accentué écrit ci-dessous (constaté
                            // en conditions réelles sur les messages ACCOUNT_BLOCKED et UO_CHANGEE).
                            res.setContentType("application/json;charset=UTF-8");

                            // Posée par JwtAuthFilter quand le token est structurellement valide
                            // mais que le compte a été bloqué / le rôle ou le mot de passe changé
                            // depuis son émission — permet au client d'afficher un message dédié
                            // au lieu d'une simple déconnexion silencieuse.
                            Object reason = req.getAttribute("authFailureReason");
                            if (reason instanceof String reasonStr)
                            {
                                String message;
                                if ("ACCOUNT_BLOCKED".equals(reasonStr))
                                {
                                    message = "Votre compte a été désactivé par un administrateur.";
                                }
                                else if ("UO_CHANGEE".equals(reasonStr))
                                {
                                    message = "Votre unité organisationnelle a été modifiée par un administrateur. "
                                            + "Vous pourrez vous reconnecter avec votre email et votre mot de passe.";
                                }
                                else if ("COMPTE_SUPPRIME".equals(reasonStr))
                                {
                                    // Pas d'invitation à se reconnecter, contrairement aux autres raisons :
                                    // le mot de passe a été invalidé, une reconnexion échouerait de toute façon.
                                    message = "Votre compte a été supprimé par un administrateur.";
                                }
                                else
                                {
                                    message = "Votre session n'est plus valide, veuillez vous reconnecter.";
                                }
                                res.getWriter().write(String.format(
                                        "{\"error\":\"Unauthorized\",\"message\":\"%s\",\"reason\":\"%s\"}",
                                        message, reasonStr));
                            }
                            else
                            {
                                res.getWriter().write(
                                        "{\"error\":\"Unauthorized\",\"message\":\"Authentication required\"}");
                            }
                        })
                        .accessDeniedHandler((req, res, e) -> {
                            res.setStatus(403);
                            res.setContentType("application/json;charset=UTF-8");
                            res.getWriter().write(
                                    "{\"error\":\"Forbidden\",\"message\":\"Access denied\"}");
                        }))

                // Autorisations
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/login").permitAll()
                        .requestMatchers("/api/logout").permitAll()
                        // Le renouvellement doit marcher avec un jeton d'accès DÉJÀ expiré : c'est le jeton de
                        // rafraîchissement (secret, aléatoire, vérifié en base) qui sert d'identifiant.
                        .requestMatchers("/api/refresh").permitAll()
                        // Préfixe (pas juste "/api/public" exact) : couvre les sous-chemins
                        // réels des contrôleurs publics (ex. /api/public/verify/{id},
                        // /api/public/attestation/{token}/view) — un match exact laissait
                        // ces endpoints, pourtant documentés PUBLIC, retomber sur la règle
                        // anyRequest().authenticated() plus bas.
                        .requestMatchers("/api/public/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin_uo/**").hasRole("ADMIN_UO")
                        // Les dossiers sont désormais entièrement pilotés par l'archiviste
                        // (création, types attendus, suppression, confidentialité) —
                        // plus besoin de règle dédiée, la règle générale ci-dessous
                        // (ARCHIVISTE) suffit ; ADMIN_UO/ADMIN n'y ont qu'un droit de
                        // lecture, déjà couvert par /api/user/** plus bas.
                        .requestMatchers("/api/archiviste/**").hasRole("ARCHIVISTE")
                        .requestMatchers("/api/user/**").hasRole("USER")
                        .anyRequest().authenticated())

                // Filtre JWT (Utilisation propre du bean injecté)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /*
     * =========================
     * USER DETAILS SERVICE
     * =========================
     */
    @Bean
    public UserDetailsService userDetailsService(UserRepository userRepository)
    {
        return email -> userRepository.findByEmail(email)
                .map(user -> new UserDetailsImpl(
                        user,
                        user.getRoles().stream()
                                .map(role -> new SimpleGrantedAuthority("ROLE_" + role.getName().name()))
                                .collect(Collectors.toList())
                ))
                .orElseThrow(() -> new UsernameNotFoundException(
                        "Utilisateur non trouvé : " + email));
    }

    /*
     * =========================
     * PASSWORD ENCODER
     * =========================
     */
    @Bean
    public PasswordEncoder passwordEncoder() 
    {
        return new BCryptPasswordEncoder();
    }

    /*
     * =========================
     * AUTHENTICATION MANAGER
     * =========================
     */
    @Bean
    public AuthenticationManager authenticationManager( AuthenticationConfiguration config) throws Exception 
    {
        return config.getAuthenticationManager();
    }

    
    @Bean
    public RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy(
                "ROLE_ADMIN > ROLE_USER\n" +
                "ROLE_ARCHIVISTE > ROLE_USER\n"+
                "ROLE_ADMIN > ROLE_ADMIN_UO\n" +
                "ROLE_ADMIN_UO > ROLE_USER\n" +
                "ROLE_RESPONSABLE_UO > ROLE_USER"
       
        );
    }
}