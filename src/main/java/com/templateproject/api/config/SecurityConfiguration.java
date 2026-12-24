package com.templateproject.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Sécurité HTTP. Les règles métier (session opaque, rôle admin,
 * pause, ban) sont vérifiées dans les services, pour renvoyer
 * exactement les mêmes codes d'erreur que le backend Node.
 * Tout chemin non listé ici est refusé.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfiguration {

    private final SessionAuthFilter sessionAuthFilter;

    public SecurityConfiguration(SessionAuthFilter sessionAuthFilter) {
        this.sessionAuthFilter = sessionAuthFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> {
                    // Public : lecture et parcours auth (vérifiés dans AuthService).
                    auth.requestMatchers("/auth/**").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/health", "/site-content",
                            "/community/profiles", "/presence", "/recipes/**",
                            "/diets", "/countries", "/categories", "/allergens").permitAll();
                    // Membre et social : session vérifiée dans les services.
                    auth.requestMatchers("/profile", "/profile/**", "/account",
                            "/presence/**", "/favorites", "/favorites/**",
                            "/moderation/image", "/deletions/request",
                            "/comments/**", "/reviews/**",
                            "/conversations", "/conversations/**",
                            "/friends", "/friends/**", "/messages/**",
                            "/notifications", "/notifications/**").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/recipes", "/recipes/**",
                            "/users/*/block", "/users/*/unblock").permitAll();
                    auth.requestMatchers(HttpMethod.PUT, "/recipes/**").permitAll();
                    auth.requestMatchers(HttpMethod.DELETE, "/recipes/*").permitAll();
                    // Admin : session, rôle et jeton technique vérifiés
                    // dans AdminService, mêmes erreurs que Node.
                    auth.requestMatchers("/admin/**", "/deletions/confirm").permitAll();
                    auth.anyRequest().authenticated();
                })
                .addFilterBefore(sessionAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
