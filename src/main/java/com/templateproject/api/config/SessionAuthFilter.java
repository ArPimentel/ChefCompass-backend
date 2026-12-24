package com.templateproject.api.config;

import com.templateproject.api.service.AuthService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Vérifie la session opaque côté serveur à chaque requête et pose le rôle
// (admin / moderator / user) dans Spring Security. Angular ne fait qu'afficher.
// Compte banni ou e-mail non vérifié : aucune authentification posée.
@Component
public class SessionAuthFilter extends OncePerRequestFilter {

    private final AuthService auth;

    public SessionAuthFilter(AuthService auth) {
        this.auth = auth;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            AuthService.SessionUser state = auth.authenticate(authorization);
            Map<String, Object> user = state.user();
            if (user != null) {
                auth.expireBan(user);
                boolean usable = Boolean.TRUE.equals(user.get("verified")) && !auth.isBanned(user);
                if (usable) {
                    String role = String.valueOf(user.getOrDefault("role", "user"));
                    String authority = switch (role) {
                        case "admin" -> "ROLE_ADMIN";
                        case "moderator" -> "ROLE_MODERATOR";
                        default -> "ROLE_USER";
                    };
                    var authentication = new UsernamePasswordAuthenticationToken(
                            user.get("email"), null, List.of(new SimpleGrantedAuthority(authority)));
                    authentication.setDetails(user);
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
        }
        chain.doFilter(request, response);
    }
}
