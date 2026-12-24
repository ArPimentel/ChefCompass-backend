package com.templateproject.api.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Authentification compatible avec le backend Node (lot 2) :
// mêmes chemins, mêmes réponses JSON, mêmes codes d'erreur pour Angular.
// Sessions opaques révocables (pas JWT) : seul le hash SHA-256 est stocké,
// 90 jours renouvelés à l'usage, 10 sessions max, comme Node.
@Service
public class AuthService {

    public record Result(int status, Map<String, Object> body) {
    }

    static final long SESSION_TTL_MS = 90L * 24 * 60 * 60 * 1000;
    private static final long VERIFY_TTL_MS = 24L * 60 * 60 * 1000;
    private static final long RESET_TTL_MS = 60L * 60 * 1000;
    private static final long RESEND_COOLDOWN_MS = 60_000;

    private final CcUserStore store;
    private final PasswordService passwords;
    private final AuthMailer mailer;
    private final String adminEmail;
    private final String googleClientId;
    private final String recaptchaSecret;
    private final String recaptchaSiteKey;
    private final DeviceService devices;
    private final CcDataStore data;

    // Mêmes champs que /auth/config côté Node (lot 7, comparaison locale).
    @Value("${app.image-moderation.url:}")
    private String imageModerationUrl = "";
    @Value("${app.translation.url:}")
    private String translationUrl = "";
    private final SecureRandom random = new SecureRandom();
    private final Map<String, List<Long>> attempts = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();

    @Autowired
    public AuthService(CcUserStore store, PasswordService passwords, AuthMailer mailer,
                       DeviceService devices, CcDataStore data,
                       @Value("${app.admin.email:}") String adminEmail,
                       @Value("${app.google.client-id:}") String googleClientId,
                       @Value("${app.recaptcha.secret:}") String recaptchaSecret,
                       @Value("${app.recaptcha.site-key:}") String recaptchaSiteKey) {
        this.store = store;
        this.passwords = passwords;
        this.mailer = mailer;
        this.devices = devices == null ? new DeviceService() : devices;
        this.data = data;
        this.adminEmail = adminEmail == null ? "" : adminEmail.trim().toLowerCase();
        this.googleClientId = googleClientId == null ? "" : googleClientId.trim();
        this.recaptchaSecret = recaptchaSecret == null ? "" : recaptchaSecret.trim();
        this.recaptchaSiteKey = recaptchaSiteKey == null ? "" : recaptchaSiteKey.trim();
    }

    // Constructeur de test historique, sans géolocalisation externe.
    public AuthService(CcUserStore store, PasswordService passwords, AuthMailer mailer,
                       String adminEmail, String googleClientId,
                       String recaptchaSecret, String recaptchaSiteKey) {
        this(store, passwords, mailer, new DeviceService(), null, adminEmail,
                googleClientId, recaptchaSecret, recaptchaSiteKey);
    }

    // Constructeur de test avec appareils, sans notifications persistées.
    public AuthService(CcUserStore store, PasswordService passwords, AuthMailer mailer,
                       DeviceService devices,
                       String adminEmail, String googleClientId,
                       String recaptchaSecret, String recaptchaSiteKey) {
        this(store, passwords, mailer, devices, null, adminEmail,
                googleClientId, recaptchaSecret, recaptchaSiteKey);
    }

    // --- Configuration publique ------------------------------------------------

    public Result config() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("emailConfigured", mailer.isConfigured());
        body.put("emailVerificationRequired", true);
        body.put("googleConfigured", !googleClientId.isBlank());
        body.put("googleClientId", googleClientId.isBlank() ? null : googleClientId);
        body.put("recaptchaConfigured", !recaptchaSecret.isBlank());
        body.put("recaptchaSiteKey", recaptchaSiteKey.isBlank() ? null : recaptchaSiteKey);
        body.put("databaseConfigured", store.isDatabaseOk());
        body.put("adminConfigured", !adminEmail.isBlank());
        body.put("imageModerationConfigured",
                imageModerationUrl != null && !imageModerationUrl.isBlank());
        body.put("translationConfigured",
                translationUrl != null && !translationUrl.isBlank());
        body.put("persistence", store.isDatabaseOk() ? "postgres" : "memory");
        return new Result(200, body);
    }

    // --- Inscription + vérification e-mail --------------------------------------

    public Result register(Map<String, Object> input, String ip) {
        if (rateLimited("register:" + ip)) {
            return error(429, "rate-limited");
        }
        String email = normalizeEmail(str(input.get("email")));
        String password = str(input.get("password"));
        List<String> invalid = new ArrayList<>();
        if (!validEmail(email)) {
            invalid.add("email");
        }
        if (password == null || password.length() < 8) {
            invalid.add("password");
        }
        if (!invalid.isEmpty()) {
            Map<String, Object> body = errorBody("invalid-fields");
            body.put("fields", invalid);
            return new Result(400, body);
        }
        if (store.findByEmail(email) != null) {
            Map<String, Object> body = errorBody("email-already-used");
            body.put("fields", List.of("email"));
            return new Result(409, body);
        }
        String captchaError = verifyRecaptcha(str(firstNonNull(input, "recaptchaToken", "captchaToken")), ip);
        if (captchaError != null) {
            Map<String, Object> body = errorBody(captchaError);
            body.put("recaptchaConfigured", true);
            return new Result(400, body);
        }
        if (!mailer.isConfigured()) {
            Map<String, Object> body = errorBody("email-verification-unavailable");
            body.put("message", "Vérifie ton e-mail");
            body.put("accountStatus", "pending_email_verification");
            body.put("emailVerificationRequired", true);
            body.put("emailConfigured", false);
            body.put("verificationEmailSent", false);
            return new Result(503, body);
        }
        Map<String, Object> user = newUser(email, input);
        user.put("passwordHash", passwords.encode(password));
        boolean sent = issueVerification(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("message", "Vérifie ton e-mail");
        body.put("accountStatus", accountStatus(user));
        body.put("role", user.get("role"));
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("verificationEmailSent", sent);
        body.put("emailVerificationRequired", true);
        body.put("emailConfigured", true);
        body.put("recaptchaConfigured", !recaptchaSecret.isBlank());
        body.put("adminNotified", false);
        body.put("adminNotificationChannel", null);
        return new Result(201, body);
    }

    public Result verifyEmail(String rawToken) {
        return verifyEmail(rawToken, Map.of(), null);
    }

    public Result verifyEmail(String rawToken, Map<String, String> headers,
                              Object deviceHints) {
        Map<String, Object> user = findByTokenHash("verify", rawToken);
        if (user == null || number(user.get("verifyExpires")) <= System.currentTimeMillis()) {
            return error(400, "invalid-token");
        }
        if (Boolean.TRUE.equals(user.get("verified"))) {
            Map<String, Object> body = baseVerifiedBody(user);
            body.put("alreadyVerified", true);
            return new Result(200, body);
        }
        user.put("verified", true);
        user.put("emailVerificationRequired", false);
        ensureBootstrapAdmin(user);
        user.put("accountStatus", accountStatus(user));
        if (!store.save(user)) {
            return error(503, "persistence-failed");
        }
        mailer.sendWelcome(user);
        Map<String, Object> body = baseVerifiedBody(user);
        // Session immédiate pour compléter son profil, sauf rejeté/banni.
        if (!"rejected".equals(user.get("moderationStatus")) && !isBanned(user)) {
            body.putAll(sessionPayload(startSession(user, headers, deviceHints, false), user));
        }
        return new Result(200, body);
    }

    public Result resendVerification(Map<String, Object> input, String ip) {
        if (rateLimited("resend:" + ip)) {
            Map<String, Object> body = errorBody("rate-limited");
            body.put("cooldownSeconds", 60);
            return new Result(429, body);
        }
        Map<String, Object> user = store.findByEmail(normalizeEmail(str(input.get("email"))));
        boolean sent = false;
        long cooldownSeconds = 0;
        if (user != null && !Boolean.TRUE.equals(user.get("verified"))) {
            long wait = RESEND_COOLDOWN_MS - (System.currentTimeMillis() - number(user.get("verifyLastSentAt")));
            if (wait > 0) {
                cooldownSeconds = (wait + 999) / 1000;
            } else {
                sent = issueVerification(user);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("message", "Vérifie ton e-mail");
        body.put("verificationEmailSent", sent);
        body.put("cooldownSeconds", cooldownSeconds);
        body.put("emailConfigured", mailer.isConfigured());
        body.put("emailVerificationRequired", true);
        return new Result(200, body);
    }

    // --- Mot de passe oublié ------------------------------------------------------

    public Result forgotPassword(Map<String, Object> input, String ip) {
        if (rateLimited("forgot:" + ip)) {
            return error(429, "rate-limited");
        }
        Map<String, Object> user = store.findByEmail(normalizeEmail(str(input.get("email"))));
        if (user != null) {
            String raw = token();
            user.put("resetTokenHash", hash(raw));
            user.put("resetExpires", System.currentTimeMillis() + RESET_TTL_MS);
            user.put("resetLastSentAt", System.currentTimeMillis());
            if (store.save(user)) {
                mailer.sendPasswordReset(user, raw);
            }
        }
        // Réponse identique que le compte existe ou non.
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("emailConfigured", mailer.isConfigured());
        return new Result(200, body);
    }

    public Result resetPassword(Map<String, Object> input, String ip) {
        if (rateLimited("reset:" + ip)) {
            return error(429, "rate-limited");
        }
        String password = str(input.get("password"));
        Map<String, Object> user = findByTokenHash("reset", str(input.get("token")));
        if (user == null || password == null || password.length() < 8
                || number(user.get("resetExpires")) <= System.currentTimeMillis()) {
            return error(400, "invalid-token-or-password");
        }
        user.put("passwordHash", passwords.encode(password));
        user.put("resetTokenHash", null);
        user.put("resetExpires", 0);
        user.put("sessions", new ArrayList<>());
        user.put("sessionTokenHash", null);
        store.save(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("confirmationEmailSent", mailer.sendPasswordChanged(user));
        return new Result(200, body);
    }

    // Changement de mot de passe depuis le profil connecté : même lien
    // e-mail 1 h que le reset, cooldown 60 s, rollback si l'envoi échoue.
    public Result requestPasswordChange(String authorizationHeader, Map<String, Object> input, String ip) {
        SessionUser state = authenticate(authorizationHeader);
        if (state.user() == null) {
            return error(401, state.expired() ? "session-expired" : "auth-required");
        }
        Map<String, Object> user = state.user();
        expireBan(user);
        if (isBanned(user)) {
            return bannedRefusal(user);
        }
        if (!Boolean.TRUE.equals(user.get("verified"))) {
            return new Result(403, emailVerificationRefusal());
        }
        if (rateLimited("request-password-change:" + user.get("id") + ":" + ip)) {
            return error(429, "rate-limited");
        }
        long cooldownMs = RESEND_COOLDOWN_MS
                - (System.currentTimeMillis() - number(user.get("resetLastSentAt")));
        if (cooldownMs > 0) {
            Map<String, Object> body = errorBody("password-change-email-cooldown");
            body.put("cooldownSeconds", (cooldownMs + 999) / 1000);
            return new Result(429, body);
        }
        if (!mailer.isConfigured()) {
            return error(503, "email-not-configured");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("resetTokenHash", user.get("resetTokenHash"));
        before.put("resetExpires", user.getOrDefault("resetExpires", 0));
        before.put("resetLastSentAt", user.getOrDefault("resetLastSentAt", 0));
        before.put("lang", user.get("lang"));
        if (input.get("lang") != null) {
            user.put("lang", normalizeLang(str(input.get("lang"))));
        }
        String raw = token();
        user.put("resetTokenHash", hash(raw));
        user.put("resetExpires", System.currentTimeMillis() + RESET_TTL_MS);
        user.put("resetLastSentAt", System.currentTimeMillis());
        if (!store.save(user)) {
            user.putAll(before);
            return error(503, "persistence-failed");
        }
        if (!mailer.sendPasswordReset(user, raw)) {
            user.putAll(before);
            store.save(user);
            return error(503, "email-send-failed");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("email", user.get("email"));
        body.put("expiresInMinutes", 60);
        return new Result(200, body);
    }

    // --- Connexion ----------------------------------------------------------------

    public Result login(Map<String, Object> input, String ip, String userAgent) {
        return login(input, ip, Map.of("user-agent", userAgent == null ? "" : userAgent));
    }

    public Result login(Map<String, Object> input, String ip,
                        Map<String, String> headers) {
        String email = normalizeEmail(str(input.get("email")));
        if (rateLimited("login:" + ip + ":" + email)) {
            return error(429, "rate-limited");
        }
        Map<String, Object> user = store.findByEmail(email);
        String stored = user == null ? null : str(user.get("passwordHash"));
        if (user == null || !passwords.matches(str(input.get("password")), stored)) {
            return error(401, "invalid-login");
        }
        expireBan(user);
        Result refusal = loginRefusal(user);
        if (refusal != null) {
            return refusal;
        }
        // Ancien mot de passe scrypt Node : re-hash BCrypt transparent.
        if (passwords.isLegacyScrypt(stored)) {
            user.put("passwordHash", passwords.encode(str(input.get("password"))));
        }
        ensureBootstrapAdmin(user);
        if (input.get("lang") != null) {
            user.put("lang", normalizeLang(str(input.get("lang"))));
        }
        return new Result(200, sessionPayload(
                startSession(user, headers, input.get("deviceHints"), true), user));
    }

    // Google : le ID token est vérifié côté serveur (tokeninfo), et Google
    // ne remplace pas le clic sur le lien e-mail, comme Node.
    public Result googleLogin(Map<String, Object> input, String ip, String userAgent) {
        return googleLogin(input, ip,
                Map.of("user-agent", userAgent == null ? "" : userAgent));
    }

    public Result googleLogin(Map<String, Object> input, String ip,
                              Map<String, String> headers) {
        if (rateLimited("google:" + ip)) {
            return error(429, "rate-limited");
        }
        if (googleClientId.isBlank()) {
            Map<String, Object> body = errorBody("google-not-configured");
            body.put("googleConfigured", false);
            return new Result(501, body);
        }
        String idToken = str(firstNonNull(input, "idToken", "credential", "token"));
        Map<String, Object> profile = verifyGoogleToken(idToken);
        if (profile == null) {
            Map<String, Object> body = errorBody("google-token-invalid");
            body.put("googleConfigured", true);
            return new Result(401, body);
        }
        String email = normalizeEmail(str(profile.get("email")));
        Map<String, Object> user = store.findByEmail(email);
        boolean isNewUser = user == null;
        if (isNewUser) {
            user = newUser(email, profile);
            user.put("passwordHash", null);
            user.put("googleSub", profile.get("sub"));
            issueVerification(user);
        } else {
            expireBan(user);
            Result refusal = loginRefusal(user);
            if (refusal != null && !"email-not-verified".equals(refusal.body().get("error"))) {
                return refusal;
            }
            user.put("googleSub", profile.get("sub"));
            store.save(user);
        }
        if (!Boolean.TRUE.equals(user.get("verified"))) {
            Map<String, Object> body = emailVerificationRefusal();
            body.put("isNewUser", isNewUser);
            body.put("googleConfigured", true);
            body.put("verificationEmailSent", isNewUser && mailer.isConfigured());
            return new Result(403, body);
        }
        ensureBootstrapAdmin(user);
        if (input.get("lang") != null) {
            user.put("lang", normalizeLang(str(input.get("lang"))));
        }
        Map<String, Object> body = sessionPayload(
                startSession(user, headers, input.get("deviceHints"), !isNewUser), user);
        body.put("isNewUser", isNewUser);
        body.put("googleConfigured", true);
        return new Result(200, body);
    }

    // --- Session --------------------------------------------------------------------

    public record SessionUser(Map<String, Object> user, Map<String, Object> session, boolean expired) {
    }

    // Valide un Bearer opaque, renouvelle l'expiration à l'usage (throttlé).
    public SessionUser authenticate(String authorizationHeader) {
        String raw = authorizationHeader == null ? "" : authorizationHeader.replace("Bearer ", "").trim();
        if (raw.isBlank()) {
            return new SessionUser(null, null, false);
        }
        String tokenHash = hash(raw);
        long now = System.currentTimeMillis();
        for (Map<String, Object> user : store.allUsers()) {
            List<Map<String, Object>> sessions = sessionsOf(user);
            for (Map<String, Object> session : sessions) {
                if (!tokenHash.equals(session.get("tokenHash"))) {
                    continue;
                }
                if (number(session.get("expiresAt")) <= now) {
                    removeSession(user, tokenHash);
                    store.save(user);
                    return new SessionUser(null, null, true);
                }
                // La session retournée doit être celle stockée dans l'utilisateur :
                // présence et renouvellement modifient cette même map.
                user.put("sessions", sessions);
                if (number(session.get("expiresAt")) - now < SESSION_TTL_MS - 3_600_000) {
                    session.put("expiresAt", now + SESSION_TTL_MS);
                    session.put("lastSeenAt", now);
                    user.put("lastSeenAt", now);
                    store.save(user);
                }
                ensureBootstrapAdmin(user);
                return new SessionUser(user, session, false);
            }
        }
        return new SessionUser(null, null, false);
    }

    public Result session(String authorizationHeader) {
        SessionUser state = authenticate(authorizationHeader);
        if (state.user() == null) {
            return error(401, state.expired() ? "session-expired" : "auth-required");
        }
        expireBan(state.user());
        if (isBanned(state.user())) {
            return bannedRefusal(state.user());
        }
        if (!Boolean.TRUE.equals(state.user().get("verified"))) {
            return new Result(403, emailVerificationRefusal());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("expiresAt", Instant.ofEpochMilli(number(state.session().get("expiresAt"))).toString());
        body.put("sessionTtlDays", 90);
        body.put("user", sessionUser(state.user()));
        return new Result(200, body);
    }

    public Result logout(String authorizationHeader) {
        SessionUser state = authenticate(authorizationHeader);
        if (state.user() != null) {
            String raw = authorizationHeader.replace("Bearer ", "").trim();
            removeSession(state.user(), hash(raw));
            store.save(state.user());
        }
        return new Result(200, Map.of("ok", true));
    }

    public Result listSessions(String authorizationHeader) {
        return listSessions(authorizationHeader, Map.of());
    }

    // Appareils connectés regroupés par appareil réel, comme Node.
    public synchronized Result listSessions(String authorizationHeader,
                                            Map<String, String> headers) {
        SessionUser state = authenticate(authorizationHeader);
        Result refusal = sessionsRefusal(state);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> user = state.user();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> sessions = validSessions(user, now);
        Map<String, Object> current = currentIn(sessions, state.session());
        boolean idsChanged = devices.ensureIds(sessions,
                () -> token().substring(0, 16));
        int cleaned = devices.pruneUnknown(sessions, current, now);
        user.put("sessions", sessions);
        boolean locationChanged = current != null
                && devices.enrichLocation(user, current,
                        DeviceService.lowerHeaders(headers));
        if ((idsChanged || cleaned > 0 || locationChanged) && !store.save(user)) {
            return error(503, "persistence-failed");
        }
        List<Map<String, Object>> grouped = devices.grouped(sessions, current, now);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("count", grouped.size());
        body.put("sessionCount", sessions.size());
        body.put("cleanedUnknownSessions", cleaned);
        body.put("sessions", grouped);
        return new Result(200, body);
    }

    // Déconnexion du groupe entier de l'appareil visé, jamais le courant.
    public synchronized Result revokeSession(String authorizationHeader, String sessionId) {
        SessionUser state = authenticate(authorizationHeader);
        Result refusal = sessionsRefusal(state);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> user = state.user();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> sessions = validSessions(user, now);
        devices.ensureIds(sessions, () -> token().substring(0, 16));
        Map<String, Object> current = currentIn(sessions, state.session());
        Map<String, Object> target = sessions.stream()
                .filter(session -> sessionId.equals(String.valueOf(session.get("id"))))
                .findFirst().orElse(null);
        if (target == null) {
            return error(404, "session-not-found");
        }
        String targetKey = devices.groupKey(target);
        List<Map<String, Object>> group = sessions.stream()
                .filter(session -> devices.groupKey(session).equals(targetKey)).toList();
        if (group.contains(current)) {
            return error(400, "cannot-revoke-current-session");
        }
        List<Map<String, Object>> kept = sessions.stream()
                .filter(session -> !devices.groupKey(session).equals(targetKey))
                .toList();
        return persistSessions(user, kept, current, group.size(), now);
    }

    // Garde tout le groupe de l'appareil courant, révoque les autres.
    public synchronized Result revokeOtherSessions(String authorizationHeader) {
        SessionUser state = authenticate(authorizationHeader);
        Result refusal = sessionsRefusal(state);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> user = state.user();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> sessions = validSessions(user, now);
        devices.ensureIds(sessions, () -> token().substring(0, 16));
        Map<String, Object> current = currentIn(sessions, state.session());
        String currentKey = current == null ? "" : devices.groupKey(current);
        List<Map<String, Object>> kept = sessions.stream()
                .filter(session -> devices.groupKey(session).equals(currentKey))
                .toList();
        return persistSessions(user, kept, current,
                sessions.size() - kept.size(), now);
    }

    private Result sessionsRefusal(SessionUser state) {
        if (state.user() == null) {
            return error(401, state.expired() ? "session-expired" : "auth-required");
        }
        expireBan(state.user());
        if (isBanned(state.user())) {
            Map<String, Object> body = errorBody("profile-banned");
            body.put("moderationStatus", "banned");
            return new Result(403, body);
        }
        if (!Boolean.TRUE.equals(state.user().get("verified"))) {
            return new Result(403, emailVerificationRefusal());
        }
        return null;
    }

    private List<Map<String, Object>> validSessions(Map<String, Object> user, long now) {
        List<Map<String, Object>> sessions = sessionsOf(user).stream()
                .filter(session -> number(session.get("expiresAt")) > now)
                .toList();
        return new ArrayList<>(sessions.subList(
                Math.max(0, sessions.size() - 10), sessions.size()));
    }

    private Map<String, Object> currentIn(List<Map<String, Object>> sessions,
                                          Map<String, Object> current) {
        if (current == null) {
            return null;
        }
        return sessions.stream()
                .filter(session -> String.valueOf(session.get("tokenHash"))
                        .equals(String.valueOf(current.get("tokenHash"))))
                .findFirst().orElse(null);
    }

    private Result persistSessions(Map<String, Object> user,
                                   List<Map<String, Object>> kept,
                                   Map<String, Object> current,
                                   int revoked, long now) {
        List<Map<String, Object>> before = sessionsOf(user);
        Object beforeHash = user.get("sessionTokenHash");
        user.put("sessions", kept);
        if (current != null && kept.stream().noneMatch(session ->
                String.valueOf(session.get("tokenHash"))
                        .equals(String.valueOf(beforeHash)))) {
            user.put("sessionTokenHash", current.get("tokenHash"));
        }
        if (!store.save(user)) {
            user.put("sessions", before);
            user.put("sessionTokenHash", beforeHash);
            store.save(user);
            return error(503, "persistence-failed");
        }
        List<Map<String, Object>> grouped = devices.grouped(kept, current, now);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("revoked", revoked);
        body.put("count", grouped.size());
        body.put("sessionCount", kept.size());
        body.put("sessions", grouped);
        return new Result(200, body);
    }

    // --- Règles compte : pause, ban, rôles -------------------------------------------

    public boolean isBanned(Map<String, Object> user) {
        if (user == null || !"banned".equals(user.get("moderationStatus"))) {
            return false;
        }
        Object until = user.get("bannedUntil");
        if (until instanceof String text && !text.isBlank()) {
            try {
                return Instant.parse(text).isAfter(Instant.now());
            } catch (Exception ignored) {
                return true;
            }
        }
        return true;
    }

    public boolean isPaused(Map<String, Object> user) {
        return user != null && Boolean.TRUE.equals(user.get("profilePaused"));
    }

    // Fin de ban temporaire : réactivation automatique, notification
    // profile-unbanned et e-mail de retour, comme Node (lot 6).
    public boolean expireBan(Map<String, Object> user) {
        if (user == null || !"banned".equals(user.get("moderationStatus"))) {
            return false;
        }
        Object until = user.get("bannedUntil");
        if (!(until instanceof String text) || text.isBlank()) {
            return false;
        }
        try {
            if (Instant.parse(text).isAfter(Instant.now())) {
                return false;
            }
        } catch (Exception ignored) {
            return false;
        }
        String bio = str(user.get("bio"));
        user.put("moderationStatus",
                bio != null && bio.trim().length() >= 30 && Boolean.TRUE.equals(user.get("verified"))
                        ? "approved" : "pending");
        user.put("bannedUntil", null);
        user.put("banReason", null);
        user.put("bannedAt", null);
        user.put("commentOffenses", 0);
        user.put("commentMutedUntil", null);
        user.put("lastCommentOffenseAt", null);
        user.put("accountStatus", accountStatus(user));
        if (!store.save(user)) {
            return false;
        }
        notifyUnbanned(user);
        try {
            mailer.sendBanReturn(user);
        } catch (Exception ignored) {
            // E-mail best-effort : la réactivation ne doit jamais échouer.
        }
        return true;
    }

    private void notifyUnbanned(Map<String, Object> user) {
        if (data == null || user.get("id") == null) {
            return;
        }
        Map<String, Object> notification = new LinkedHashMap<>();
        notification.put("id", token().substring(0, 16));
        notification.put("userId", String.valueOf(user.get("id")));
        notification.put("type", "profile-unbanned");
        notification.put("read", false);
        notification.put("createdAt", Instant.now().toString());
        data.save("cc_notifications", notification);
    }

    public String accountStatus(Map<String, Object> user) {
        if ("banned".equals(user.get("moderationStatus"))) {
            return "banned";
        }
        if (isPaused(user)) {
            return "paused";
        }
        if (!Boolean.TRUE.equals(user.get("verified"))) {
            return "pending_email_verification";
        }
        return switch (String.valueOf(user.get("moderationStatus"))) {
            case "approved" -> "approved";
            case "rejected" -> "rejected";
            default -> "pending_admin_moderation";
        };
    }

    // ADMIN_EMAIL devient admin seulement après vérification e-mail.
    public boolean ensureBootstrapAdmin(Map<String, Object> user) {
        if (user == null || adminEmail.isBlank() || !adminEmail.equals(user.get("email"))
                || !Boolean.TRUE.equals(user.get("verified")) || isBanned(user)) {
            return false;
        }
        boolean changed = !"admin".equals(user.get("role"))
                || !"approved".equals(user.get("moderationStatus"));
        user.put("role", "admin");
        user.put("moderationStatus", "approved");
        user.put("emailVerificationRequired", false);
        user.put("accountStatus", "approved");
        if (changed) {
            store.save(user);
        }
        return changed;
    }

    // --- Interne ----------------------------------------------------------------------

    private Map<String, Object> newUser(String email, Map<String, Object> input) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", token().substring(0, 12));
        user.put("email", email);
        user.put("firstName", cut(str(input.get("firstName")), 60));
        user.put("lastName", cut(str(input.get("lastName")), 60));
        user.put("role", email.equals(adminEmail) ? "admin" : "user");
        user.put("moderationStatus", "pending");
        user.put("createdAt", Instant.now().toString());
        user.put("verified", false);
        user.put("emailVerificationRequired", true);
        user.put("accountStatus", "pending_email_verification");
        user.put("verifyTokenHash", null);
        user.put("verifyExpires", 0);
        user.put("verifyLastSentAt", 0);
        user.put("lang", normalizeLang(str(input.get("lang"))));
        return user;
    }

    public boolean isAdminEmail(String email) {
        return !adminEmail.isBlank() && adminEmail.equals(normalizeEmail(email));
    }

    // Création d'un compte par l'admin : même lien de vérification.
    public boolean issueVerificationEmail(Map<String, Object> user) {
        return issueVerification(user);
    }

    // Token brut envoyé par e-mail seulement, hash stocké, 24 h.
    // Les 3 derniers liens restent valables, comme Node.
    private boolean issueVerification(Map<String, Object> user) {
        String raw = token();
        List<String> previous = new ArrayList<>();
        if (user.get("verifyTokenHash") instanceof String old) {
            previous.add(old);
        }
        if (user.get("verifyTokenHashes") instanceof List<?> list) {
            list.forEach(item -> previous.add(String.valueOf(item)));
        }
        String tokenHash = hash(raw);
        List<String> hashes = new ArrayList<>();
        hashes.add(tokenHash);
        for (String old : previous) {
            if (!hashes.contains(old) && hashes.size() < 3) {
                hashes.add(old);
            }
        }
        user.put("verifyTokenHash", tokenHash);
        user.put("verifyTokenHashes", hashes);
        user.put("verifyExpires", System.currentTimeMillis() + VERIFY_TTL_MS);
        user.put("verifyLastSentAt", System.currentTimeMillis());
        user.put("emailVerificationRequired", true);
        user.put("accountStatus", accountStatus(user));
        // Persister avant d'envoyer : jamais un lien non enregistré.
        if (!store.save(user)) {
            return false;
        }
        return mailer.sendVerification(user, raw);
    }

    private String startSession(Map<String, Object> user,
                                Map<String, String> headers, Object suppliedHints,
                                boolean alertOnNewDevice) {
        String raw = token();
        long now = System.currentTimeMillis();
        Map<String, String> cleanHeaders = DeviceService.lowerHeaders(headers);
        List<Map<String, Object>> sessions = validSessions(user, now);
        devices.ensureIds(sessions, () -> token().substring(0, 16));
        Map<String, Object> hints = devices.clientHints(cleanHeaders, suppliedHints);
        String userAgent = cut(cleanHeaders.getOrDefault("user-agent", ""), 300);
        Map<String, Object> unusual = rememberDevice(user, sessions, userAgent, hints, now,
                alertOnNewDevice);
        Map<String, Object> session = new LinkedHashMap<>();
        session.put("id", token().substring(0, 16));
        session.put("tokenHash", hash(raw));
        session.put("expiresAt", now + SESSION_TTL_MS);
        session.put("createdAt", now);
        session.put("lastSeenAt", now);
        session.put("userAgent", userAgent);
        session.put("deviceHints", hints);
        session.put("location", devices.approxLocation(cleanHeaders));
        sessions.add(session);
        while (sessions.size() > 10) {
            sessions.remove(0);
        }
        user.put("sessions", sessions);
        user.put("sessionTokenHash", hash(raw));
        user.put("lastSeenAt", now);
        devices.enrichLocation(user, session, cleanHeaders);
        store.save(user);
        // Alerte e-mail seulement appareil inhabituel, une seule fois par
        // appareil (déjà enregistré avant l'envoi). Échec = connexion quand même.
        if (unusual != null && mailer.isConfigured()) {
            unusual.put("locationLabel", locationLabel(session, user));
            unusual.put("at", now);
            try {
                mailer.sendNewDevice(user, unusual);
            } catch (Exception ignored) {
                // Alerte best-effort, jamais bloquante.
            }
        }
        return raw;
    }

    private String locationLabel(Map<String, Object> session, Map<String, Object> user) {
        if (!(session.get("location") instanceof Map<?, ?> location)) {
            return "";
        }
        String city = str(location.get("city"));
        String country = str(location.get("country")).toUpperCase();
        String countryName = "";
        if (country.matches("[A-Z]{2}")) {
            try {
                countryName = new java.util.Locale("", country)
                        .getDisplayCountry(java.util.Locale.forLanguageTag(
                                EmailDesign.normalizeLang(user.get("lang"))));
            } catch (Exception ignored) {
                countryName = country;
            }
        }
        return java.util.stream.Stream.of(city, countryName)
                .filter(value -> value != null && !value.isBlank())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    // Appareils connus : empreinte stable sans version, hash seulement.
    // Retourne les détails à alerter si l'appareil est inhabituel (lot 6) :
    // jamais à l'amorçage (première connexion / liste vide), comme Node.
    private Map<String, Object> rememberDevice(Map<String, Object> user,
                                List<Map<String, Object>> sessions,
                                String userAgent, Map<String, Object> hints, long now,
                                boolean alertOnNewDevice) {
        List<Map<String, Object>> known = new ArrayList<>();
        if (user.get("knownDevices") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((key, value) -> copy.put(String.valueOf(key), value));
                    known.add(copy);
                }
            }
        }
        boolean seeding = known.isEmpty();
        if (seeding) {
            for (Map<String, Object> session : sessions) {
                String key = fingerprint(devices.describe(
                        session.get("userAgent"), session.get("deviceHints")));
                if (!key.isBlank() && known.stream().noneMatch(
                        item -> key.equals(item.get("key")))) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("key", key);
                    item.put("firstSeenAt", session.getOrDefault("createdAt", now));
                    item.put("lastSeenAt", session.getOrDefault("lastSeenAt", now));
                    known.add(item);
                }
            }
        }
        Map<String, Object> described = devices.describe(userAgent, hints);
        String key = fingerprint(described);
        boolean unusual = !key.isBlank() && !seeding && alertOnNewDevice
                && known.stream().noneMatch(item -> key.equals(item.get("key")));
        if (!key.isBlank()) {
            Map<String, Object> found = known.stream()
                    .filter(item -> key.equals(item.get("key")))
                    .findFirst().orElse(null);
            if (found != null) {
                found.put("lastSeenAt", now);
            } else {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", key);
                item.put("firstSeenAt", now);
                item.put("lastSeenAt", now);
                known.add(item);
            }
        }
        known.sort((a, b) -> Long.compare(number(b.get("lastSeenAt")),
                number(a.get("lastSeenAt"))));
        user.put("knownDevices", known.stream().limit(20).toList());
        if (!unusual) {
            return null;
        }
        Map<String, String> labels = EmailDesign.newDeviceLabels(
                EmailDesign.normalizeLang(user.get("lang")));
        String deviceName = str(described.get("model"));
        if (deviceName.isBlank()) {
            deviceName = str(described.get("brand"));
        }
        if (deviceName.isBlank()) {
            deviceName = labels.getOrDefault(str(described.get("device")), "");
        }
        String os = str(described.get("os"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("deviceLabel", os.isBlank() ? deviceName : deviceName + " · " + os);
        details.put("browser", str(described.get("browser")));
        return details;
    }

    private String fingerprint(Map<String, Object> described) {
        if ("unknown".equals(described.get("device"))
                || ("Browser".equals(described.get("browser"))
                        && String.valueOf(described.getOrDefault("os", "")).isBlank()
                        && String.valueOf(described.getOrDefault("model", "")).isBlank())) {
            return "";
        }
        return hash(String.join("|", String.valueOf(described.get("device")),
                String.valueOf(described.getOrDefault("os", "")),
                String.valueOf(described.get("browser")),
                String.valueOf(described.getOrDefault("model", "")).toLowerCase()));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> sessionsOf(Map<String, Object> user) {
        List<Map<String, Object>> sessions = new ArrayList<>();
        if (user.get("sessions") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    sessions.add(new LinkedHashMap<>((Map<String, Object>) map));
                }
            }
        } else if (user.get("sessionTokenHash") instanceof String legacy) {
            Map<String, Object> session = new LinkedHashMap<>();
            session.put("id", token().substring(0, 16));
            session.put("tokenHash", legacy);
            session.put("expiresAt", System.currentTimeMillis() + SESSION_TTL_MS);
            session.put("createdAt", System.currentTimeMillis());
            sessions.add(session);
        }
        return sessions;
    }

    private void removeSession(Map<String, Object> user, String tokenHash) {
        List<Map<String, Object>> kept = new ArrayList<>();
        for (Map<String, Object> session : sessionsOf(user)) {
            if (!tokenHash.equals(session.get("tokenHash"))) {
                kept.add(session);
            }
        }
        user.put("sessions", kept);
        if (tokenHash.equals(user.get("sessionTokenHash"))) {
            user.put("sessionTokenHash", null);
        }
    }

    private Map<String, Object> sessionPayload(String raw, Map<String, Object> user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", raw);
        body.put("expiresAt", Instant.ofEpochMilli(System.currentTimeMillis() + SESSION_TTL_MS).toString());
        body.put("sessionTtlDays", 90);
        body.put("user", sessionUser(user));
        return body;
    }

    private Map<String, Object> sessionUser(Map<String, Object> user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", user.get("id"));
        out.put("email", user.get("email"));
        out.put("role", user.get("role"));
        out.put("moderationStatus", user.get("moderationStatus"));
        out.put("profilePaused", isPaused(user));
        out.put("accountStatus", accountStatus(user));
        out.put("verified", Boolean.TRUE.equals(user.get("verified")));
        return out;
    }

    private Map<String, Object> baseVerifiedBody(Map<String, Object> user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("verified", true);
        body.put("role", user.get("role"));
        body.put("accountStatus", accountStatus(user));
        body.put("moderationStatus", user.get("moderationStatus"));
        return body;
    }

    private Result loginRefusal(Map<String, Object> user) {
        if (isBanned(user)) {
            return bannedRefusal(user);
        }
        if ("rejected".equals(user.get("moderationStatus"))) {
            Map<String, Object> body = errorBody("profile-rejected");
            body.put("moderationStatus", "rejected");
            return new Result(403, body);
        }
        if (!Boolean.TRUE.equals(user.get("verified"))) {
            return new Result(403, emailVerificationRefusal());
        }
        return null;
    }

    private Result bannedRefusal(Map<String, Object> user) {
        Map<String, Object> body = errorBody("profile-banned");
        body.put("moderationStatus", "banned");
        body.put("bannedUntil", user.get("bannedUntil"));
        body.put("banReason", user.getOrDefault("banReason", ""));
        return new Result(403, body);
    }

    private Map<String, Object> emailVerificationRefusal() {
        Map<String, Object> body = errorBody("email-not-verified");
        body.put("message", "Vérifie ton e-mail");
        body.put("accountStatus", "pending_email_verification");
        body.put("emailVerificationRequired", true);
        return body;
    }

    private Map<String, Object> findByTokenHash(String kind, String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return null;
        }
        String tokenHash = hash(rawToken);
        for (Map<String, Object> user : store.allUsers()) {
            if ("verify".equals(kind)) {
                if (tokenHash.equals(user.get("verifyTokenHash"))) {
                    return user;
                }
                if (user.get("verifyTokenHashes") instanceof List<?> list
                        && list.stream().anyMatch(tokenHash::equals)) {
                    return user;
                }
            } else if (tokenHash.equals(user.get("resetTokenHash"))) {
                return user;
            }
        }
        return null;
    }

    // reCAPTCHA : non configuré = ok, configuré = fail-closed, comme Node.
    private String verifyRecaptcha(String tokenValue, String ip) {
        if (recaptchaSecret.isBlank()) {
            return null;
        }
        if (tokenValue == null || tokenValue.isBlank()) {
            return "recaptcha-required";
        }
        try {
            String form = "secret=" + URLEncoder.encode(recaptchaSecret, StandardCharsets.UTF_8)
                    + "&response=" + URLEncoder.encode(tokenValue, StandardCharsets.UTF_8)
                    + (ip == null ? "" : "&remoteip=" + URLEncoder.encode(ip, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("https://www.google.com/recaptcha/api/siteverify"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            String response = http.send(request, HttpResponse.BodyHandlers.ofString()).body();
            return response.contains("\"success\": true") || response.contains("\"success\":true")
                    ? null : "recaptcha-failed";
        } catch (Exception e) {
            return "recaptcha-unreachable";
        }
    }

    private Map<String, Object> verifyGoogleToken(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create("https://oauth2.googleapis.com/tokeninfo?id_token="
                    + URLEncoder.encode(idToken, StandardCharsets.UTF_8));
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> data = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(response.body(), Map.class);
            boolean emailVerified = Boolean.TRUE.equals(data.get("email_verified"))
                    || "true".equals(String.valueOf(data.get("email_verified")));
            long exp = Long.parseLong(String.valueOf(data.getOrDefault("exp", "0")));
            boolean valid = googleClientId.equals(data.get("aud"))
                    && ("accounts.google.com".equals(data.get("iss"))
                    || "https://accounts.google.com".equals(data.get("iss")))
                    && exp * 1000 > System.currentTimeMillis()
                    && str(data.get("email")) != null && str(data.get("email")).contains("@")
                    && emailVerified;
            if (!valid) {
                return null;
            }
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("email", normalizeEmail(str(data.get("email"))));
            profile.put("sub", data.get("sub"));
            profile.put("firstName", cut(str(data.get("given_name")), 60));
            profile.put("lastName", cut(str(data.get("family_name")), 60));
            return profile;
        } catch (Exception e) {
            return null;
        }
    }

    // 20 tentatives / 10 minutes par clé, comme Node.
    private boolean rateLimited(String key) {
        long now = System.currentTimeMillis();
        List<Long> list = attempts.computeIfAbsent(key, k -> new ArrayList<>());
        synchronized (list) {
            list.removeIf(time -> now - time >= 600_000);
            list.add(now);
            return list.size() > 20;
        }
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Result error(int status, String code) {
        return new Result(status, errorBody(code));
    }

    private Map<String, Object> errorBody(String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        return body;
    }

    private String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    private boolean validEmail(String email) {
        return email != null && email.length() <= 254 && email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    }

    private String normalizeLang(String lang) {
        return List.of("fr", "en", "es").contains(lang) ? lang : "fr";
    }

    private Object firstNonNull(Map<String, Object> input, String... keys) {
        for (String key : keys) {
            if (input.get(key) != null) {
                return input.get(key);
            }
        }
        return null;
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String cut(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0;
    }
}
