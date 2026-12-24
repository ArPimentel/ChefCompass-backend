package com.templateproject.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Admin et modération (lot 5) : mêmes chemins, réponses et erreurs que Node.
// Rôles vérifiés ici, côté serveur, sur chaque action. Le modérateur ne voit
// que la file de modération ; le reste exige un admin, et les envois/contenus
// exigent une vraie session admin (pas seulement le jeton technique).
@Service
public class AdminService {

    private static final List<String> LANGS = List.of("fr", "en", "es");
    private static final List<String> BULK_FIELDS = List.of(
            "recipe_type", "country_of_origin", "difficulty", "prep_time", "cook_time",
            "price", "moderationStatus", "allergens", "diet", "tags");
    private static final List<String> IMPORT_FIELDS = List.of(
            "id", "recipe_name", "description", "recipe_type", "country_of_origin",
            "difficulty", "prep_time", "cook_time", "price", "servings", "allergens",
            "diet", "tags", "ingredients", "steps", "moderationStatus", "imgUrl");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final MemberSupport support;
    private final SocialService social;
    private final DeletionRequestService deletions;
    private final AccountService account;
    private final PasswordService passwords;
    private final RecipeValidation recipeValidation;
    private final String frontendBaseUrl;
    private final String adminToken;
    private final ObjectMapper mapper = new ObjectMapper();

    private record Access(Map<String, Object> session, boolean admin,
                          boolean moderator, boolean tokenAdmin) {
    }

    @Autowired
    public AdminService(MemberSupport support, SocialService social,
                        DeletionRequestService deletions, AccountService account,
                        PasswordService passwords, RecipeValidation recipeValidation,
                        @Value("${app.frontend.base-url:https://chef-compass.fr}") String frontendBaseUrl,
                        @Value("${app.admin.token:}") String adminToken) {
        this.support = support;
        this.social = social;
        this.deletions = deletions;
        this.account = account;
        this.passwords = passwords;
        this.recipeValidation = recipeValidation;
        this.frontendBaseUrl = frontendBaseUrl == null ? "https://chef-compass.fr"
                : frontendBaseUrl.replaceAll("/$", "");
        this.adminToken = adminToken == null ? "" : adminToken.trim();
    }

    // --- Accès ---------------------------------------------------------------------

    private Access access(String authorization, String tokenHeader) {
        Map<String, Object> session = support.auth.authenticate(authorization).user();
        if (session != null) {
            expireBan(session);
        }
        boolean tokenAdmin = !adminToken.isBlank() && tokenHeader != null
                && MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8),
                        tokenHeader.trim().getBytes(StandardCharsets.UTF_8));
        boolean admin = tokenAdmin || (session != null && verified(session)
                && "admin".equals(session.get("role"))
                && "approved".equals(session.get("moderationStatus")));
        boolean moderator = tokenAdmin || admin || (session != null && verified(session)
                && "moderator".equals(session.get("role"))
                && "approved".equals(session.get("moderationStatus")));
        return new Access(session, admin, moderator, tokenAdmin);
    }

    private MemberSupport.Result requireModerator(Access access) {
        if (access.moderator()) {
            return null;
        }
        return support.error(access.session() == null ? 401 : 403,
                "moderator-or-admin-required");
    }

    private MemberSupport.Result requireAdmin(Access access) {
        MemberSupport.Result refusal = requireModerator(access);
        if (refusal != null) {
            return refusal;
        }
        return access.admin() ? null : support.error(403, "admin-required");
    }

    private MemberSupport.Result requireAdminSession(Access access) {
        MemberSupport.Result refusal = requireModerator(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> session = access.session();
        return session != null && verified(session) && "admin".equals(session.get("role"))
                && "approved".equals(session.get("moderationStatus"))
                ? null : support.error(403, "admin-session-required");
    }

    public synchronized MemberSupport.Result unknown(String authorization, String token) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireModerator(access);
        return refusal != null ? refusal : support.error(404, "not-found");
    }

    // --- Membres ---------------------------------------------------------------------

    public synchronized MemberSupport.Result users(String authorization, String token) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> user : support.users.allUsers()) {
            expireBan(user);
            Map<String, Object> row = adminProfile(user);
            row.put("email", user.get("email"));
            row.put("role", user.get("role"));
            row.put("createdAt", user.get("createdAt"));
            row.put("verified", verified(user));
            row.put("accountStatus", support.auth.accountStatus(user));
            row.put("banReason", user.getOrDefault("banReason", ""));
            row.put("bannedUntil", user.get("bannedUntil"));
            row.put("commentOffenses", number(user.get("commentOffenses")));
            row.put("commentMutedUntil", commentMutedUntil(user));
            out.add(row);
        }
        return new MemberSupport.Result(200, out);
    }

    public synchronized MemberSupport.Result createUser(
            String authorization, String token, Map<String, Object> input) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        String email = normalizeEmail(text(input.get("email")));
        String password = text(input.get("password"));
        if (!validEmail(email) || password.length() < 8) {
            return support.error(400, "invalid-fields");
        }
        if (support.users.findByEmail(email) != null) {
            return support.error(409, "email-already-used");
        }
        Map<String, Object> user = baseUser(email, input);
        user.put("role", support.auth.isAdminEmail(email) ? "admin" : "user");
        user.put("passwordHash", passwords.encode(password));
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        boolean sent = support.auth.issueVerificationEmail(user);
        Map<String, Object> body = support.okBody();
        body.put("id", user.get("id"));
        body.put("email", email);
        body.put("role", user.get("role"));
        body.put("verificationEmailSent", sent);
        return new MemberSupport.Result(201, body);
    }

    public synchronized MemberSupport.Result createTestProfile(
            String authorization, String token, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        String email = normalizeEmail(text(input.get("email")));
        String domain = email.contains("@") ? email.substring(email.indexOf('@') + 1) : "";
        boolean testDomain = List.of("example.com", "example.org", "example.net").contains(domain)
                || domain.matches(".*\\.(test|invalid|example)$");
        String firstName = support.cleanText(input.get("firstName"), 60);
        if (!validEmail(email) || !testDomain || support.auth.isAdminEmail(email)) {
            Map<String, Object> body = support.errorBody("test-email-required");
            body.put("fields", List.of("email"));
            return new MemberSupport.Result(400, body);
        }
        String password = text(input.get("password"));
        if (firstName.isBlank() || password.length() < 8) {
            Map<String, Object> body = support.errorBody("invalid-fields");
            body.put("fields", List.of(firstName.isBlank() ? "firstName" : "password"));
            return new MemberSupport.Result(400, body);
        }
        if (support.users.findByEmail(email) != null) {
            Map<String, Object> body = support.errorBody("email-already-used");
            body.put("fields", List.of("email"));
            return new MemberSupport.Result(409, body);
        }
        boolean approve = Boolean.TRUE.equals(input.get("approve"));
        String specialty = support.cleanText(input.get("specialty"), 80);
        Map<String, Object> user = baseUser(email, input);
        user.put("firstName", firstName);
        String lastName = support.cleanText(input.getOrDefault("lastName", "Test"), 60);
        user.put("lastName", lastName.isBlank() ? "Test" : lastName);
        user.put("role", "user");
        user.put("moderationStatus", approve ? "approved" : "pending");
        user.put("passwordHash", passwords.encode(password));
        user.put("verified", true);
        user.put("emailVerificationRequired", false);
        user.put("accountStatus", approve ? "approved" : "pending_admin_moderation");
        String bio = support.cleanText(input.get("bio"), 500);
        user.put("bio", bio.isBlank()
                ? "Profil de test Chefs’ Compass, créé par l’admin pour dépanner et tester le site."
                : bio);
        user.put("specialties", specialty.isBlank() ? List.of("Cuisine de test") : List.of(specialty));
        user.put("isTestProfile", true);
        user.put("testProfileCreatedAt", Instant.now().toString());
        user.put("testProfileCreatedBy", access.session() == null
                ? "admin-token" : access.session().get("id"));
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("id", user.get("id"));
        body.put("email", email);
        body.put("isTestProfile", true);
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("verificationEmailSent", false);
        return new MemberSupport.Result(201, body);
    }

    public synchronized MemberSupport.Result changeRole(
            String authorization, String token, String userId, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        String role = text(input.get("role"));
        if (!List.of("user", "moderator", "admin").contains(role)) {
            return support.error(400, "invalid-role");
        }
        if ("admin".equals(target.get("role")) && !"admin".equals(role)
                && (access.session() == null
                        || !text(target.get("id")).equals(text(access.session().get("id"))))) {
            return support.error(403, "cannot-demote-admin");
        }
        if (access.session() != null
                && text(target.get("id")).equals(text(access.session().get("id")))
                && !"admin".equals(role)) {
            return support.error(400, "cannot-demote-self");
        }
        target.put("role", role);
        if (!"user".equals(role)) {
            target.put("moderationStatus", "approved");
        }
        if (!support.users.save(target)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.publicData.publicProfile(target);
        body.put("email", target.get("email"));
        body.put("role", target.get("role"));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result banOrUnban(
            String authorization, String token, String userId, boolean ban,
            Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        if (access.session() != null
                && text(target.get("id")).equals(text(access.session().get("id")))) {
            return support.error(400, "cannot-ban-self");
        }
        if (ban) {
            if ("admin".equals(target.get("role"))
                    || support.auth.isAdminEmail(text(target.get("email")))) {
                return support.error(400, "cannot-ban-admin");
            }
            String reason = support.cleanText(
                    input.get("reason") != null ? input.get("reason") : input.get("motif"), 500);
            if (reason.length() < 3) {
                Map<String, Object> body = support.errorBody("ban-reason-required");
                body.put("fields", List.of("reason"));
                return new MemberSupport.Result(400, body);
            }
            Object rawDays = input.get("durationDays");
            Integer days = rawDays == null && !input.containsKey("durationDays") ? 7
                    : rawDays == null || "permanent".equals(rawDays)
                            || Boolean.TRUE.equals(input.get("permanent")) ? null
                    : rawDays instanceof Number number ? number.intValue() : -1;
            if (days != null && !List.of(1, 7, 30).contains(days)) {
                Map<String, Object> body = support.errorBody("invalid-ban-duration");
                body.put("fields", List.of("durationDays"));
                return new MemberSupport.Result(400, body);
            }
            target.put("moderationStatus", "banned");
            target.put("accountStatus", "banned");
            target.put("banReason", reason);
            target.put("bannedAt", Instant.now().toString());
            target.put("bannedUntil", days == null ? null
                    : Instant.now().plusSeconds(days * 86400L).toString());
            target.put("sessions", new ArrayList<>());
            target.put("sessionTokenHash", null);
            if (!support.users.save(target)) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("banReason", reason);
            fields.put("bannedUntil", target.get("bannedUntil"));
            support.notify(text(target.get("id")), "profile-banned", fields);
            String lang = lang(target);
            boolean emailSent = sendTemplate(target, "banned", Map.of(
                    "motif", reason,
                    "date_fin", target.get("bannedUntil") == null
                            ? permanentEnd(lang) : formatDate(text(target.get("bannedUntil")), lang),
                    "duree", durationText(days, lang),
                    "lien", frontendBaseUrl + "/?lang=" + lang));
            Map<String, Object> body = support.okBody();
            body.put("id", target.get("id"));
            body.put("moderationStatus", "banned");
            body.put("accountStatus", "banned");
            body.put("banReason", reason);
            body.put("bannedUntil", target.get("bannedUntil"));
            body.put("emailSent", emailSent);
            return new MemberSupport.Result(200, body);
        }
        expireBan(target);
        if (!support.auth.isBanned(target)) {
            Map<String, Object> body = support.errorBody("not-banned");
            body.put("moderationStatus", target.get("moderationStatus"));
            return new MemberSupport.Result(409, body);
        }
        target.put("moderationStatus", validBio(target) && verified(target)
                ? "approved" : "pending");
        target.put("bannedUntil", null);
        target.put("banReason", null);
        target.put("bannedAt", null);
        target.put("commentOffenses", 0);
        target.put("commentMutedUntil", null);
        target.put("lastCommentOffenseAt", null);
        target.put("accountStatus", support.auth.accountStatus(target));
        if (!support.users.save(target)) {
            return support.error(503, "persistence-failed");
        }
        support.notify(text(target.get("id")), "profile-unbanned", Map.of());
        boolean emailSent = sendTemplate(target, "unbanned",
                Map.of("lien", frontendBaseUrl + "/?lang=" + lang(target)));
        Map<String, Object> body = support.okBody();
        body.put("id", target.get("id"));
        body.put("moderationStatus", target.get("moderationStatus"));
        body.put("accountStatus", target.get("accountStatus"));
        body.put("emailSent", emailSent);
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result pauseOrResume(
            String authorization, String token, String userId, boolean pause) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        if (access.session() != null
                && text(target.get("id")).equals(text(access.session().get("id")))) {
            return support.error(400, "cannot-pause-self");
        }
        if ("admin".equals(target.get("role"))
                || support.auth.isAdminEmail(text(target.get("email")))) {
            return support.error(400, "cannot-pause-admin");
        }
        target.put("profilePaused", pause);
        target.put("pausedAt", pause ? Instant.now().toString() : null);
        if (pause) {
            target.put("sessions", new ArrayList<>());
            target.put("sessionTokenHash", null);
        }
        target.put("accountStatus", support.auth.accountStatus(target));
        if (!support.users.save(target)) {
            return support.error(503, "persistence-failed");
        }
        support.notify(text(target.get("id")), pause ? "profile-paused" : "profile-resumed",
                Map.of());
        Map<String, Object> body = support.okBody();
        body.put("id", target.get("id"));
        body.put("profilePaused", pause);
        body.put("moderationStatus", target.get("moderationStatus"));
        body.put("accountStatus", target.get("accountStatus"));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result deleteUser(
            String authorization, String token, String userId, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        if ("admin".equals(target.get("role"))
                && (access.session() == null
                        || !text(target.get("id")).equals(text(access.session().get("id"))))) {
            return support.error(403, "cannot-delete-admin");
        }
        if (access.session() != null
                && text(target.get("id")).equals(text(access.session().get("id")))) {
            return support.error(400, "cannot-delete-self");
        }
        Object reason = input.get("reason") != null ? input.get("reason") : input.get("motif");
        return deletions.request(requester(access),
                List.of(Map.of("type", "user", "id", userId)), reason);
    }

    public synchronized MemberSupport.Result deletePhoto(
            String authorization, String token, String userId) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdmin(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        if (access.session() != null
                && text(target.get("id")).equals(text(access.session().get("id")))) {
            return support.error(400, "cannot-remove-own-photo");
        }
        if ("admin".equals(target.get("role"))
                || support.auth.isAdminEmail(text(target.get("email")))) {
            return support.error(400, "cannot-remove-admin-photo");
        }
        return deletions.request(requester(access),
                List.of(Map.of("type", "photo", "id", userId)), null);
    }

    public synchronized MemberSupport.Result editReview(
            String authorization, String token, String reviewId, Map<String, Object> input) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> review = findRow("cc_reviews", reviewId);
        if (review == null) {
            return support.error(404, "not-found");
        }
        if (input.containsKey("rating")) {
            double rating = input.get("rating") instanceof Number number
                    ? number.doubleValue() : Double.NaN;
            if (!(rating == 0 || (rating >= 0.5 && rating <= 5
                    && rating * 2 == Math.rint(rating * 2)))) {
                Map<String, Object> body = support.errorBody("invalid-rating");
                body.put("fields", List.of("rating"));
                return new MemberSupport.Result(400, body);
            }
            review.put("rating", rating == Math.rint(rating) ? (long) rating : rating);
        }
        Object rawText = input.containsKey("content") ? input.get("content")
                : input.containsKey("comment") ? input.get("comment") : input.get("text");
        if (rawText != null) {
            String content = support.cleanText(rawText, 1000);
            if (content.length() < 2) {
                Map<String, Object> body = support.errorBody("comment-too-short");
                body.put("fields", List.of("comment"));
                return new MemberSupport.Result(400, body);
            }
            review.put("comment", content);
            review.put("content", content);
        }
        review.put("editedByAdminAt", Instant.now().toString());
        if (!support.data.save("cc_reviews", review)) {
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(200,
                support.publicComment(review, support.usersById()));
    }

    // --- Messages, annonce, e-mail type ------------------------------------------------

    public synchronized MemberSupport.Result messageUser(
            String authorization, String token, String userId, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdminSession(access);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> target = userById(userId);
        if (target == null) {
            return support.error(404, "not-found");
        }
        if (text(target.get("id")).equals(text(access.session().get("id")))) {
            return support.error(400, "invalid-recipient");
        }
        expireBan(target);
        if ("admin".equals(target.get("role")) || !verified(target)
                || support.auth.isBanned(target) || support.auth.isPaused(target)
                || !"approved".equals(target.get("moderationStatus"))) {
            return support.error(403, "recipient-unavailable");
        }
        String messageText = support.cleanText(
                input.get("text") != null ? input.get("text") : input.get("message"), 2000);
        if (messageText.isBlank()) {
            Map<String, Object> body = support.errorBody("message-empty");
            body.put("fields", List.of("text"));
            return new MemberSupport.Result(400, body);
        }
        String mode = text(input.getOrDefault("mode", "chat"));
        String channel = text(input.getOrDefault("channel", "site"));
        if (!List.of("chat", "notification").contains(mode)) {
            Map<String, Object> body = support.errorBody("invalid-mode");
            body.put("fields", List.of("mode"));
            return new MemberSupport.Result(400, body);
        }
        if (!List.of("site", "email", "both").contains(channel)) {
            Map<String, Object> body = support.errorBody("invalid-channel");
            body.put("fields", List.of("channel"));
            return new MemberSupport.Result(400, body);
        }
        Map<String, Object> message = null;
        Map<String, Object> notification = null;
        if (!"email".equals(channel)) {
            if ("chat".equals(mode)) {
                message = social.adminMessage(access.session(), target, messageText,
                        Boolean.TRUE.equals(input.get("replyable")), false);
                if (message == null) {
                    return support.error(503, "persistence-failed");
                }
            } else {
                notification = social.adminNotifyOnly(access.session(), target, messageText);
                if (notification == null) {
                    return support.error(503, "persistence-failed");
                }
            }
        }
        boolean emailSent = !"site".equals(channel) && sendTemplate(target, "announcement",
                Map.of("annonce", messageText,
                        "lien", frontendBaseUrl + "/community?lang=" + lang(target)));
        Map<String, Object> body = support.okBody();
        body.put("mode", mode);
        body.put("channel", channel);
        body.put("emailSent", emailSent);
        body.put("replyable", "chat".equals(mode)
                && Boolean.TRUE.equals(input.get("replyable")));
        if (message != null) {
            body.put("conversationId", message.get("conversationId"));
            body.put("message", publicMessage(message));
        }
        if (notification != null) {
            body.put("notificationId", notification.get("id"));
        }
        return new MemberSupport.Result(201, body);
    }

    public synchronized MemberSupport.Result announcement(
            String authorization, String token, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdminSession(access);
        if (refusal != null) {
            return refusal;
        }
        String messageText = support.cleanText(
                input.get("text") != null ? input.get("text") : input.get("message"), 2000);
        if (messageText.isBlank()) {
            Map<String, Object> body = support.errorBody("message-empty");
            body.put("fields", List.of("text"));
            return new MemberSupport.Result(400, body);
        }
        String mode = text(input.getOrDefault("mode", "chat"));
        String channel = text(input.getOrDefault("channel", "site"));
        if (!List.of("chat", "notification").contains(mode)) {
            Map<String, Object> body = support.errorBody("invalid-mode");
            body.put("fields", List.of("mode"));
            return new MemberSupport.Result(400, body);
        }
        if (!List.of("site", "email", "both").contains(channel)) {
            Map<String, Object> body = support.errorBody("invalid-channel");
            body.put("fields", List.of("channel"));
            return new MemberSupport.Result(400, body);
        }
        List<Map<String, Object>> recipients = new ArrayList<>();
        for (Map<String, Object> user : support.users.allUsers()) {
            expireBan(user);
            if (!text(user.get("id")).equals(text(access.session().get("id")))
                    && announcementRecipient(user)) {
                recipients.add(user);
            }
        }
        int emailsSent = 0;
        int emailsFailed = 0;
        int notificationsSent = 0;
        for (Map<String, Object> target : recipients) {
            if (!"email".equals(channel)) {
                if ("chat".equals(mode)) {
                    social.adminMessage(access.session(), target, messageText,
                            Boolean.TRUE.equals(input.get("replyable")), true);
                } else if (social.adminNotifyOnly(
                        access.session(), target, messageText) != null) {
                    notificationsSent++;
                }
            }
            if (!"site".equals(channel)) {
                boolean sent = sendTemplate(target, "announcement", Map.of(
                        "annonce", messageText,
                        "lien", frontendBaseUrl + "/community?lang=" + lang(target)));
                if (sent) {
                    emailsSent++;
                } else {
                    emailsFailed++;
                }
            }
        }
        Map<String, Object> body = support.okBody();
        body.put("recipients", recipients.size());
        body.put("mode", mode);
        body.put("channel", channel);
        body.put("replyable", "chat".equals(mode)
                && Boolean.TRUE.equals(input.get("replyable")));
        body.put("notificationsSent", notificationsSent);
        body.put("emailsSent", emailsSent);
        body.put("emailsFailed", emailsFailed);
        return new MemberSupport.Result(201, body);
    }

    public synchronized MemberSupport.Result blankEmail(
            String authorization, String token, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdminSession(access);
        if (refusal != null) {
            return refusal;
        }
        String subject = support.cleanText(input.get("subject"), 160);
        String title = support.cleanText(input.get("title"), 120);
        String eyebrow = support.cleanText(input.get("eyebrow"), 60);
        String bodyText = support.cleanText(
                input.get("body") != null ? input.get("body") : input.get("text"), 4000);
        String channel = text(input.getOrDefault("channel", "both"));
        if (!List.of("both", "email").contains(channel)) {
            Map<String, Object> body = support.errorBody("invalid-channel");
            body.put("fields", List.of("channel"));
            return new MemberSupport.Result(400, body);
        }
        List<String> fields = new ArrayList<>();
        if (subject.isBlank() || subject.matches(".*[<\\r\\n].*")) {
            fields.add("subject");
        }
        if (title.isBlank() || title.matches(".*[<\\r\\n].*")) {
            fields.add("title");
        }
        if (!eyebrow.isBlank() && eyebrow.matches(".*[<\\r\\n].*")) {
            fields.add("eyebrow");
        }
        if (bodyText.length() < 10
                || Pattern.compile("</?[a-z][^>]*>", Pattern.CASE_INSENSITIVE)
                        .matcher(bodyText).find()) {
            fields.add("body");
        }
        if (!fields.isEmpty()) {
            Map<String, Object> body = support.errorBody("invalid-blank-email");
            body.put("fields", fields);
            return new MemberSupport.Result(400, body);
        }
        List<Map<String, Object>> recipients = new ArrayList<>();
        for (Map<String, Object> user : support.users.allUsers()) {
            expireBan(user);
            if (!text(user.get("id")).equals(text(access.session().get("id")))
                    && !"admin".equals(user.get("role")) && verified(user)
                    && "approved".equals(user.get("moderationStatus"))
                    && !support.auth.isPaused(user) && !support.auth.isBanned(user)) {
                recipients.add(user);
            }
        }
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("subject", subject);
        template.put("title", title);
        template.put("eyebrow", eyebrow);
        template.put("body", bodyText);
        int emailsSent = 0;
        int emailsFailed = 0;
        int siteSent = 0;
        for (Map<String, Object> target : recipients) {
            if ("both".equals(channel)
                    && social.adminMessage(access.session(), target,
                            title + "\n\n" + bodyText,
                            Boolean.TRUE.equals(input.get("replyable")), true) != null) {
                siteSent++;
            }
            boolean sent = support.mailer.sendTemplate(target, "blank", template,
                    Map.of("lien", frontendBaseUrl + "/community?lang=" + lang(target)));
            if (sent) {
                emailsSent++;
            } else {
                emailsFailed++;
            }
        }
        Map<String, Object> body = support.okBody();
        body.put("channel", channel);
        body.put("recipients", recipients.size());
        body.put("siteSent", siteSent);
        body.put("emailsSent", emailsSent);
        body.put("emailsFailed", emailsFailed);
        return new MemberSupport.Result(201, body);
    }

    // --- Recettes en lot, export, import -------------------------------------------------

    public synchronized MemberSupport.Result recipesAction(
            String authorization, String token, String action, Map<String, Object> input) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        List<Map<String, Object>> recipes = support.allRecipes();
        if ("export".equals(action)) {
            Object rawIds = input.get("ids");
            if (!(rawIds instanceof List<?> list) || list.isEmpty() || list.size() > 50) {
                Map<String, Object> body = support.errorBody("invalid-recipe-ids");
                body.put("fields", List.of("ids"));
                return new MemberSupport.Result(400, body);
            }
            List<String> ids = list.stream().map(String::valueOf).toList();
            if (new LinkedHashSet<>(ids).size() != ids.size()) {
                Map<String, Object> body = support.errorBody("invalid-recipe-ids");
                body.put("fields", List.of("ids"));
                return new MemberSupport.Result(400, body);
            }
            List<Map<String, Object>> found = new ArrayList<>();
            List<String> unknown = new ArrayList<>();
            for (String id : ids) {
                Map<String, Object> recipe = recipeById(recipes, id);
                if (recipe == null) {
                    unknown.add(id);
                } else {
                    found.add(exportRecipe(recipe));
                }
            }
            if (!unknown.isEmpty()) {
                Map<String, Object> body = support.errorBody("unknown-recipe-ids");
                body.put("fields", List.of("ids"));
                body.put("unknownIds", unknown);
                return new MemberSupport.Result(400, body);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("schema", "chefcompass-recipes-v1");
            body.put("exportedAt", Instant.now().toString());
            body.put("recipes", found);
            return new MemberSupport.Result(200, body);
        }
        Prepared prepared;
        if ("bulk-preview".equals(action) || "bulk-apply".equals(action)) {
            prepared = prepareBulk(recipes, input.get("ids"), input.get("patch"));
        } else if ("import-preview".equals(action) || "import-apply".equals(action)) {
            prepared = prepareImport(recipes, input.get("payload"));
        } else {
            return support.error(404, "not-found");
        }
        if (prepared.error() != null) {
            return new MemberSupport.Result(400, prepared.error());
        }
        Map<String, Object> body = support.okBody();
        body.put(action.endsWith("-preview") ? "preview" : "applied", true);
        body.put("action", action);
        body.put("at", Instant.now().toString());
        body.put("changedCount", prepared.updated().size());
        body.put("unchangedCount", prepared.targetCount() - prepared.updated().size());
        body.put("changes", prepared.changes());
        if (action.endsWith("-apply")
                && !support.data.saveRecipes(prepared.updated())) {
            Map<String, Object> error = support.errorBody("persistence-failed");
            error.put("message", "Nothing was changed.");
            return new MemberSupport.Result(503, error);
        }
        return new MemberSupport.Result(200, body);
    }

    private record Prepared(Map<String, Object> error, List<Map<String, Object>> changes,
                            List<Map<String, Object>> updated, int targetCount) {
    }

    private Prepared prepareBulk(List<Map<String, Object>> recipes, Object rawIds,
                                 Object rawPatch) {
        Selected selected = selectRecipes(recipes, rawIds);
        if (selected.error() != null) {
            return new Prepared(selected.error(), List.of(), List.of(), 0);
        }
        if (!(rawPatch instanceof Map<?, ?> patchMap) || patchMap.isEmpty()) {
            Map<String, Object> body = support.errorBody("invalid-patch");
            body.put("fields", List.of("patch"));
            return new Prepared(body, List.of(), List.of(), selected.recipes().size());
        }
        List<String> unknown = patchMap.keySet().stream().map(String::valueOf)
                .filter(key -> !BULK_FIELDS.contains(key)).toList();
        if (!unknown.isEmpty()) {
            Map<String, Object> body = support.errorBody("invalid-patch");
            body.put("fields", unknown);
            return new Prepared(body, List.of(), List.of(), selected.recipes().size());
        }
        Map<String, Object> patch = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : patchMap.entrySet()) {
            String field = String.valueOf(entry.getKey());
            Object value = normalizeField(field, entry.getValue());
            if (value == null) {
                Map<String, Object> body = support.errorBody("invalid-patch");
                body.put("fields", List.of(field));
                return new Prepared(body, List.of(), List.of(), selected.recipes().size());
            }
            patch.put(field, value);
        }
        return buildChanges(selected.recipes(), recipe -> patch);
    }

    private Prepared prepareImport(List<Map<String, Object>> recipes, Object payload) {
        List<?> list = null;
        if (payload instanceof List<?> direct) {
            list = direct;
        } else if (payload instanceof Map<?, ?> map) {
            if (map.get("schema") != null
                    && !"chefcompass-recipes-v1".equals(map.get("schema"))) {
                Map<String, Object> body = support.errorBody("invalid-import-schema");
                body.put("fields", List.of("schema"));
                return new Prepared(body, List.of(), List.of(), 0);
            }
            if (map.get("recipes") instanceof List<?> nested) {
                list = nested;
            }
        }
        if (list == null || list.isEmpty() || list.size() > 50) {
            Map<String, Object> body = support.errorBody("invalid-import");
            body.put("fields", List.of("recipes"));
            return new Prepared(body, List.of(), List.of(), 0);
        }
        List<Object> ids = new ArrayList<>();
        for (Object item : list) {
            ids.add(item instanceof Map<?, ?> map ? map.get("id") : null);
        }
        Selected selected = selectRecipes(recipes, ids);
        if (selected.error() != null) {
            return new Prepared(selected.error(), List.of(), List.of(), 0);
        }
        Map<String, Map<String, Object>> patches = new LinkedHashMap<>();
        for (Object raw : list) {
            if (!(raw instanceof Map<?, ?> item)) {
                Map<String, Object> body = support.errorBody("invalid-import");
                body.put("fields", List.of("recipes"));
                return new Prepared(body, List.of(), List.of(), selected.recipes().size());
            }
            List<String> unknown = item.keySet().stream().map(String::valueOf)
                    .filter(key -> !IMPORT_FIELDS.contains(key)).toList();
            if (!unknown.isEmpty()) {
                Map<String, Object> body = support.errorBody("unknown-import-fields");
                body.put("fields", unknown);
                body.put("recipeId", text(item.get("id")));
                return new Prepared(body, List.of(), List.of(), selected.recipes().size());
            }
            Map<String, Object> patch = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : item.entrySet()) {
                String field = String.valueOf(entry.getKey());
                if ("id".equals(field)) {
                    continue;
                }
                Object value = normalizeField(field, entry.getValue());
                if (value == null) {
                    Map<String, Object> body = support.errorBody("invalid-import");
                    body.put("fields", List.of(field));
                    body.put("recipeId", text(item.get("id")));
                    return new Prepared(body, List.of(), List.of(), selected.recipes().size());
                }
                patch.put(field, value);
            }
            patches.put(text(item.get("id")), patch);
        }
        return buildChanges(selected.recipes(),
                recipe -> patches.getOrDefault(text(recipe.get("id")), Map.of()));
    }

    private record Selected(Map<String, Object> error, List<Map<String, Object>> recipes) {
    }

    private Selected selectRecipes(List<Map<String, Object>> recipes, Object rawIds) {
        if (!(rawIds instanceof List<?> list) || list.isEmpty() || list.size() > 50) {
            Map<String, Object> body = support.errorBody("invalid-recipe-ids");
            body.put("fields", List.of("ids"));
            return new Selected(body, List.of());
        }
        List<String> ids = list.stream().map(value -> value == null ? "" : String.valueOf(value))
                .toList();
        if (new LinkedHashSet<>(ids).size() != ids.size()) {
            Map<String, Object> body = support.errorBody("duplicate-recipe-ids");
            body.put("fields", List.of("ids"));
            return new Selected(body, List.of());
        }
        List<Map<String, Object>> found = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> recipe = recipeById(recipes, id);
            if (recipe == null) {
                unknown.add(id);
            } else {
                found.add(recipe);
            }
        }
        if (!unknown.isEmpty()) {
            Map<String, Object> body = support.errorBody("unknown-recipe-ids");
            body.put("fields", List.of("ids"));
            body.put("unknownIds", unknown);
            return new Selected(body, List.of());
        }
        return new Selected(null, found);
    }

    private interface PatchFor {
        Map<String, Object> patch(Map<String, Object> recipe);
    }

    private Prepared buildChanges(List<Map<String, Object>> targets, PatchFor patchFor) {
        List<Map<String, Object>> changes = new ArrayList<>();
        List<Map<String, Object>> updated = new ArrayList<>();
        for (Map<String, Object> recipe : targets) {
            Map<String, Object> patch = patchFor.patch(recipe);
            Map<String, Object> next = copy(recipe);
            List<Map<String, Object>> diffs = new ArrayList<>();
            Map<String, Object> changedPatch = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : patch.entrySet()) {
                Object before = currentValue(recipe, entry.getKey());
                if (!same(before, entry.getValue())) {
                    Map<String, Object> diff = new LinkedHashMap<>();
                    diff.put("field", entry.getKey());
                    diff.put("before", copyValue(before));
                    diff.put("after", copyValue(entry.getValue()));
                    diffs.add(diff);
                    changedPatch.put(entry.getKey(), entry.getValue());
                }
                next.put(entry.getKey(), copyValue(entry.getValue()));
                if ("recipe_name".equals(entry.getKey())) {
                    next.put("recipeName", entry.getValue());
                    next.put("recipeSlug", entry.getValue());
                } else if ("price".equals(entry.getKey())) {
                    next.put("budget", entry.getValue());
                } else if ("diet".equals(entry.getKey())) {
                    next.put("diets", copyValue(entry.getValue()));
                } else if ("imgUrl".equals(entry.getKey())) {
                    next.put("picture", entry.getValue());
                    next.put("imageUrl", entry.getValue());
                }
            }
            if (!diffs.isEmpty()) {
                RecipeValidation.Result validation =
                        recipeValidation.validate(changedPatch, true);
                if (!validation.ok()) {
                    Map<String, Object> body = support.errorBody("invalid-recipe");
                    body.put("fields", validation.fields());
                    body.put("recipeId", text(recipe.get("id")));
                    return new Prepared(body, List.of(), List.of(), targets.size());
                }
                next.put("updatedAt", Instant.now().toString());
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("id", text(recipe.get("id")));
                change.put("title", currentValue(recipe, "recipe_name"));
                change.put("diffs", diffs);
                changes.add(change);
                updated.add(next);
            }
        }
        return new Prepared(null, changes, updated, targets.size());
    }

    private Map<String, Object> exportRecipe(Map<String, Object> recipe) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", text(recipe.get("id")));
        for (String field : IMPORT_FIELDS.subList(1, IMPORT_FIELDS.size())) {
            out.put(field, copyValue(currentValue(recipe, field)));
        }
        return out;
    }

    private Object currentValue(Map<String, Object> recipe, String field) {
        Object raw = switch (field) {
            case "recipe_name" -> first(recipe, "recipe_name", "recipeName", "title");
            case "recipe_type" -> recipe.get("recipe_type") != null
                    ? recipe.get("recipe_type") : nestedName(recipe.get("category"), "categoryName");
            case "country_of_origin" -> recipe.get("country_of_origin") != null
                    ? recipe.get("country_of_origin") : nestedName(recipe.get("country"), "countryName");
            case "prep_time" -> first(recipe, "prep_time", "prepTime");
            case "cook_time" -> first(recipe, "cook_time", "cookTime");
            case "price" -> first(recipe, "price", "budget");
            case "diet" -> first(recipe, "diet", "diets");
            case "steps" -> stepTexts(recipe.get("steps"));
            case "imgUrl" -> first(recipe, "imgUrl", "picture", "imageUrl");
            default -> recipe.get(field);
        };
        if (raw == null) {
            raw = List.of("allergens", "diet", "tags", "ingredients", "steps").contains(field)
                    ? List.of() : "";
        }
        Object normalized = normalizeField(field, raw);
        return normalized == null ? copyValue(raw) : normalized;
    }

    private Object normalizeField(String field, Object value) {
        return switch (field) {
            case "recipe_name" -> boundedText(value, 80);
            case "description" -> boundedText(value, 1000);
            case "recipe_type" -> {
                String clean = boundedText(value, 60);
                yield clean == null || clean.isBlank() ? null : clean;
            }
            case "country_of_origin" -> boundedText(value, 80);
            case "difficulty" -> List.of("", "easy", "medium", "hard").contains(value)
                    ? value : null;
            case "prep_time" -> minutes(value, 480);
            case "cook_time" -> minutes(value, 1440);
            case "price" -> price(value);
            case "servings" -> integer(value, 1, 50);
            case "moderationStatus" -> List.of("approved", "pending", "rejected")
                    .contains(value) ? value : null;
            case "allergens" -> stringList(value, 20, 80);
            case "diet" -> stringList(value, 20, 60);
            case "tags" -> stringList(value, 20, 40);
            case "ingredients" -> plainStringList(value, 160);
            case "steps" -> plainStringList(value, 500);
            case "imgUrl" -> boundedText(value, 2000);
            default -> null;
        };
    }

    // --- Contenu du site et modèles e-mails ----------------------------------------------

    public synchronized MemberSupport.Result siteContent(
            String authorization, String token, String method, Map<String, Object> input) {
        MemberSupport.Result refusal = requireAdminSession(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        if ("GET".equals(method)) {
            Map<String, Object> saved = support.publicData.savedSiteContent();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("content", support.publicData.mergedContent(saved));
            body.put("defaults", support.publicData.contentDefaults());
            body.put("customized", saved != null);
            return new MemberSupport.Result(200, body);
        }
        if ("PUT".equals(method)) {
            Object raw = input.get("content") instanceof Map<?, ?> ? input.get("content") : input;
            Validation validation = validateSiteContent(raw);
            if (!validation.errors().isEmpty()) {
                Map<String, Object> body = support.errorBody("invalid-site-content");
                body.put("fields", validation.errors());
                return new MemberSupport.Result(400, body);
            }
            if (!support.data.saveSetting("site-content", validation.value())) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = support.okBody();
            body.put("content", support.publicData.mergedContent(validation.value()));
            body.put("customized", true);
            return new MemberSupport.Result(200, body);
        }
        if ("DELETE".equals(method)) {
            if (!support.data.deleteSetting("site-content")) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = support.okBody();
            body.put("content", support.publicData.contentDefaults());
            body.put("customized", false);
            return new MemberSupport.Result(200, body);
        }
        return support.error(404, "not-found");
    }

    private record Validation(List<String> errors, Map<String, Object> value) {
    }

    private Validation validateSiteContent(Object raw) {
        List<String> errors = new ArrayList<>();
        if (!(raw instanceof Map<?, ?> input)) {
            return new Validation(List.of("content"), Map.of());
        }
        Map<String, Object> out = copy(support.publicData.contentDefaults());
        Map<String, Object> home = mapValue(out.get("home"));
        Map<String, Object> maintenance = mapValue(out.get("maintenance"));
        Map<String, Object> maintenanceText = mapValue(maintenance.get("text"));
        Map<?, ?> inputHome = input.get("home") instanceof Map<?, ?> map ? map : Map.of();
        Map<?, ?> inputMaintenance = input.get("maintenance") instanceof Map<?, ?> map
                ? map : Map.of();
        Map<?, ?> inputMaintenanceText = inputMaintenance.get("text") instanceof Map<?, ?> map
                ? map : Map.of();
        for (String lang : LANGS) {
            Map<?, ?> langInput = inputHome.get(lang) instanceof Map<?, ?> map ? map : Map.of();
            Map<String, Object> langOut = mapValue(home.get(lang));
            for (Map.Entry<String, Integer> field : Map.of(
                    "title", 90, "slogan", 120, "subtitle", 240).entrySet()) {
                String value = langInput.get(field.getKey()) instanceof String text
                        ? text.trim() : "";
                if (!plain(value, field.getValue())) {
                    errors.add("home." + lang + "." + field.getKey());
                } else {
                    langOut.put(field.getKey(), value);
                }
            }
            home.put(lang, langOut);
            String maintenanceValue = inputMaintenanceText.get(lang) instanceof String text
                    ? text.trim() : "";
            if (!plain(maintenanceValue, 240)) {
                errors.add("maintenance.text." + lang);
            } else {
                maintenanceText.put(lang, maintenanceValue);
            }
        }
        if (!(inputMaintenance.get("enabled") instanceof Boolean enabled)) {
            errors.add("maintenance.enabled");
        } else {
            maintenance.put("enabled", enabled);
        }
        maintenance.put("text", maintenanceText);
        out.put("home", home);
        out.put("maintenance", maintenance);
        String color = text(input.get("primaryColor")).trim();
        if (!color.matches("#[0-9a-fA-F]{6}")) {
            errors.add("primaryColor");
        } else {
            out.put("primaryColor", color.toLowerCase(Locale.ROOT));
        }
        String banner = input.get("bannerImage") instanceof String text ? text.trim() : null;
        if (banner == null || !validBanner(banner)) {
            errors.add("bannerImage");
        } else {
            out.put("bannerImage", banner);
        }
        return new Validation(errors, fixBrand(out));
    }

    public synchronized MemberSupport.Result emailTemplates(
            String authorization, String token, String method, Map<String, Object> input) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireAdminSession(access);
        if (refusal != null) {
            return refusal;
        }
        if ("GET".equals(method)) {
            Object saved = support.data.setting("email-templates");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("templates", mergedTemplates(saved));
            body.put("defaults", emailDefaults());
            body.put("kinds", emailKinds());
            body.put("customized", saved != null);
            return new MemberSupport.Result(200, body);
        }
        if ("PUT".equals(method)) {
            Object raw = input.get("templates") instanceof Map<?, ?>
                    ? input.get("templates") : input;
            Validation validation = validateTemplates(raw);
            if (!validation.errors().isEmpty()) {
                Map<String, Object> body = support.errorBody("invalid-email-templates");
                body.put("fields", validation.errors());
                return new MemberSupport.Result(400, body);
            }
            if (!support.data.saveSetting("email-templates", validation.value())) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = support.okBody();
            body.put("templates", mergedTemplates(validation.value()));
            body.put("customized", true);
            return new MemberSupport.Result(200, body);
        }
        if ("DELETE".equals(method)) {
            if (!support.data.deleteSetting("email-templates")) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = support.okBody();
            body.put("templates", emailDefaults());
            body.put("customized", false);
            return new MemberSupport.Result(200, body);
        }
        if ("TEST".equals(method)) {
            String kind = text(input.get("kind"));
            if (!emailKinds().contains(kind)) {
                Map<String, Object> body = support.errorBody("invalid-kind");
                body.put("fields", List.of("kind"));
                return new MemberSupport.Result(400, body);
            }
            String lang = LANGS.contains(text(input.get("lang")))
                    ? text(input.get("lang")) : "fr";
            Map<String, Object> template;
            if (input.get("templates") != null) {
                Validation validation = validateTemplates(input.get("templates"));
                if (!validation.errors().isEmpty()) {
                    Map<String, Object> body = support.errorBody("invalid-email-templates");
                    body.put("fields", validation.errors());
                    return new MemberSupport.Result(400, body);
                }
                template = templateOf(validation.value(), kind, lang);
            } else {
                template = emailTemplate(kind, lang);
            }
            Map<String, Object> recipient = copy(access.session());
            recipient.put("lang", lang);
            boolean sent = support.mailer.sendTemplate(recipient, kind, template, Map.of(
                    "annonce", support.cleanText(input.getOrDefault("announcement",
                            "Ceci est une annonce de test Chefs’ Compass."), 2000),
                    "lien", frontendBaseUrl + "/?lang=" + lang));
            if (!sent) {
                Map<String, Object> body = support.errorBody("email-not-sent");
                body.put("emailConfigured", support.mailer.isConfigured());
                return new MemberSupport.Result(503, body);
            }
            Map<String, Object> body = support.okBody();
            body.put("sentTo", access.session().get("email"));
            body.put("kind", kind);
            body.put("lang", lang);
            return new MemberSupport.Result(200, body);
        }
        return support.error(404, "not-found");
    }

    private Validation validateTemplates(Object raw) {
        List<String> errors = new ArrayList<>();
        if (!(raw instanceof Map<?, ?> input)) {
            return new Validation(List.of("templates"), Map.of());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> variables = Set.of("prenom", "lien", "annonce", "motif", "date_fin", "duree");
        for (String kind : emailKinds()) {
            Map<String, Object> byLang = new LinkedHashMap<>();
            Map<?, ?> kindInput = input.get(kind) instanceof Map<?, ?> map ? map : Map.of();
            for (String lang : LANGS) {
                Map<?, ?> item = kindInput.get(lang) instanceof Map<?, ?> map ? map : Map.of();
                String subject = item.get("subject") instanceof String text ? text.trim() : "";
                String bodyText = item.get("body") instanceof String text ? text.trim() : "";
                String title = item.get("title") instanceof String text ? text.trim() : "";
                String eyebrow = item.get("eyebrow") instanceof String text ? text.trim() : "";
                boolean blankDraft = "blank".equals(kind) && subject.isBlank()
                        && title.isBlank() && eyebrow.isBlank() && bodyText.isBlank();
                boolean bad = !blankDraft && (subject.isBlank() || subject.length() > 160
                        || subject.matches(".*[\\r\\n<>].*")
                        || title.length() > 120 || title.matches(".*[\\r\\n<>].*")
                        || eyebrow.length() > 60 || eyebrow.matches(".*[\\r\\n<>].*")
                        || bodyText.length() < 10 || bodyText.length() > 4000
                        || Pattern.compile("</?[a-z][^>]*>", Pattern.CASE_INSENSITIVE)
                                .matcher(bodyText).find()
                        || Pattern.compile("javascript\\s*:", Pattern.CASE_INSENSITIVE)
                                .matcher(bodyText).find());
                Matcher matcher = Pattern.compile("\\{\\{\\s*([a-zA-Z]+)\\s*\\}\\}")
                        .matcher(subject + bodyText);
                boolean unknown = false;
                while (matcher.find()) {
                    unknown |= !variables.contains(matcher.group(1));
                }
                boolean needsLink = List.of("verify", "reset").contains(kind)
                        && !bodyText.contains("{{lien}}");
                boolean needsAnnouncement = "announcement".equals(kind)
                        && !bodyText.contains("{{annonce}}");
                if (bad || unknown || needsLink || needsAnnouncement) {
                    errors.add(kind + "." + lang);
                }
                Map<String, Object> clean = new LinkedHashMap<>();
                clean.put("subject", subject);
                clean.put("body", bodyText);
                if (!title.isBlank()) {
                    clean.put("title", title);
                }
                if (!eyebrow.isBlank()) {
                    clean.put("eyebrow", eyebrow);
                }
                byLang.put(lang, clean);
            }
            out.put(kind, byLang);
        }
        return new Validation(errors, fixBrand(out));
    }

    private Map<String, Object> mergedTemplates(Object saved) {
        Map<String, Object> out = emailDefaults();
        if (!(saved instanceof Map<?, ?> savedMap)) {
            return out;
        }
        for (String kind : emailKinds()) {
            if (!(savedMap.get(kind) instanceof Map<?, ?> byLang)) {
                continue;
            }
            Map<String, Object> outByLang = mapValue(out.get(kind));
            for (String lang : LANGS) {
                if (byLang.get(lang) instanceof Map<?, ?> item
                        && item.get("subject") instanceof String
                        && item.get("body") instanceof String) {
                    Map<String, Object> clean = new LinkedHashMap<>();
                    clean.put("subject", item.get("subject"));
                    clean.put("body", item.get("body"));
                    if (item.get("title") instanceof String) {
                        clean.put("title", item.get("title"));
                    }
                    if (item.get("eyebrow") instanceof String) {
                        clean.put("eyebrow", item.get("eyebrow"));
                    }
                    outByLang.put(lang, clean);
                }
            }
            out.put(kind, outByLang);
        }
        return fixBrand(out);
    }

    private Map<String, Object> emailTemplate(String kind, String lang) {
        return templateOf(mergedTemplates(support.data.setting("email-templates")), kind, lang);
    }

    private Map<String, Object> templateOf(Map<String, Object> templates,
                                           String kind, String lang) {
        Map<String, Object> byLang = mapValue(templates.get(kind));
        return mapValue(byLang.get(LANGS.contains(lang) ? lang : "fr"));
    }

    private List<String> emailKinds() {
        Object kinds = emailResource().get("kinds");
        return kinds instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private Map<String, Object> emailDefaults() {
        return mapValue(emailResource().get("defaults"));
    }

    private Map<String, Object> emailResource() {
        try (InputStream in = getClass().getResourceAsStream("/data/email-templates.json")) {
            return mapper.readValue(in, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of("kinds", List.of(), "defaults", Map.of());
        }
    }

    private boolean sendTemplate(Map<String, Object> user, String kind,
                                 Map<String, Object> vars) {
        return support.mailer.sendTemplate(user, kind,
                emailTemplate(kind, lang(user)), vars);
    }

    // --- File de modération ----------------------------------------------------------------

    public synchronized MemberSupport.Result moderationQueue(
            String authorization, String token) {
        Access access = access(authorization, token);
        MemberSupport.Result refusal = requireModerator(access);
        if (refusal != null) {
            return refusal;
        }
        List<Map<String, Object>> images = new ArrayList<>();
        List<Map<String, Object>> reports = new ArrayList<>();
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if (!"pending".equals(item.get("status"))) {
                continue;
            }
            if ("content-report".equals(item.get("kind"))) {
                reports.add(item);
                continue;
            }
            Map<String, Object> owner = item.get("ownerId") == null ? null
                    : userById(text(item.get("ownerId")));
            Map<String, Object> recipe = item.get("recipeId") == null ? null
                    : support.recipeById(text(item.get("recipeId")));
            Map<String, Object> safe = copy(item);
            safe.remove("reason");
            safe.put("ownerName", owner == null ? "" : support.displayName(owner));
            safe.put("ownerEmail", access.admin() && owner != null ? owner.get("email") : "");
            safe.put("recipeName", recipe == null ? ""
                    : support.firstText(recipe, "name", "title", "recipeName", "recipe_name"));
            images.add(safe);
        }
        List<Map<String, Object>> profiles = new ArrayList<>();
        if (access.admin()) {
            for (Map<String, Object> user : support.users.allUsers()) {
                if ("pending".equals(user.get("moderationStatus")) && verified(user)) {
                    Map<String, Object> row = adminProfile(user);
                    row.put("email", user.get("email"));
                    row.put("createdAt", user.get("createdAt"));
                    row.put("verified", true);
                    profiles.add(row);
                }
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("role", access.admin() ? "admin" : "moderator");
        body.put("profiles", profiles);
        body.put("images", images);
        body.put("profilePhotos", images.stream()
                .filter(item -> "profile-photo".equals(item.get("kind"))).toList());
        body.put("recipePhotos", images.stream()
                .filter(item -> !"profile-photo".equals(item.get("kind"))).toList());
        body.put("reports", reports);
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result decideProfile(
            String authorization, String token, String userId, boolean approve) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> user = userById(userId);
        if (user == null) {
            return support.error(404, "not-found");
        }
        expireBan(user);
        if (support.auth.isBanned(user)) {
            Map<String, Object> body = support.errorBody("profile-banned");
            body.put("moderationStatus", "banned");
            return new MemberSupport.Result(409, body);
        }
        if (!"pending".equals(user.get("moderationStatus"))) {
            Map<String, Object> body = support.errorBody("profile-not-pending");
            body.put("moderationStatus", user.get("moderationStatus"));
            return new MemberSupport.Result(409, body);
        }
        if (!verified(user)) {
            return new MemberSupport.Result(403, support.emailRefusal());
        }
        if (approve) {
            List<String> missing = new ArrayList<>();
            if (!validBio(user)) {
                missing.add("bio");
            }
            if (!hasSpecialty(user)) {
                missing.add("specialties");
            }
            if (!missing.isEmpty()) {
                Map<String, Object> body = support.errorBody("profile-incomplete");
                body.put("fields", missing);
                body.put("minBioLength", 30);
                return new MemberSupport.Result(409, body);
            }
        }
        user.put("moderationStatus", approve ? "approved" : "rejected");
        user.put("accountStatus", support.auth.accountStatus(user));
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        support.notify(userId, approve ? "profile-approved" : "profile-rejected", Map.of());
        String kind = approve ? "profileApproved" : "profileRejected";
        sendTemplate(user, kind, Map.of("lien", frontendBaseUrl
                + (approve ? "/community" : "/mon-profil") + "?lang=" + lang(user)));
        return new MemberSupport.Result(200, support.publicData.publicProfile(user));
    }

    public synchronized MemberSupport.Result decideContent(
            String authorization, String token, String itemId, boolean approve) {
        MemberSupport.Result refusal = requireModerator(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> item = findRow("cc_moderation_queue", itemId);
        if (item == null || !"content-report".equals(item.get("kind"))) {
            return support.error(404, "not-found");
        }
        if (!"pending".equals(item.get("status"))) {
            Map<String, Object> body = support.errorBody("already-decided");
            body.put("status", item.get("status"));
            return new MemberSupport.Result(409, body);
        }
        item.put("status", approve ? "approved" : "rejected");
        item.put("decidedAt", Instant.now().toString());
        String authorId = text(item.get("ownerId"));
        if (approve) {
            if ("comment".equals(item.get("contentType"))) {
                Map<String, Object> comment = findRow(
                        "cc_reviews", text(item.get("contentId")));
                if (comment != null) {
                    comment.put("moderationStatus", "hidden");
                    authorId = text(comment.get("userId"));
                    support.data.save("cc_reviews", comment);
                }
            } else if ("message".equals(item.get("contentType"))) {
                Map<String, Object> message = findRow(
                        "cc_messages", text(item.get("contentId")));
                if (message != null) {
                    message.put("moderationStatus", "hidden");
                    authorId = text(message.get("senderId"));
                    support.data.save("cc_messages", message);
                }
            }
            if (!authorId.isBlank()) {
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("recipeId", item.get("recipeId"));
                fields.put("conversationId", item.get("conversationId"));
                support.notify(authorId, "comment".equals(item.get("contentType"))
                        ? "comment-hidden" : "message-hidden", fields);
            }
        }
        if (!support.data.save("cc_moderation_queue", item)) {
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(200, item);
    }

    public synchronized MemberSupport.Result decideImage(
            String authorization, String token, String itemId, boolean approve,
            Map<String, Object> input) {
        MemberSupport.Result refusal = requireModerator(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> item = findRow("cc_moderation_queue", itemId);
        if (item == null) {
            return support.error(404, "not-found");
        }
        if (!"pending".equals(item.get("status"))) {
            Map<String, Object> body = support.errorBody("already-decided");
            body.put("status", item.get("status"));
            return new MemberSupport.Result(409, body);
        }
        String rejectionReason = support.cleanText(input.get("reason"), 500);
        if ("profile-photo".equals(item.get("kind")) && !approve
                && rejectionReason.length() < 3) {
            Map<String, Object> body = support.errorBody("reason-required");
            body.put("fields", List.of("reason"));
            return new MemberSupport.Result(400, body);
        }
        item.put("status", approve ? "approved" : "rejected");
        if ("profile-photo".equals(item.get("kind")) && !approve) {
            item.put("rejectionReason", rejectionReason);
        }
        Map<String, Object> recipe = item.get("recipeId") == null ? null
                : support.recipeById(text(item.get("recipeId")));
        if (recipe != null) {
            recipe.put("moderationStatus", item.get("status"));
            recipe.put("moderationReason", "admin-" + item.get("status"));
        }
        Map<String, Object> owner = item.get("ownerId") == null ? null
                : userById(text(item.get("ownerId")));
        if ("profile-photo".equals(item.get("kind")) && approve && owner != null) {
            owner.put("photo", item.get("image"));
        }
        boolean saved = support.data.save("cc_moderation_queue", item);
        if (recipe != null) {
            saved &= support.data.save("cc_recipes", recipe);
        }
        if (owner != null && approve) {
            saved &= support.users.save(owner);
        }
        if (!saved) {
            return support.error(503, "persistence-failed");
        }
        String notifyOwnerId = item.get("ownerId") != null ? text(item.get("ownerId"))
                : recipe == null ? "" : text(recipe.get("ownerId"));
        Boolean emailSent = null;
        if (!notifyOwnerId.isBlank() && "image".equals(item.get("kind"))) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("recipeId", recipe == null ? item.get("recipeId") : text(recipe.get("id")));
            fields.put("recipeName", recipe == null ? ""
                    : support.firstText(recipe, "name", "title", "recipe_name"));
            support.notify(notifyOwnerId,
                    approve ? "recipe-approved" : "recipe-rejected", fields);
        }
        if (owner != null && "profile-photo".equals(item.get("kind")) && !approve) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("reason", rejectionReason);
            fields.put("actorName", "Chefs’ Compass");
            support.notify(text(owner.get("id")), "profile-photo-rejected", fields);
            emailSent = sendTemplate(owner, "profilePhotoRejected", Map.of(
                    "motif", rejectionReason,
                    "lien", frontendBaseUrl + "/mon-profil?lang=" + lang(owner)));
        }
        Map<String, Object> body = copy(item);
        body.remove("reason");
        body.remove("image");
        body.put("emailSent", emailSent);
        body.put("emailWarning", Boolean.FALSE.equals(emailSent) ? "email-not-sent" : null);
        return new MemberSupport.Result(200, body);
    }

    // --- Suppression niveau 2 : historique et confirmation ----------------------------------

    public synchronized MemberSupport.Result deletionHistory(
            String authorization, String token) {
        MemberSupport.Result refusal = requireAdmin(access(authorization, token));
        if (refusal != null) {
            return refusal;
        }
        List<Object> history = settingList("deletion-history");
        List<Object> reversed = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0; i--) {
            reversed.add(history.get(i));
        }
        return new MemberSupport.Result(200, Map.of("history", reversed));
    }

    public synchronized MemberSupport.Result deletionConfirmInfo(String rawToken) {
        Map<String, Object> request = deletionRequest(rawToken);
        if (request == null) {
            return support.error(400, "deletion-link-invalid");
        }
        List<?> items = request.get("items") instanceof List<?> list ? list : List.of();
        Map<String, Object> body = support.okBody();
        body.put("items", items);
        body.put("count", items.size());
        body.put("reason", request.get("reason"));
        body.put("expiresAt", Instant.ofEpochMilli(number(request.get("expiresAt"))).toString());
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result confirmDeletion(
            Map<String, Object> input, String ip) {
        if (support.rateLimited("deletion-confirm:" + ip, 20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        Map<String, Object> request = deletionRequest(text(input.get("token")));
        if (request == null) {
            return support.error(400, "deletion-link-invalid");
        }
        if (!"SUPPRIMER".equals(text(input.get("confirmation")))) {
            Map<String, Object> body = support.errorBody("confirmation-required");
            body.put("fields", List.of("confirmation"));
            return new MemberSupport.Result(400, body);
        }
        Map<String, Object> admin = null;
        for (Map<String, Object> user : support.users.allUsers()) {
            if ("admin".equals(user.get("role"))
                    && support.auth.isAdminEmail(text(user.get("email")))) {
                admin = user;
                break;
            }
            if (admin == null && "admin".equals(user.get("role"))) {
                admin = user;
            }
        }
        if (admin == null || !passwords.matches(
                text(input.get("password")), text(admin.get("passwordHash")))) {
            Map<String, Object> body = support.errorBody("invalid-password");
            body.put("fields", List.of("password"));
            return new MemberSupport.Result(401, body);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        if (request.get("items") instanceof List<?> list) {
            for (Object raw : list) {
                if (raw instanceof Map<?, ?> map) {
                    items.add(mapValue(map));
                }
            }
        }
        request.put("usedAt", Instant.now().toString());
        request.put("tokenHash", null);
        if (!saveDeletionRequest(request)) {
            return support.error(503, "persistence-failed");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> item : items) {
            results.add(executeDeletion(item));
        }
        boolean historyChanged = false;
        List<Object> history = settingList("deletion-history");
        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> item = items.get(i);
            if (!"user".equals(item.get("type"))
                    || !Boolean.TRUE.equals(results.get(i).get("ok"))) {
                continue;
            }
            String lang = LANGS.contains(text(item.get("targetLang")))
                    ? text(item.get("targetLang")) : "fr";
            Map<String, Object> person = new LinkedHashMap<>();
            person.put("email", item.get("targetEmail"));
            person.put("firstName", item.getOrDefault("targetFirstName", ""));
            person.put("lang", lang);
            boolean personEmailSent = item.get("targetEmail") != null
                    && support.mailer.sendTemplate(person, "profileDeleted",
                            emailTemplate("profileDeleted", lang), Map.of(
                                    "motif", text(item.get("reason") != null
                                            ? item.get("reason") : request.get("reason")),
                                    "lien", frontendBaseUrl + "/?lang=" + lang));
            for (Object raw : history) {
                if (raw instanceof Map<?, ?> entry
                        && text(request.get("id")).equals(text(entry.get("requestId")))
                        && text(item.get("id")).equals(text(entry.get("userId")))) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mutable = (Map<String, Object>) entry;
                    mutable.put("status", "deleted");
                    mutable.put("deletedAt", Instant.now().toString());
                    mutable.put("personEmailSent", personEmailSent);
                    historyChanged = true;
                }
            }
        }
        if (historyChanged) {
            support.data.saveSetting("deletion-history", history);
        }
        Map<String, Object> body = support.okBody();
        body.put("deleted", results.stream()
                .filter(result -> Boolean.TRUE.equals(result.get("ok"))).count());
        body.put("results", results);
        return new MemberSupport.Result(200, body);
    }

    private Map<String, Object> deletionRequest(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return null;
        }
        String hash = support.hash(rawToken);
        for (Object raw : settingList("deletion-requests")) {
            if (raw instanceof Map<?, ?> map && hash.equals(map.get("tokenHash"))) {
                Map<String, Object> request = mapValue(map);
                if (request.get("usedAt") != null
                        || number(request.get("expiresAt")) <= System.currentTimeMillis()) {
                    return null;
                }
                return request;
            }
        }
        return null;
    }

    private boolean saveDeletionRequest(Map<String, Object> changed) {
        List<Object> requests = settingList("deletion-requests");
        for (int i = 0; i < requests.size(); i++) {
            if (requests.get(i) instanceof Map<?, ?> map
                    && text(changed.get("id")).equals(text(map.get("id")))) {
                requests.set(i, changed);
                return support.data.saveSetting("deletion-requests", requests);
            }
        }
        return false;
    }

    private Map<String, Object> executeDeletion(Map<String, Object> item) {
        Map<String, Object> result = copy(item);
        String type = text(item.get("type"));
        String id = text(item.get("id"));
        boolean ok = switch (type) {
            case "recipe" -> deleteRecipe(id);
            case "review" -> findRow("cc_reviews", id) != null
                    && support.data.delete("cc_reviews", id);
            case "message" -> deleteMessage(id);
            case "photo" -> deletePhoto(id);
            case "user" -> deleteAccount(id);
            default -> false;
        };
        result.put("ok", ok);
        if (!ok) {
            result.put("error", "already-gone");
        }
        return result;
    }

    private boolean deleteRecipe(String id) {
        Map<String, Object> recipe = support.recipeById(id);
        if (recipe == null) {
            return false;
        }
        for (Map<String, Object> review : support.data.rows("cc_reviews")) {
            if (id.equals(text(review.get("recipeId")))) {
                support.data.delete("cc_reviews", text(review.get("id")));
            }
        }
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if (id.equals(text(item.get("recipeId")))) {
                support.data.delete("cc_moderation_queue", text(item.get("id")));
            }
        }
        for (Map<String, Object> translation : support.data.rows("cc_recipe_translations")) {
            if (id.equals(text(translation.get("recipeId")))) {
                support.data.delete("cc_recipe_translations", text(translation.get("id")));
            }
        }
        for (Map<String, Object> user : support.users.allUsers()) {
            List<String> favorites = support.data.favorites(text(user.get("id")));
            if (favorites.contains(id)) {
                support.data.saveFavorites(text(user.get("id")),
                        favorites.stream().filter(favorite -> !id.equals(favorite)).toList());
            }
        }
        boolean ok = support.data.delete("cc_recipes", id);
        if (Boolean.TRUE.equals(recipe.get("reference"))) {
            ok &= support.data.addDeletedSeedId(id);
        }
        return ok;
    }

    private boolean deleteMessage(String id) {
        Map<String, Object> message = findRow("cc_messages", id);
        if (message == null) {
            return false;
        }
        message.put("text", "");
        message.put("recipeId", null);
        message.put("recipeName", "");
        message.put("recipeSlug", "");
        message.put("moderationStatus", "deleted");
        message.put("deletedAt", Instant.now().toString());
        return support.data.save("cc_messages", message);
    }

    private boolean deletePhoto(String userId) {
        Map<String, Object> user = userById(userId);
        if (user == null) {
            return false;
        }
        user.put("photo", null);
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if ("profile-photo".equals(item.get("kind"))
                    && userId.equals(text(item.get("ownerId")))
                    && "pending".equals(item.get("status"))) {
                item.put("status", "rejected");
                support.data.save("cc_moderation_queue", item);
                support.data.delete("cc_moderation_queue", text(item.get("id")));
            }
        }
        boolean ok = support.users.save(user);
        support.notify(userId, "profile-photo-removed", Map.of());
        return ok;
    }

    private boolean deleteAccount(String userId) {
        Map<String, Object> user = userById(userId);
        if (user == null) {
            return false;
        }
        account.purgeAccount(user, "delete");
        return userById(userId) == null;
    }

    // --- Helpers -----------------------------------------------------------------------------

    private Map<String, Object> requester(Access access) {
        if (access.session() != null && "admin".equals(access.session().get("role"))) {
            return access.session();
        }
        Map<String, Object> requester = new LinkedHashMap<>();
        requester.put("id", "admin-token");
        requester.put("role", "admin");
        return requester;
    }

    private Map<String, Object> baseUser(String email, Map<String, Object> input) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", support.token(12));
        user.put("email", email);
        user.put("firstName", support.cleanText(input.get("firstName"), 60));
        user.put("lastName", support.cleanText(input.get("lastName"), 60));
        user.put("moderationStatus", "pending");
        user.put("createdAt", Instant.now().toString());
        user.put("verified", false);
        user.put("emailVerificationRequired", true);
        user.put("accountStatus", "pending_email_verification");
        user.put("verifyTokenHash", null);
        user.put("verifyExpires", 0);
        user.put("verifyLastSentAt", 0);
        user.put("lang", LANGS.contains(text(input.get("lang")))
                ? text(input.get("lang")) : "fr");
        return user;
    }

    private Map<String, Object> adminProfile(Map<String, Object> user) {
        Map<String, Object> row = support.publicData.publicProfile(user);
        List<String> reasons = hiddenReasons(user);
        row.put("communityVisible", reasons.isEmpty());
        row.put("communityHiddenReasons", reasons);
        row.put("bioLength", text(user.get("bio")).trim().length());
        row.put("bioMinLength", 30);
        row.put("hasSpecialty", hasSpecialty(user));
        row.put("hasPhoto", user.get("photo") != null
                && !text(user.get("photo")).isBlank());
        return row;
    }

    private List<String> hiddenReasons(Map<String, Object> user) {
        if ("admin".equals(user.get("role"))) {
            return List.of("admin-private");
        }
        List<String> reasons = new ArrayList<>();
        if (support.auth.isBanned(user)) {
            reasons.add("banned");
        } else if (!"approved".equals(user.get("moderationStatus"))) {
            reasons.add("not-approved");
        }
        if (!verified(user)) {
            reasons.add("email-unverified");
        }
        if (support.auth.isPaused(user)) {
            reasons.add("profile-paused");
        }
        if (!validBio(user)) {
            reasons.add("bio-too-short");
        }
        if (!hasSpecialty(user)) {
            reasons.add("specialty-missing");
        }
        return reasons;
    }

    private boolean announcementRecipient(Map<String, Object> user) {
        return user.get("id") != null && !"admin".equals(user.get("role"))
                && verified(user) && "approved".equals(user.get("moderationStatus"))
                && !support.auth.isPaused(user) && !support.auth.isBanned(user)
                && !text(user.get("firstName")).isBlank()
                && !text(user.get("lastName")).isBlank()
                && validBio(user) && hasSpecialty(user);
    }

    private void expireBan(Map<String, Object> user) {
        if (support.auth.expireBan(user)) {
            support.notify(text(user.get("id")), "profile-unbanned", Map.of());
            sendTemplate(user, "unbanned",
                    Map.of("lien", frontendBaseUrl + "/?lang=" + lang(user)));
        }
    }

    private Map<String, Object> publicMessage(Map<String, Object> message) {
        Map<String, Object> out = copy(message);
        out.remove("hiddenFor");
        return out;
    }

    private Map<String, Object> userById(String id) {
        return support.users.findById(id);
    }

    private Map<String, Object> findRow(String table, String id) {
        for (Map<String, Object> row : support.data.rows(table)) {
            if (id.equals(text(row.get("id")))) {
                return row;
            }
        }
        return null;
    }

    private Map<String, Object> recipeById(List<Map<String, Object>> recipes, String id) {
        for (Map<String, Object> recipe : recipes) {
            if (id.equals(text(recipe.get("id")))) {
                return recipe;
            }
        }
        return null;
    }

    private List<Object> settingList(String key) {
        Object value = support.data.setting(key);
        return value instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>();
    }

    private boolean verified(Map<String, Object> user) {
        return user != null && Boolean.TRUE.equals(user.get("verified"));
    }

    private boolean validBio(Map<String, Object> user) {
        return text(user.get("bio")).trim().length() >= 30;
    }

    private boolean hasSpecialty(Map<String, Object> user) {
        return user.get("specialties") instanceof List<?> list
                && list.stream().anyMatch(item -> item != null
                        && !String.valueOf(item).isBlank());
    }

    private String commentMutedUntil(Map<String, Object> user) {
        String until = text(user.get("commentMutedUntil"));
        try {
            return !until.isBlank() && Instant.parse(until).isAfter(Instant.now())
                    ? until : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String lang(Map<String, Object> user) {
        String lang = text(user.get("lang"));
        return LANGS.contains(lang) ? lang : "fr";
    }

    private String formatDate(String iso, String lang) {
        Locale locale = switch (lang) {
            case "es" -> Locale.forLanguageTag("es-ES");
            case "en" -> Locale.forLanguageTag("en-GB");
            default -> Locale.forLanguageTag("fr-FR");
        };
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT)
                .withLocale(locale).withZone(ZoneId.of("Europe/Paris"))
                .format(Instant.parse(iso));
    }

    private String permanentEnd(String lang) {
        return switch (lang) {
            case "es" -> "sin fecha de fin (definitivo)";
            case "en" -> "no end date (permanent)";
            default -> "sans date de fin (définitif)";
        };
    }

    private String durationText(Integer days, String lang) {
        if (days == null) {
            return switch (lang) {
                case "es" -> "definitivamente";
                case "en" -> "permanently";
                default -> "définitivement";
            };
        }
        return switch (lang) {
            case "es" -> "durante " + days + (days > 1 ? " días" : " día");
            case "en" -> "for " + days + (days > 1 ? " days" : " day");
            default -> "pour " + days + (days > 1 ? " jours" : " jour");
        };
    }

    private boolean validEmail(String email) {
        return email.length() <= 254 && EMAIL.matcher(email).matches();
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private boolean plain(String value, int max) {
        return value.length() >= 2 && value.length() <= max
                && !value.contains("<") && !value.contains(">")
                && !Pattern.compile("javascript\\s*:", Pattern.CASE_INSENSITIVE)
                        .matcher(value).find();
    }

    private boolean validBanner(String value) {
        return value.isEmpty() || (value.length() <= 900_000
                && (value.matches("(?i)https://[^\\s\"'<>]+")
                        || value.matches("data:image/(jpeg|png|webp);base64,[a-zA-Z0-9+/=]+")));
    }

    private String boundedText(Object value, int max) {
        if (!(value instanceof String text) || text.trim().length() > max) {
            return null;
        }
        return text.trim();
    }

    private Integer minutes(Object value, int max) {
        double number;
        if (value instanceof String text) {
            Matcher matcher = Pattern.compile(
                    "^(\\d+)\\s*(minutes?|mins?|h|hours?|heures?)?(?:\\s*\\(.*\\))?$",
                    Pattern.CASE_INSENSITIVE).matcher(text.trim());
            if (!matcher.matches()) {
                return null;
            }
            String unit = matcher.group(2) == null ? "" : matcher.group(2).toLowerCase();
            number = Double.parseDouble(matcher.group(1))
                    * (List.of("h", "hour", "hours", "heure", "heures").contains(unit) ? 60 : 1);
        } else if (value instanceof Number raw) {
            number = raw.doubleValue();
        } else {
            return null;
        }
        return number == Math.rint(number) && number >= 0 && number <= max
                ? (int) number : null;
    }

    private Object price(Object value) {
        if ("".equals(value) || value == null) {
            return "";
        }
        try {
            double number = Double.parseDouble(String.valueOf(value)
                    .replace(',', '.').replaceAll("[€\\s]", ""));
            if (!Double.isFinite(number) || number < 0 || number > 10000) {
                return null;
            }
            double rounded = Math.round(number * 100) / 100.0;
            return rounded == Math.rint(rounded) ? (long) rounded : rounded;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer integer(Object value, int min, int max) {
        try {
            double number = value instanceof Number raw ? raw.doubleValue()
                    : Double.parseDouble(String.valueOf(value));
            return number == Math.rint(number) && number >= min && number <= max
                    ? (int) number : null;
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> stringList(Object value, int maxItems, int maxLength) {
        if (!(value instanceof List<?> list) || list.size() > maxItems) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            Object raw = item;
            if (item instanceof Map<?, ?> map) {
                raw = map.get("allergenName") != null ? map.get("allergenName")
                        : map.get("dietName") != null ? map.get("dietName") : map.get("name");
            }
            String clean = boundedText(raw, maxLength);
            if (clean == null || clean.isBlank()) {
                return null;
            }
            if (out.stream().noneMatch(existing -> existing.equalsIgnoreCase(clean))) {
                out.add(clean);
            }
        }
        return out;
    }

    private List<String> plainStringList(Object value, int maxLength) {
        if (!(value instanceof List<?> list)) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            String clean = boundedText(item, maxLength);
            if (clean == null) {
                return null;
            }
            out.add(clean);
        }
        return out;
    }

    private Object first(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            if (map.get(key) != null) {
                return map.get(key);
            }
        }
        return null;
    }

    private Object nestedName(Object value, String key) {
        if (value instanceof Map<?, ?> map) {
            return map.get(key);
        }
        return value;
    }

    private List<String> stepTexts(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Object text = map.get("stepDescription") != null
                        ? map.get("stepDescription") : map.get("description");
                out.add(text == null ? "" : String.valueOf(text));
            } else {
                out.add(item == null ? "" : String.valueOf(item));
            }
        }
        return out;
    }

    private boolean same(Object a, Object b) {
        try {
            return mapper.writeValueAsString(a).equals(mapper.writeValueAsString(b));
        } catch (Exception e) {
            return Objects.equals(a, b);
        }
    }

    private Map<String, Object> copy(Map<String, Object> map) {
        return mapper.convertValue(map, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private Map<String, Object> mapValue(Object value) {
        if (value instanceof Map<?, ?>) {
            return mapper.convertValue(value,
                    new TypeReference<LinkedHashMap<String, Object>>() {});
        }
        return new LinkedHashMap<>();
    }

    private Object copyValue(Object value) {
        return value == null ? null : mapper.convertValue(value, Object.class);
    }

    private Map<String, Object> fixBrand(Map<String, Object> map) {
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) fixBrandValue(copy(map));
        return out;
    }

    private Object fixBrandValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((key, item) -> out.put(String.valueOf(key), fixBrandValue(item)));
            return out;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::fixBrandValue).toList();
        }
        if (value instanceof String text) {
            return text.replace("ChefCompass", "Chefs’ Compass")
                    .replace("Chef’s Compass", "Chefs’ Compass")
                    .replace("Chef's Compass", "Chefs’ Compass")
                    .replaceAll("\\bChef Compass\\b", "Chefs’ Compass");
        }
        return value;
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
