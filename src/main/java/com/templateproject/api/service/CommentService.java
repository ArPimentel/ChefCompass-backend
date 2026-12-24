package com.templateproject.api.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

// Commentaires et avis (lot 3) : mêmes règles que Node.
// Langage grossier jamais publié ni stocké, sanctions progressives :
// 1 avertissement, 2 silence 24 h, 3 ban 7 jours, grave ban direct.
@Service
public class CommentService {

    private final MemberSupport support;
    private final ProfanityFilter profanity;
    private final DeletionRequestService deletions;

    public CommentService(MemberSupport support, ProfanityFilter profanity,
                   DeletionRequestService deletions) {
        this.support = support;
        this.profanity = profanity;
        this.deletions = deletions;
    }

    public MemberSupport.Result list(String authorization, String recipeId) {
        Map<String, Object> recipe = support.recipeById(recipeId);
        Map<String, Object> viewer = support.optionalViewer(authorization);
        boolean admin = support.isAdminViewer(viewer);
        Map<String, Map<String, Object>> byId = support.usersByIdOrEmpty();
        if (recipe == null || (!admin && !support.isRecipePublic(recipe, byId))) {
            return support.error(404, "not-found");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> reviews = new ArrayList<>(support.data.rowsOrEmpty("cc_reviews"));
        reviews.sort(Comparator.comparing(review -> support.text(review.get("createdAt"))));
        for (Map<String, Object> review : reviews) {
            if (!support.text(recipe.get("id")).equals(support.text(review.get("recipeId")))) {
                continue;
            }
            if (!admin) {
                Map<String, Object> author = byId.get(support.text(review.get("userId")));
                if (!"approved".equals(review.getOrDefault("moderationStatus", "approved"))
                        || (author != null && (support.auth.isBanned(author)
                                || support.auth.isPaused(author)))
                        || (viewer != null && author != null
                                && support.eitherBlocked(viewer, author))) {
                    continue;
                }
            }
            out.add(support.publicComment(review, byId));
        }
        return new MemberSupport.Result(200, out);
    }

    public synchronized MemberSupport.Result add(String authorization, String recipeId, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if (support.auth.isPaused(user)) {
            return support.pausedRefusal();
        }
        if (!"approved".equals(user.get("moderationStatus"))) {
            return support.pendingRefusal(user);
        }
        if (support.rateLimited("comment:" + user.get("id"), 20, 60_000)) {
            return support.error(429, "rate-limited");
        }
        Map<String, Object> recipe = support.recipeById(recipeId);
        Map<String, Map<String, Object>> byId = support.usersById();
        if (recipe == null || !support.isRecipePublic(recipe, byId)) {
            return support.error(404, "not-found");
        }
        Map<String, Object> owner = recipe.get("ownerId") == null ? null
                : byId.get(support.text(recipe.get("ownerId")));
        if (owner != null && support.eitherBlocked(user, owner)) {
            return support.error(403, "blocked");
        }
        Object rawContent = input.containsKey("content") ? input.get("content")
                : input.get("comment");
        String content = support.cleanText(rawContent, 1000);
        if (content.length() < 2) {
            Map<String, Object> body = support.errorBody("comment-too-short");
            body.put("fields", List.of("comment"));
            return new MemberSupport.Result(400, body);
        }
        String mutedUntil = commentMutedUntil(user);
        if (mutedUntil != null) {
            Map<String, Object> body = support.errorBody("comment-muted");
            body.put("mutedUntil", mutedUntil);
            return new MemberSupport.Result(403, body);
        }
        ProfanityFilter.Result language = profanity.check(content);
        if (language.blocked()) {
            Map<String, Object> sanction = applySanction(user, language.severe());
            if (sanction == null) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = support.errorBody("comment-language-blocked");
            body.putAll(sanction);
            return new MemberSupport.Result(403, body);
        }
        Double rating = rating(input.get("rating"));
        if (rating == null || !(rating == 0
                || (rating >= 0.5 && rating <= 5 && rating * 2 == Math.rint(rating * 2)))) {
            Map<String, Object> body = support.errorBody("invalid-rating");
            body.put("fields", List.of("rating"));
            return new MemberSupport.Result(400, body);
        }

        Map<String, Object> review = new LinkedHashMap<>();
        review.put("id", support.token(16));
        review.put("recipeId", support.text(recipe.get("id")));
        review.put("userId", user.get("id"));
        review.put("authorName", support.displayName(user));
        review.put("rating", rating == Math.rint(rating) ? (Object) (long) Math.rint(rating) : rating);
        review.put("comment", content);
        review.put("content", content);
        review.put("moderationStatus", "approved");
        review.put("createdAt", Instant.now().toString());
        if (!support.data.save("cc_reviews", review)) {
            return support.error(503, "persistence-failed");
        }
        if (owner != null && !support.text(owner.get("id")).equals(support.text(user.get("id")))) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("actorId", user.get("id"));
            fields.put("actorName", support.senderDisplayName(user));
            fields.put("recipeId", support.text(recipe.get("id")));
            fields.put("recipeName", support.recipeLabel(recipe));
            fields.put("recipeSlug", support.firstText(recipe, "slug", "recipeSlug"));
            fields.put("commentId", review.get("id"));
            support.notify(support.text(owner.get("id")), "comment-created", fields);
        }
        return new MemberSupport.Result(201, support.publicComment(review, byId));
    }

    public synchronized MemberSupport.Result report(String authorization, String commentId,
                                Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if (support.auth.isPaused(user)) {
            return support.pausedRefusal();
        }
        if (!"approved".equals(user.get("moderationStatus"))) {
            return support.pendingRefusal(user);
        }
        Map<String, Object> comment = null;
        for (Map<String, Object> review : support.data.rows("cc_reviews")) {
            if (commentId.equals(support.text(review.get("id")))
                    && "approved".equals(review.getOrDefault("moderationStatus", "approved"))) {
                comment = review;
                break;
            }
        }
        if (comment == null) {
            return support.error(404, "not-found");
        }
        if (support.text(comment.get("userId")).equals(support.text(user.get("id")))) {
            return support.error(400, "cannot-report-own-content");
        }
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if ("content-report".equals(item.get("kind"))
                    && "pending".equals(item.get("status"))
                    && "comment".equals(item.get("contentType"))
                    && commentId.equals(support.text(item.get("contentId")))
                    && support.text(user.get("id")).equals(support.text(item.get("reporterId")))) {
                Map<String, Object> body = support.okBody();
                body.put("reported", true);
                body.put("duplicate", true);
                body.put("reportId", item.get("id"));
                return new MemberSupport.Result(200, body);
            }
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", support.token(12));
        item.put("kind", "content-report");
        item.put("contentType", "comment");
        item.put("contentId", comment.get("id"));
        item.put("ownerId", comment.get("userId"));
        item.put("reporterId", user.get("id"));
        item.put("reporterName", support.displayName(user));
        item.put("recipeId", support.text(comment.get("recipeId")));
        item.put("conversationId", null);
        item.put("snapshot", support.cleanText(
                support.firstText(comment, "content", "comment"), 500));
        item.put("status", "pending");
        item.put("reason", support.cleanText(
                input.get("reason") == null ? "reported-by-member" : input.get("reason"), 120));
        item.put("createdAt", Instant.now().toString());
        if (!support.saveModerationItem(item)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "content-report");
        event.put("queueId", item.get("id"));
        event.put("contentType", "comment");
        event.put("contentId", comment.get("id"));
        event.put("reporterId", user.get("id"));
        event.put("reporterName", support.displayName(user));
        event.put("createdAt", item.get("createdAt"));
        support.adminNotifier.notifyAdmin(event);

        Map<String, Object> body = support.okBody();
        body.put("reported", true);
        body.put("duplicate", false);
        body.put("reportId", item.get("id"));
        return new MemberSupport.Result(201, body);
    }

    public MemberSupport.Result delete(String authorization, String commentId, String ip) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        if (support.rateLimited("deletion-request:" + check.user().get("id") + ":" + ip,
                20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        return deletions.request(check.user(),
                List.of(Map.of("type", "review", "id", commentId)), null);
    }

    // --- Sanctions ----------------------------------------------------------------------------

    private String commentMutedUntil(Map<String, Object> user) {
        String until = support.text(user.get("commentMutedUntil"));
        if (until.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(until).isAfter(Instant.now()) ? until : null;
        } catch (Exception e) {
            return null;
        }
    }

    // Retourne null si la sanction n'a pas pu être persistée.
    private Map<String, Object> applySanction(Map<String, Object> user, boolean severe) {
        String lang = lang(user);
        long lastOffense = parseInstant(user.get("lastCommentOffenseAt"));
        int offenses = lastOffense == 0
                || System.currentTimeMillis() - lastOffense > 90L * 86_400_000
                ? 0 : intValue(user.get("commentOffenses"));
        offenses++;
        user.put("commentOffenses", offenses);
        user.put("lastCommentOffenseAt", Instant.now().toString());
        String reason = switch (lang) {
            case "es" -> "Lenguaje grosero o inapropiado en un comentario";
            case "en" -> "Rude or inappropriate language in a comment";
            default -> "Langage grossier ou inapproprié dans un commentaire";
        };

        String sanction;
        String notifyType;
        Map<String, Object> notifyFields = new LinkedHashMap<>();
        String untilIso = null;
        if (severe || offenses >= 3) {
            sanction = "banned";
            untilIso = Instant.now().plusSeconds(7L * 86_400).toString();
            user.put("moderationStatus", "banned");
            user.put("accountStatus", "banned");
            user.put("banReason", reason);
            user.put("bannedAt", Instant.now().toString());
            user.put("bannedUntil", untilIso);
            user.put("sessions", new ArrayList<>());
            user.put("sessionTokenHash", null);
            notifyType = "profile-banned";
            notifyFields.put("banReason", reason);
            notifyFields.put("bannedUntil", untilIso);
        } else if (offenses == 2) {
            sanction = "muted";
            untilIso = Instant.now().plusSeconds(24L * 3600).toString();
            user.put("commentMutedUntil", untilIso);
            notifyType = "comment-muted";
            notifyFields.put("mutedUntil", untilIso);
        } else {
            sanction = "warning";
            notifyType = "comment-warning";
        }
        if (!support.users.save(user)) {
            return null;
        }
        support.notify(support.text(user.get("id")), notifyType, notifyFields);
        support.mailer.sendCommentSanction(user, sanction, untilIso);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sanction", sanction);
        body.put("offenseCount", offenses);
        body.put("mutedUntil", user.get("commentMutedUntil"));
        body.put("bannedUntil", user.get("bannedUntil"));
        return body;
    }

    private Double rating(Object value) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return 0.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private long parseInstant(Object value) {
        try {
            return Instant.parse(support.text(value)).toEpochMilli();
        } catch (Exception e) {
            return 0;
        }
    }

    private String lang(Map<String, Object> user) {
        String lang = support.text(user.get("lang"));
        return List.of("fr", "en", "es").contains(lang) ? lang : "fr";
    }

    // Format de date des e-mails de sanction, Europe/Paris comme Node.
    static String formatSanctionDate(String iso, String lang) {
        Locale locale = switch (lang) {
            case "es" -> Locale.forLanguageTag("es-ES");
            case "en" -> Locale.forLanguageTag("en-GB");
            default -> Locale.forLanguageTag("fr-FR");
        };
        return DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'à' HH:mm", locale)
                .withZone(ZoneId.of("Europe/Paris")).format(Instant.parse(iso));
    }
}
