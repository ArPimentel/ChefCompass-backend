package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.templateproject.api.service.AuthMailer;
import com.templateproject.api.service.AuthService;
import com.templateproject.api.service.CcUserStore;
import com.templateproject.api.service.PasswordService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

// Parcours auth lot 2, sans base ni e-mail réel : store mémoire, faux mailer.
class AuthServiceTest {

    static class FakeMailer implements AuthMailer {
        boolean configured = true;
        String lastVerifyToken;
        String lastResetToken;
        int newDeviceAlerts;
        int banReturns;

        public boolean isConfigured() {
            return configured;
        }

        public boolean sendVerification(Map<String, Object> user, String rawToken) {
            lastVerifyToken = rawToken;
            return configured;
        }

        public boolean sendPasswordReset(Map<String, Object> user, String rawToken) {
            lastResetToken = rawToken;
            return configured;
        }

        public boolean sendWelcome(Map<String, Object> user) {
            return configured;
        }

        public boolean sendPasswordChanged(Map<String, Object> user) {
            return configured;
        }

        public boolean sendNewDevice(Map<String, Object> user,
                                     Map<String, Object> details) {
            newDeviceAlerts++;
            return configured;
        }

        public boolean sendBanReturn(Map<String, Object> user) {
            banReturns++;
            return configured;
        }
    }

    private final FakeMailer mailer = new FakeMailer();
    private final CcUserStore store = new CcUserStore((org.springframework.jdbc.core.JdbcTemplate) null);
    private final AuthService auth = new AuthService(store, new PasswordService(), mailer,
            "admin@example.com", "", "", "");

    private Map<String, Object> registerBody(String email) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", "motdepasse123");
        body.put("firstName", "Test");
        body.put("lastName", "Chef");
        body.put("lang", "fr");
        return body;
    }

    @Test
    void parcoursInscriptionVerificationConnexion() {
        AuthService.Result created = auth.register(registerBody("chef@example.com"), "127.0.0.1");
        assertEquals(201, created.status());
        assertEquals(true, created.body().get("verificationEmailSent"));
        assertNotNull(mailer.lastVerifyToken);

        // Pas de connexion avant le clic sur le lien e-mail.
        AuthService.Result blocked = auth.login(registerBody("chef@example.com"), "127.0.0.1", "test");
        assertEquals(403, blocked.status());
        assertEquals("email-not-verified", blocked.body().get("error"));

        AuthService.Result verified = auth.verifyEmail(mailer.lastVerifyToken);
        assertEquals(200, verified.status());
        assertEquals(true, verified.body().get("verified"));
        assertNotNull(verified.body().get("token"));

        AuthService.Result login = auth.login(registerBody("chef@example.com"), "127.0.0.1", "test");
        assertEquals(200, login.status());
        String token = String.valueOf(login.body().get("token"));

        AuthService.Result session = auth.session("Bearer " + token);
        assertEquals(200, session.status());

        auth.logout("Bearer " + token);
        assertEquals(401, auth.session("Bearer " + token).status());
    }

    @Test
    void inscriptionRefuseeSansEmailConfigure() {
        mailer.configured = false;
        AuthService.Result result = auth.register(registerBody("sansmail@example.com"), "127.0.0.1");
        assertEquals(503, result.status());
        assertEquals("email-verification-unavailable", result.body().get("error"));
    }

    @Test
    void emailDejaUtilise() {
        auth.register(registerBody("double@example.com"), "127.0.0.1");
        AuthService.Result result = auth.register(registerBody("double@example.com"), "127.0.0.1");
        assertEquals(409, result.status());
        assertEquals("email-already-used", result.body().get("error"));
    }

    @Test
    void ancienMotDePasseScryptNodePuisBcrypt() {
        // Vecteur généré avec Node crypto.scryptSync, sel texte hexadécimal.
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "legacy123456");
        user.put("email", "ancien@example.com");
        user.put("firstName", "Ancien");
        user.put("role", "user");
        user.put("moderationStatus", "approved");
        user.put("verified", true);
        user.put("passwordHash",
                "0123456789abcdef0123456789abcdef:a1314e1da972749861d7c4edde6ed432c9470bf4d7331ddc420c98db2525f8b720bbed6cb7c9583bbcbf5daa0b86a6cfb2da9fa2bb8c6c1f2325528d585b3dfd");
        store.save(user);

        Map<String, Object> body = registerBody("ancien@example.com");
        AuthService.Result login = auth.login(body, "127.0.0.1", "test");
        assertEquals(200, login.status());

        String stored = String.valueOf(store.findByEmail("ancien@example.com").get("passwordHash"));
        assertTrue(stored.startsWith("$2"), "re-hash BCrypt après connexion scrypt");
        assertEquals(200, auth.login(body, "127.0.0.1", "test").status());
    }

    @Test
    void compteBanniRefuseEtPauseAutorisee() {
        Map<String, Object> banned = verifiedUser("banni@example.com");
        banned.put("moderationStatus", "banned");
        banned.put("bannedUntil", "2999-01-01T00:00:00Z");
        banned.put("banReason", "test");
        store.save(banned);
        AuthService.Result refused = auth.login(registerBody("banni@example.com"), "127.0.0.1", "test");
        assertEquals(403, refused.status());
        assertEquals("profile-banned", refused.body().get("error"));

        Map<String, Object> paused = verifiedUser("pause@example.com");
        paused.put("profilePaused", true);
        store.save(paused);
        AuthService.Result login = auth.login(registerBody("pause@example.com"), "127.0.0.1", "test");
        assertEquals(200, login.status());
        @SuppressWarnings("unchecked")
        Map<String, Object> sessionUser = (Map<String, Object>) login.body().get("user");
        assertEquals(true, sessionUser.get("profilePaused"));
        assertEquals("paused", sessionUser.get("accountStatus"));
    }

    @Test
    void adminPromuApresVerificationSeulement() {
        auth.register(registerBody("admin@example.com"), "127.0.0.1");
        assertEquals(403, auth.login(registerBody("admin@example.com"), "127.0.0.1", "test").status());
        AuthService.Result verified = auth.verifyEmail(mailer.lastVerifyToken);
        assertEquals("admin", verified.body().get("role"));
        assertEquals("approved", verified.body().get("moderationStatus"));
    }

    @Test
    void resetMotDePasseRevoqueSessions() {
        auth.register(registerBody("reset@example.com"), "127.0.0.1");
        auth.verifyEmail(mailer.lastVerifyToken);
        String token = String.valueOf(
                auth.login(registerBody("reset@example.com"), "127.0.0.1", "test").body().get("token"));

        auth.forgotPassword(Map.of("email", "reset@example.com"), "127.0.0.1");
        assertNotNull(mailer.lastResetToken);
        AuthService.Result reset = auth.resetPassword(
                Map.of("token", mailer.lastResetToken, "password", "nouveaumotdepasse"), "127.0.0.1");
        assertEquals(200, reset.status());
        assertEquals(401, auth.session("Bearer " + token).status());
        assertFalse(auth.login(registerBody("reset@example.com"), "127.0.0.1", "test").status() == 200);
    }

    private Map<String, Object> verifiedUser(String email) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "id-" + email);
        user.put("email", email);
        user.put("firstName", "Test");
        user.put("role", "user");
        user.put("moderationStatus", "approved");
        user.put("verified", true);
        user.put("passwordHash", new PasswordService().encode("motdepasse123"));
        return user;
    }

    @Test
    void alerteNouvelAppareilUneSeuleFois() {
        auth.register(registerBody("appareil@example.com"), "127.0.0.1");
        auth.verifyEmail(mailer.lastVerifyToken);
        Map<String, String> desktop = Map.of("user-agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36");
        Map<String, String> phone = Map.of("user-agent",
                "Mozilla/5.0 (Linux; Android 14; Redmi Note 13) Chrome/120.0 Mobile Safari/537.36");
        // Première connexion : amorçage, pas de fausse alerte.
        assertEquals(200, auth.login(registerBody("appareil@example.com"),
                "127.0.0.1", desktop).status());
        assertEquals(0, mailer.newDeviceAlerts);
        // Appareil inhabituel : une alerte, puis plus jamais pour lui.
        assertEquals(200, auth.login(registerBody("appareil@example.com"),
                "127.0.0.1", phone).status());
        assertEquals(1, mailer.newDeviceAlerts);
        assertEquals(200, auth.login(registerBody("appareil@example.com"),
                "127.0.0.1", phone).status());
        assertEquals(1, mailer.newDeviceAlerts);
    }

    @Test
    void retourApresFinDeSuspensionEmailUneFois() {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "banni1234567");
        user.put("email", "banni@example.com");
        user.put("firstName", "Banni");
        user.put("lang", "es");
        user.put("moderationStatus", "banned");
        user.put("verified", true);
        user.put("bio", "Description assez longue pour dépasser trente caractères.");
        user.put("bannedUntil", java.time.Instant.now().minusSeconds(60).toString());
        user.put("commentOffenses", 3);
        store.save(user);

        assertTrue(auth.expireBan(user));
        assertEquals("approved", user.get("moderationStatus"));
        assertEquals(1, mailer.banReturns);
        // Deuxième passage : plus rien à réactiver, pas de second e-mail.
        assertFalse(auth.expireBan(user));
        assertEquals(1, mailer.banReturns);
    }
}
