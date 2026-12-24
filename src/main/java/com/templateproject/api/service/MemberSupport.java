package com.templateproject.api.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

// Helpers partagés du lot 3 : session membre, règles compte, blocages,
// notifications et file de modération. Mêmes réponses que Node.
@Service
public class MemberSupport {

    public record Result(int status, Object body) {
    }

    public record AuthCheck(Map<String, Object> user, Map<String, Object> session, Result refusal) {
        boolean ok() {
            return refusal == null;
        }
    }

    final AuthService auth;
    final CcUserStore users;
    final CcDataStore data;
    final PublicDataService publicData;
    final AdminNotifier adminNotifier;
    final AuthMailer mailer;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, List<Long>> attempts = new ConcurrentHashMap<>();

    public MemberSupport(AuthService auth, CcUserStore users, CcDataStore data,
                  PublicDataService publicData, AdminNotifier adminNotifier, AuthMailer mailer) {
        this.auth = auth;
        this.users = users;
        this.data = data;
        this.publicData = publicData;
        this.adminNotifier = adminNotifier;
        this.mailer = mailer;
    }

    // Routes membre Node : 401 sans session, 403 banni / e-mail non vérifié.
    AuthCheck requireUser(String authorization) {
        AuthService.SessionUser state = auth.authenticate(authorization);
        if (state.user() == null) {
            return new AuthCheck(null, null,
                    error(401, state.expired() ? "session-expired" : "auth-required"));
        }
        Map<String, Object> user = state.user();
        auth.expireBan(user);
        if (auth.isBanned(user)) {
            Map<String, Object> body = errorBody("profile-banned");
            body.put("moderationStatus", "banned");
            return new AuthCheck(user, state.session(), new Result(403, body));
        }
        if (!Boolean.TRUE.equals(user.get("verified"))) {
            return new AuthCheck(user, state.session(), new Result(403, emailRefusal()));
        }
        return new AuthCheck(user, state.session(), null);
    }

    // Lecture publique : un jeton invalide vaut visiteur, comme Node.
    Map<String, Object> optionalViewer(String authorization) {
        AuthService.SessionUser state = auth.authenticate(authorization);
        if (state.user() != null) {
            auth.expireBan(state.user());
        }
        return state.user();
    }

    Result pausedRefusal() {
        Map<String, Object> body = errorBody("profile-paused");
        body.put("profilePaused", true);
        return new Result(403, body);
    }

    Result pendingRefusal(Map<String, Object> user) {
        Map<String, Object> body = errorBody("profile-pending-approval");
        body.put("moderationStatus", user.get("moderationStatus"));
        return new Result(403, body);
    }

    Map<String, Object> emailRefusal() {
        Map<String, Object> body = errorBody("email-not-verified");
        body.put("message", "Vérifie ton e-mail");
        body.put("accountStatus", "pending_email_verification");
        body.put("emailVerificationRequired", true);
        return body;
    }

    // --- Données ------------------------------------------------------------------

    Map<String, Map<String, Object>> usersById() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> user : users.allUsers()) {
            out.put(String.valueOf(user.get("id")), user);
        }
        return out;
    }

    Map<String, Map<String, Object>> usersByIdOrEmpty() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> user : users.allUsersOrEmpty()) {
            out.put(String.valueOf(user.get("id")), user);
        }
        return out;
    }

    List<Map<String, Object>> allRecipes() {
        return publicData.allRecipes();
    }

    Map<String, Object> recipeById(String id) {
        for (Map<String, Object> recipe : allRecipes()) {
            if (String.valueOf(recipe.get("id")).equals(id)) {
                return recipe;
            }
        }
        return null;
    }

    boolean isAdminViewer(Map<String, Object> user) {
        return user != null && "admin".equals(user.get("role"))
                && "approved".equals(user.get("moderationStatus"))
                && Boolean.TRUE.equals(user.get("verified")) && !auth.isBanned(user);
    }

    boolean isRecipePublic(Map<String, Object> recipe, Map<String, Map<String, Object>> byId) {
        return publicData.isRecipePublic(recipe, byId);
    }

    // --- Blocages -------------------------------------------------------------------

    List<String> blockedIds(Map<String, Object> user) {
        if (user == null || !(user.get("blockedIds") instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).toList();
    }

    boolean eitherBlocked(Map<String, Object> a, Map<String, Object> b) {
        return a != null && b != null
                && (blockedIds(a).contains(String.valueOf(b.get("id")))
                || blockedIds(b).contains(String.valueOf(a.get("id"))));
    }

    // --- Présence ---------------------------------------------------------------------

    boolean isOnline(Map<String, Object> user) {
        if (user == null || "admin".equals(user.get("role"))
                || Boolean.TRUE.equals(user.get("hideOnline"))
                || auth.isPaused(user) || auth.isBanned(user)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (user.get("sessions") instanceof List<?> sessions) {
            for (Object item : sessions) {
                if (item instanceof Map<?, ?> session
                        && session.get("expiresAt") instanceof Number expires
                        && session.get("lastSeenAt") instanceof Number lastSeen
                        && expires.longValue() > now
                        && now - lastSeen.longValue() < 60_000) {
                    long offlineAt = session.get("presenceOfflineAt") instanceof Number offline
                            ? offline.longValue() : 0;
                    if (lastSeen.longValue() > offlineAt) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // --- Noms affichés ------------------------------------------------------------------

    String displayName(Map<String, Object> user) {
        if (user == null) {
            return "";
        }
        String name = (text(user.get("firstName")) + " " + text(user.get("lastName"))).trim();
        if ("admin".equals(user.get("role"))
                || List.of("ChefCompass", "Chef Compass", "Chef’s Compass", "Chef's Compass")
                        .contains(name)) {
            return "Chefs’ Compass";
        }
        return name;
    }

    String senderDisplayName(Map<String, Object> user) {
        return user != null && "admin".equals(user.get("role"))
                ? "Chefs’ Compass" : displayName(user);
    }

    String normalizeAdminName(Object rawName, Map<String, Object> user) {
        String name = text(rawName).trim();
        if ((user != null && "admin".equals(user.get("role")))
                || List.of("ChefCompass", "Chef’s Compass", "Chef's Compass", "Chef Compass")
                        .contains(name)
                || name.toLowerCase().endsWith("(admin)")
                || name.toLowerCase().endsWith(" admin")) {
            return "Chefs’ Compass";
        }
        return name;
    }

    String recipeLabel(Map<String, Object> recipe) {
        if (recipe == null) {
            return "";
        }
        String raw = firstText(recipe, "name", "title", "recipeName", "recipe_name").trim();
        if (raw.isBlank() || raw.contains(" ") || !raw.contains("-")) {
            return raw;
        }
        StringBuilder out = new StringBuilder();
        for (String part : raw.replace('-', ' ').toLowerCase().split("\\s+")) {
            if (!part.isBlank()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return out.toString();
    }

    // --- Commentaires publics -------------------------------------------------------------

    Map<String, Object> publicComment(Map<String, Object> comment,
                                      Map<String, Map<String, Object>> byId) {
        Map<String, Object> author = byId.get(String.valueOf(comment.get("userId")));
        double rating = comment.get("rating") instanceof Number number ? number.doubleValue() : 0;
        Object ratingValue = rating == Math.rint(rating) ? (Object) (long) rating : rating;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", comment.get("id"));
        out.put("recipeId", String.valueOf(comment.get("recipeId")));
        out.put("userId", comment.get("userId"));
        out.put("authorName", author != null ? senderDisplayName(author)
                : normalizeAdminName(comment.get("authorName"), null).isBlank()
                        ? "Former member" : normalizeAdminName(comment.get("authorName"), null));
        out.put("authorPhoto", author == null ? null : author.get("photo"));
        out.put("rating", ratingValue);
        out.put("score", ratingValue);
        out.put("comment", firstText(comment, "comment", "content"));
        out.put("content", firstText(comment, "content", "comment"));
        out.put("moderationStatus", comment.getOrDefault("moderationStatus", "approved"));
        out.put("authorModerationStatus", author == null ? "" : author.get("moderationStatus"));
        out.put("authorProfilePaused", author != null && auth.isPaused(author));
        out.put("createdAt", comment.get("createdAt"));
        out.put("date", comment.get("createdAt"));
        return out;
    }

    // --- Notifications et modération ---------------------------------------------------------

    // Notification in-app persistée dans cc_notifications, comme Node.
    // L'admin n'envoie ni ne reçoit d'invitations : ces notifications
    // de demande sont exclues partout, anciennes comprises.
    boolean notify(String userId, String type, Map<String, Object> fields) {
        return notifyReturning(userId, type, fields) != null;
    }

    Map<String, Object> notifyReturning(String userId, String type,
                                        Map<String, Object> fields) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        if (type.startsWith("request-")) {
            Map<String, Object> recipient = users.findById(userId);
            Object actorId = fields.get("actorId");
            Map<String, Object> actor = actorId == null ? null
                    : users.findById(String.valueOf(actorId));
            if ((recipient != null && "admin".equals(recipient.get("role")))
                    || (actor != null && "admin".equals(actor.get("role")))) {
                return null;
            }
        }
        Map<String, Object> notification = new LinkedHashMap<>();
        notification.put("id", token(16));
        notification.put("userId", userId);
        notification.put("type", type);
        notification.put("read", false);
        notification.put("createdAt", Instant.now().toString());
        notification.putAll(fields);
        return data.save("cc_notifications", notification) ? notification : null;
    }

    boolean saveModerationItem(Map<String, Object> item) {
        return data.save("cc_moderation_queue", item);
    }

    Map<String, Object> moderationItem(String kind, String recipeId, String ownerId, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", token(12));
        item.put("kind", kind);
        item.put("recipeId", recipeId);
        item.put("ownerId", ownerId);
        item.put("status", "pending");
        item.put("reason", reason);
        item.put("createdAt", Instant.now().toString());
        return item;
    }

    // --- Petits helpers -------------------------------------------------------------------------

    boolean rateLimited(String key, int limit, long windowMs) {
        long now = System.currentTimeMillis();
        List<Long> list = attempts.computeIfAbsent(key, k -> new ArrayList<>());
        synchronized (list) {
            list.removeIf(time -> now - time >= windowMs);
            list.add(now);
            return list.size() > limit;
        }
    }

    String token(int length) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, length);
    }

    String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String cleanText(Object value, int max) {
        String text = text(value).replace("\u0000", "").trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    String firstText(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            if (map.get(key) != null && !text(map.get(key)).isBlank()) {
                return text(map.get(key));
            }
        }
        return "";
    }

    Result error(int status, String code) {
        return new Result(status, errorBody(code));
    }

    Map<String, Object> errorBody(String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        return body;
    }

    Map<String, Object> okBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        return body;
    }
}
