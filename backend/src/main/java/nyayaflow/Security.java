package nyayaflow;

import jakarta.servlet.http.HttpServletResponse;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration
public class Security {
    /** The signed-in person. */
    public record User(UUID id, String username, String displayName, String passwordHash, String role, boolean active) implements UserDetails {
        @Override public Collection<? extends GrantedAuthority> getAuthorities() { return List.of(new SimpleGrantedAuthority("ROLE_" + role)); }
        @Override public String getPassword() { return passwordHash; }
        @Override public String getUsername() { return username; }
        @Override public boolean isEnabled() { return active; }
    }

    @Bean
    PasswordEncoder passwordEncoder() { return PasswordEncoderFactories.createDelegatingPasswordEncoder(); }

    @Bean
    UserDetailsService users(JdbcClient db) {
        return name -> db.sql("SELECT id, username, display_name, password_hash, role, active FROM app_user WHERE username = ?")
            .param(name).query(User.class).optional().map(u -> (UserDetails) u).orElseThrow(() -> new UsernameNotFoundException(name));
    }

    @Bean
    SecurityFilterChain http(HttpSecurity http, AuditLog audit) throws Exception {
        return http
            .csrf(CsrfConfigurer::spa)
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/health", "/api/login", "/api/csrf").permitAll()
                .requestMatchers("/api/audit/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/cases/*/checks", "/api/cases/*/arguments", "/api/cases/*/arguments/retry").hasAnyRole("CLERK", "JUDGE")
                .requestMatchers(HttpMethod.POST, "/api/cases/*/findings", "/api/cases/*/decision", "/api/cases/*/sentence", "/api/cases/*/actions").hasRole("JUDGE")
                .requestMatchers(HttpMethod.POST, "/api/cases/*/claims/*/support").hasAnyRole("JUDGE", "LAWYER")
                .requestMatchers(HttpMethod.POST, "/api/law/reviews").hasRole("LAWYER")
                // Only the registry adds papers and confirms what they say. Everyone signed in may read.
                .requestMatchers(HttpMethod.POST, "/api/cases/**", "/api/documents/**", "/api/fields/**").hasRole("CLERK")
                .requestMatchers("/api/**").authenticated()
                .anyRequest().denyAll())
            .formLogin(f -> f.loginProcessingUrl("/api/login")
                .successHandler((_, res, auth) -> { audit.add(auth.getName(), "LOGIN", "user", auth.getName(), Map.of()); res.setStatus(204); })
                .failureHandler((req, res, _) -> {
                    String name = String.valueOf(req.getParameter("username"));
                    audit.add("anonymous", "LOGIN_FAILED", "user", name.substring(0, Math.min(60, name.length())), Map.of());
                    res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                }))
            .logout(l -> l.logoutUrl("/api/logout").logoutSuccessHandler((_, res, _) -> res.setStatus(204)))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .build();
    }

    @Bean
    ApplicationRunner demoUsers(JdbcClient db, PasswordEncoder encoder, App.Settings settings) {
        return _ -> {
            if (settings.demoPassword() == null || settings.demoPassword().isBlank()) return;
            Map.of("clerk", "Court Registry", "judge", "Presiding Judge", "lawyer", "Reviewing Lawyer", "admin", "Administrator")
                .forEach((name, display) -> db.sql("""
                    INSERT INTO app_user (username, display_name, password_hash, role) VALUES (?, ?, ?, ?)
                    ON CONFLICT (username) DO UPDATE SET password_hash = excluded.password_hash""")
                    .params(name, display, encoder.encode(settings.demoPassword()), name.toUpperCase()).update());
        };
    }
}
