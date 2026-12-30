package se.lofkvist.minibroker.broker.security;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.util.function.Supplier;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import se.lofkvist.minibroker.broker.Users;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.UserRepository;

// Who may call what. Clients log in at POST /auth/token and send the token they get as
// "Authorization: Bearer <token>"; the server keeps no session. Tokens are HS256 JWTs
// signed with minibroker.jwt.secret, so they stay valid across restarts until they expire.
@Configuration
class SecurityConfiguration {

    // HS256 needs a key of at least 256 bits.
    private static final int MIN_SECRET_BYTES = 32;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AccountAccess accountAccess) throws Exception {
        ProblemResponses problems = new ProblemResponses();
        http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, "/users", "/auth/token").permitAll()
                        .requestMatchers(HttpMethod.GET, "/instruments/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Spring's own error responses, such as malformed JSON.
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.POST, "/instruments").hasRole("OPERATOR")
                        .requestMatchers(HttpMethod.POST, "/accounts").hasRole("CUSTOMER")
                        .requestMatchers("/accounts/{accountId}/**")
                        .access((authentication, context) -> ownsAccount(accountAccess, authentication, context))
                        .anyRequest().authenticated())
                .oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(roleClaimConverter()))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CSRF attacks ride on cookies the browser sends by itself; a bearer token
                // is never sent by itself.
                .csrf(csrf -> csrf.disable());
        return http.build();
    }

    // An id that is not a number is denied like a missing account.
    private static AuthorizationDecision ownsAccount(AccountAccess accountAccess,
            Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
        long accountId;
        try {
            accountId = Long.parseLong(context.getVariables().get("accountId"));
        } catch (NumberFormatException e) {
            return new AuthorizationDecision(false);
        }
        try {
            return new AuthorizationDecision(accountAccess.owns(authentication.get(), accountId));
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check the owner of account " + accountId, e);
        }
    }

    // The token's "role" claim becomes the authority ROLE_<role>, which hasRole checks.
    private static JwtAuthenticationConverter roleClaimConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    SecretKey jwtKey(@Value("${minibroker.jwt.secret}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("minibroker.jwt.secret must be at least " + MIN_SECRET_BYTES
                    + " bytes, was " + bytes.length);
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    // Accepts only HS256 tokens signed with the key; checks the expiry with a minute of
    // clock skew.
    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtKey) {
        return NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtKey));
    }

    @Bean
    TokenIssuer tokenIssuer(JwtEncoder jwtEncoder) {
        return new TokenIssuer(jwtEncoder, Clock.systemUTC());
    }

    // strength is BCrypt's cost: each step doubles the time to check one password.
    @Bean
    PasswordEncoder passwordEncoder(@Value("${minibroker.security.bcrypt-strength:10}") int strength) {
        return new BCryptPasswordEncoder(strength);
    }

    @Bean
    UserRepository userRepository() {
        return new UserRepository();
    }

    // Saves the operator before returning, so the operator can log in as soon as the
    // port opens. Flyway must have created the users table first.
    @Bean
    @DependsOnDatabaseInitialization
    Users users(DataSource dataSource, UserRepository userRepository, PasswordEncoder passwordEncoder,
            @Value("${minibroker.operator.password}") String operatorPassword) throws SQLException {
        Users users = new Users(dataSource, userRepository, passwordEncoder);
        users.saveOperator(operatorPassword);
        return users;
    }

    @Bean
    AccountAccess accountAccess(DataSource dataSource, AccountRepository accountRepository) {
        return new AccountAccess(dataSource, accountRepository);
    }
}
