package com.templateproject.api.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

// Social (lot 4) : amis, conversations, messages et notifications.
// Mêmes chemins, réponses et codes d'erreur que Node, tables cc_* JSONB.
// L'admin reste invisible : contact initié par lui seulement, fil direct
// non répondable par défaut, aucune invitation dans les deux sens.
@Service
public class SocialService {

    private static final List<String> NOTIF_CATEGORIES =
            List.of("messages", "invitations", "recipes", "comments", "account");
    private static final List<String> REACTIONS =
            List.of("❤️", "😂", "😮", "😢", "😡", "👍");
    private static final Map<String, Map<String, String>> SHARE_PRESETS = Map.of(
            "look", Map.of(
                    "fr", "Regarde cette recette, elle pourrait te plaire ! 👀",
                    "en", "Take a look at this recipe, you might like it! 👀",
                    "es", "¡Mira esta receta, te puede gustar! 👀"),
            "taste", Map.of(
                    "fr", "Il faut absolument que tu goûtes ça ! 😋",
                    "en", "You have to taste this one! 😋",
                    "es", "¡Tienes que probar esto! 😋"),
            "tonight", Map.of(
                    "fr", "Une idée pour le dîner de ce soir ? 🍽️",
                    "en", "Idea for tonight's dinner? 🍽️",
                    "es", "¿Una idea para la cena de esta noche? 🍽️"));

    private final MemberSupport support;
    private final DeletionRequestService deletions;
    private final TranslationService translations;

    public SocialService(MemberSupport support, DeletionRequestService deletions,
                         TranslationService translations) {
        this.support = support;
        this.deletions = deletions;
        this.translations = translations;
    }

    // --- Conversations : liste -------------------------------------------------------

    public synchronized MemberSupport.Result conversations(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        String userId = id(user);
        Map<String, Map<String, Object>> byId = support.usersById();
        List<Map<String, Object>> allMessages = messages();
        Map<String, Map<String, Object>> recipesById = recipesById();
        List<Map<String, Object>> out = new ArrayList<>();

        for (Map<String, Object> conversation : conversations()) {
            String from = text(conversation.get("from"));
            String to = text(conversation.get("to"));
            if (!from.equals(userId) && !to.equals(userId)) {
                continue;
            }
            if ("pending".equals(conversation.get("status"))
                    && involvesAdmin(conversation, byId)) {
                continue;
            }
            String otherId = from.equals(userId) ? to : from;
            Map<String, Object> other = byId.get(otherId);
            if (!Boolean.TRUE.equals(conversation.get("adminDirect"))
                    && support.eitherBlocked(user, other)) {
                continue;
            }
            Map<String, Object> prefs = prefs(conversation, userId);
            String deletedAt = text(prefs.get("deletedAt"));
            List<Map<String, Object>> thread = allMessages.stream()
                    .filter(message -> text(conversation.get("id"))
                            .equals(text(message.get("conversationId"))))
                    .filter(message -> "approved".equals(
                            message.getOrDefault("moderationStatus", "approved")))
                    .filter(message -> !hiddenFor(message).contains(userId))
                    .filter(message -> deletedAt.isBlank()
                            || text(message.get("createdAt")).compareTo(deletedAt) > 0)
                    .sorted(Comparator.comparing(
                            message -> text(message.get("createdAt"))))
                    .toList();
            Map<String, Object> last = thread.isEmpty() ? null : thread.get(thread.size() - 1);
            boolean deletedForMe = !deletedAt.isBlank() && last == null;
            if (deletedForMe) {
                continue;
            }
            Map<String, Object> shared = conversation.get("recipeId") == null ? null
                    : recipesById.get(text(conversation.get("recipeId")));
            Map<String, Object> item = new LinkedHashMap<>(conversation);
            item.remove("prefs");
            item.put("replyable", other == null ? false
                    : Boolean.TRUE.equals(conversation.get("adminDirect"))
                            ? Boolean.TRUE.equals(conversation.get("replyable")) : true);
            item.put("otherDeleted", other == null);
            item.put("pinned", Boolean.TRUE.equals(prefs.get("pinned")));
            item.put("muted", Boolean.TRUE.equals(prefs.get("muted")));
            item.put("deletedForMe", false);
            item.put("isConnectionRequest",
                    !Boolean.TRUE.equals(conversation.get("adminDirect")));
            item.put("direction", from.equals(userId) ? "sent" : "received");
            item.put("unreadCount", Boolean.TRUE.equals(prefs.get("muted"))
                    && !Boolean.TRUE.equals(conversation.get("adminDirect")) ? 0
                    : thread.stream()
                            .filter(message -> userId.equals(text(message.get("recipientId")))
                                    && message.get("readAt") == null)
                            .count());
            item.put("lastMessage", last == null ? null
                    : publicMessage(last, byId, recipesById));
            item.put("otherId", otherId);
            item.put("otherName", other == null ? "Chef not found"
                    : support.senderDisplayName(other));
            item.put("otherRole", other == null ? "" : other.getOrDefault("role", ""));
            item.put("otherPhoto", other != null && !"admin".equals(other.get("role"))
                    ? other.get("photo") : null);
            item.put("otherOnline", other != null && support.isOnline(other));
            item.put("recipeName", shared != null
                    ? support.firstText(shared, "name", "title", "recipe_name")
                    : text(conversation.get("recipeName")));
            out.add(item);
        }
        out.sort(Comparator
                .comparing((Map<String, Object> item) ->
                        Boolean.TRUE.equals(item.get("pinned")))
                .thenComparing(item -> {
                    Object last = item.get("lastMessage");
                    if (last instanceof Map<?, ?> map) {
                        return text(map.get("createdAt"));
                    }
                    return support.firstText(item, "updatedAt", "createdAt");
                })
                .reversed());
        return new MemberSupport.Result(200, out);
    }

    // --- Demandes de connexion et amis -------------------------------------------------

    public synchronized MemberSupport.Result requestConversation(
            String authorization, Map<String, Object> input) {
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
        String recipientId = text(input.get("userId"));
        if (recipientId.isBlank() || recipientId.equals(id(user))) {
            return support.error(400, "invalid-recipient");
        }
        Map<String, Object> recipient = support.users.findById(recipientId);
        if ("admin".equals(user.get("role"))
                || (recipient != null && "admin".equals(recipient.get("role")))) {
            return support.error(403, "admin-contact-only");
        }
        if (recipient == null || support.auth.isPaused(recipient)
                || support.auth.isBanned(recipient)
                || !"approved".equals(recipient.get("moderationStatus"))) {
            return support.error(403, "recipient-unavailable");
        }
        if (support.eitherBlocked(user, recipient)) {
            return support.error(403, "blocked");
        }
        for (Map<String, Object> conversation : conversations()) {
            if (id(user).equals(text(conversation.get("from")))
                    && recipientId.equals(text(conversation.get("to")))
                    && !"rejected".equals(conversation.get("status"))
                    && conversation.get("recipeId") == null) {
                return new MemberSupport.Result(200, conversation);
            }
        }
        Map<String, Object> conversation = new LinkedHashMap<>();
        conversation.put("id", support.token(12));
        conversation.put("from", id(user));
        conversation.put("to", recipientId);
        conversation.put("status", "pending");
        conversation.put("createdAt", Instant.now().toString());
        if (!saveConversation(conversation)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actorId", id(user));
        fields.put("actorName", support.senderDisplayName(user));
        fields.put("conversationId", conversation.get("id"));
        support.notify(recipientId, "request-received", fields);
        return new MemberSupport.Result(201, conversation);
    }

    public synchronized MemberSupport.Result approveOrReject(
            String authorization, String conversationId, boolean approve) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> conversation = conversationById(conversationId);
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(conversation.get("to")))) {
            return support.error(403, "forbidden");
        }
        Map<String, Map<String, Object>> byId = support.usersById();
        if (involvesAdmin(conversation, byId)) {
            return support.error(403, "admin-contact-only");
        }
        Map<String, Object> sender = byId.get(text(conversation.get("from")));
        if (approve && (support.auth.isPaused(user)
                || (sender != null && support.auth.isPaused(sender)))) {
            return support.pausedRefusal();
        }
        if (approve && sender == null) {
            Map<String, Object> body = support.errorBody("recipient-unavailable");
            body.put("otherDeleted", true);
            return new MemberSupport.Result(403, body);
        }
        if (approve && support.eitherBlocked(user, sender)) {
            return support.error(403, "blocked");
        }
        boolean wasApproved = "approved".equals(conversation.get("status"));
        conversation.put("status", approve ? "approved" : "rejected");
        conversation.put("updatedAt", Instant.now().toString());
        if (!saveConversation(conversation)) {
            return support.error(503, "persistence-failed");
        }
        if (approve && !wasApproved && conversation.get("recipeId") != null
                && sender != null
                && messages().stream().noneMatch(message ->
                        conversationId.equals(text(message.get("conversationId")))
                                && text(conversation.get("recipeId"))
                                        .equals(text(message.get("recipeId"))))) {
            createMessage(conversation, sender, "",
                    text(conversation.get("recipeId")), null, false, null);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actorId", id(user));
        fields.put("actorName", support.senderDisplayName(user));
        fields.put("conversationId", conversation.get("id"));
        fields.put("recipeId", conversation.get("recipeId"));
        support.notify(text(conversation.get("from")),
                approve ? "request-approved" : "request-rejected", fields);
        return new MemberSupport.Result(200, conversation);
    }

    public synchronized MemberSupport.Result cancelConversation(
            String authorization, String conversationId) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> conversation = conversationById(conversationId);
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(conversation.get("from")))
                && !id(user).equals(text(conversation.get("to")))) {
            return support.error(403, "forbidden");
        }
        if (!deleteConversationAndMessages(conversationId)) {
            return support.error(503, "persistence-failed");
        }
        String otherId = id(user).equals(text(conversation.get("from")))
                ? text(conversation.get("to")) : text(conversation.get("from"));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actorId", id(user));
        fields.put("actorName", support.senderDisplayName(user));
        fields.put("conversationId", conversationId);
        fields.put("recipeId", conversation.get("recipeId"));
        support.notify(otherId, "request-cancelled", fields);
        Map<String, Object> body = support.okBody();
        body.put("cancelled", conversationId);
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result friends(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        String userId = id(check.user());
        Map<String, Map<String, Object>> byId = support.usersById();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Map<String, Object> conversation : conversations()) {
            if (!"approved".equals(conversation.get("status"))
                    || Boolean.TRUE.equals(conversation.get("adminDirect"))) {
                continue;
            }
            if (userId.equals(text(conversation.get("from")))) {
                ids.add(text(conversation.get("to")));
            } else if (userId.equals(text(conversation.get("to")))) {
                ids.add(text(conversation.get("from")));
            }
        }
        // Ami supprimé : hors liste, discussion conservée « Chef introuvable ».
        return new MemberSupport.Result(200,
                ids.stream().filter(byId::containsKey).toList());
    }

    public synchronized MemberSupport.Result deleteFriend(
            String authorization, String friendId) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        String userId = id(check.user());
        boolean ok = true;
        for (Map<String, Object> conversation : conversations()) {
            String from = text(conversation.get("from"));
            String to = text(conversation.get("to"));
            if ((from.equals(userId) && to.equals(friendId))
                    || (to.equals(userId) && from.equals(friendId))) {
                ok &= deleteConversationAndMessages(text(conversation.get("id")));
            }
        }
        return ok ? new MemberSupport.Result(200, support.okBody())
                : support.error(503, "persistence-failed");
    }

    // --- Partage de recette -------------------------------------------------------------

    public synchronized MemberSupport.Result shareRecipe(
            String authorization, Map<String, Object> input) {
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
        List<String> batchIds = null;
        if (input.get("userIds") instanceof List<?> list) {
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (Object item : list) {
                String value = text(item);
                if (!value.isBlank() && !value.equals(id(user))) {
                    unique.add(value);
                }
            }
            batchIds = unique.stream().limit(50).toList();
        }
        String recipientId = text(input.get("userId"));
        String recipeId = text(input.get("recipeId"));
        if ((recipientId.isBlank() && (batchIds == null || batchIds.isEmpty()))
                || recipientId.equals(id(user)) || recipeId.isBlank()) {
            return support.error(400, "invalid-share");
        }
        Map<String, Object> shared = support.recipeById(recipeId);
        if (shared == null || !"approved".equals(shared.get("moderationStatus"))) {
            return support.error(404, "recipe-not-found");
        }
        String messageText = support.cleanText(input.get("text"), 2000);
        if (messageText.isBlank()) {
            messageText = sharePreset(text(input.get("preset")),
                    text(input.getOrDefault("lang", user.get("lang"))));
        }

        if (batchIds != null) {
            Map<String, Map<String, Object>> byId = support.usersById();
            List<Map<String, Object>> results = new ArrayList<>();
            for (String targetId : batchIds) {
                Map<String, Object> recipient = byId.get(targetId);
                Map<String, Object> conversation = approvedConversation(id(user), targetId);
                boolean available = recipient != null
                        && "approved".equals(recipient.get("moderationStatus"))
                        && (!"admin".equals(recipient.get("role"))
                                || "admin".equals(user.get("role")))
                        && !support.auth.isPaused(recipient)
                        && !support.eitherBlocked(user, recipient)
                        && Boolean.TRUE.equals(recipient.get("verified"));
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("userId", targetId);
                if (!available || conversation == null) {
                    result.put("ok", false);
                    result.put("error", "connection-not-approved");
                } else {
                    Map<String, Object> message = createMessage(
                            conversation, user, messageText, recipeId, null, false, null);
                    if (message == null) {
                        result.put("ok", false);
                        result.put("error", "persistence-failed");
                    } else {
                        result.put("ok", true);
                        result.put("conversationId", conversation.get("id"));
                        result.put("message", publicMessage(message, byId, recipesById()));
                    }
                }
                results.add(result);
            }
            boolean anyOk = results.stream()
                    .anyMatch(result -> Boolean.TRUE.equals(result.get("ok")));
            boolean allOk = results.stream()
                    .allMatch(result -> Boolean.TRUE.equals(result.get("ok")));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", allOk);
            body.put("results", results);
            return new MemberSupport.Result(anyOk ? 201 : 403, body);
        }

        Map<String, Object> target = support.users.findById(recipientId);
        if (target != null && "admin".equals(target.get("role"))
                && !"admin".equals(user.get("role"))) {
            return support.error(403, "admin-contact-only");
        }
        Map<String, Object> existing = null;
        for (Map<String, Object> conversation : conversations()) {
            if (!"rejected".equals(conversation.get("status"))
                    && between(conversation, id(user), recipientId)) {
                existing = conversation;
                break;
            }
        }
        if ("admin".equals(user.get("role"))
                && (existing == null || !"approved".equals(existing.get("status")))) {
            return support.error(403, "admin-contact-only");
        }
        if ((target == null && existing != null)
                || (target != null && (support.auth.isPaused(target)
                        || support.auth.isBanned(target)
                        || support.eitherBlocked(user, target)))) {
            Map<String, Object> body = support.errorBody("recipient-unavailable");
            body.put("otherDeleted", target == null);
            return new MemberSupport.Result(403, body);
        }
        if (existing != null && "approved".equals(existing.get("status"))) {
            Map<String, Object> message = createMessage(
                    existing, user, messageText, recipeId, null, false, null);
            if (message == null) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> body = new LinkedHashMap<>(existing);
            body.put("message", publicMessage(
                    message, support.usersById(), recipesById()));
            return new MemberSupport.Result(201, body);
        }
        if (existing != null) {
            existing.put("recipeId", recipeId);
            existing.put("updatedAt", Instant.now().toString());
            if (!saveConversation(existing)) {
                return support.error(503, "persistence-failed");
            }
            return new MemberSupport.Result(200, existing);
        }
        Map<String, Object> conversation = new LinkedHashMap<>();
        conversation.put("id", support.token(12));
        conversation.put("from", id(user));
        conversation.put("to", recipientId);
        conversation.put("recipeId", recipeId);
        conversation.put("status", "pending");
        conversation.put("createdAt", Instant.now().toString());
        if (!saveConversation(conversation)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actorId", id(user));
        fields.put("actorName", support.senderDisplayName(user));
        fields.put("conversationId", conversation.get("id"));
        fields.put("recipeId", recipeId);
        fields.put("recipeName", support.recipeLabel(shared));
        support.notify(recipientId, "request-received", fields);
        return new MemberSupport.Result(201, conversation);
    }

    // --- Messages d'une conversation ------------------------------------------------------

    public synchronized MemberSupport.Result messages(
            String authorization, String conversationId, Integer limitInput) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> conversation = conversationById(conversationId);
        MemberSupport.Result refusal = threadRefusal(user, conversation);
        if (refusal != null) {
            return refusal;
        }
        int limit = Math.min(100, Math.max(1, limitInput == null ? 50 : limitInput));
        String deletedAt = text(prefs(conversation, id(user)).get("deletedAt"));
        List<Map<String, Object>> list = messages().stream()
                .filter(message -> conversationId.equals(text(message.get("conversationId"))))
                .filter(message -> !"deleted".equals(
                        message.getOrDefault("moderationStatus", "approved")))
                .filter(message -> !hiddenFor(message).contains(id(user)))
                .filter(message -> deletedAt.isBlank()
                        || text(message.get("createdAt")).compareTo(deletedAt) > 0)
                .sorted(Comparator.comparing(message -> text(message.get("createdAt"))))
                .toList();
        if (list.size() > limit) {
            list = list.subList(list.size() - limit, list.size());
        }
        Map<String, Map<String, Object>> byId = support.usersById();
        Map<String, Map<String, Object>> recipesById = recipesById();
        String otherId = otherId(conversation, id(user));
        Map<String, Object> other = byId.get(otherId);
        Map<String, Object> pinned = null;
        if (conversation.get("pinnedMessageId") != null) {
            Map<String, Object> found = messageById(
                    text(conversation.get("pinnedMessageId")));
            if (found != null && "approved".equals(
                    found.getOrDefault("moderationStatus", "approved"))) {
                pinned = publicMessage(found, byId, recipesById);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conversationId", conversationId);
        body.put("adminDirect", Boolean.TRUE.equals(conversation.get("adminDirect")));
        body.put("otherDeleted", other == null);
        body.put("otherName", other == null ? "Chef not found"
                : support.senderDisplayName(other));
        body.put("otherPhoto", other != null && !"admin".equals(other.get("role"))
                ? other.get("photo") : null);
        body.put("replyable", other == null ? false
                : Boolean.TRUE.equals(conversation.get("adminDirect"))
                        ? Boolean.TRUE.equals(conversation.get("replyable")) : true);
        body.put("messages", list.stream()
                .map(message -> publicMessage(message, byId, recipesById)).toList());
        body.put("pinnedMessage", pinned);
        body.put("unreadCount", list.stream()
                .filter(message -> id(user).equals(text(message.get("recipientId")))
                        && message.get("readAt") == null
                        && "approved".equals(
                                message.getOrDefault("moderationStatus", "approved")))
                .count());
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result sendMessage(
            String authorization, String conversationId, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> conversation = conversationById(conversationId);
        MemberSupport.Result refusal = threadRefusal(user, conversation);
        if (refusal != null) {
            return refusal;
        }
        Map<String, Object> other = support.users.findById(otherId(conversation, id(user)));
        if (other == null) {
            Map<String, Object> body = support.errorBody("recipient-unavailable");
            body.put("otherDeleted", true);
            body.put("replyable", false);
            return new MemberSupport.Result(403, body);
        }
        if (Boolean.TRUE.equals(conversation.get("adminDirect"))
                && !"admin".equals(user.get("role"))
                && !Boolean.TRUE.equals(conversation.get("replyable"))) {
            Map<String, Object> body = support.errorBody("replies-disabled");
            body.put("replyable", false);
            return new MemberSupport.Result(403, body);
        }
        if (!Boolean.TRUE.equals(conversation.get("adminDirect"))
                && support.auth.isPaused(user)) {
            return support.pausedRefusal();
        }
        if (support.auth.isPaused(other) || support.auth.isBanned(other)) {
            return support.error(403, "recipient-unavailable");
        }
        if (!Boolean.TRUE.equals(conversation.get("adminDirect"))) {
            if (support.eitherBlocked(user, other)) {
                return support.error(403, "blocked");
            }
            if ("admin".equals(other.get("role")) && !"admin".equals(user.get("role"))) {
                return support.error(403, "admin-contact-only");
            }
        }
        if (support.rateLimited("message:" + id(user), 60, 60_000)) {
            return support.error(429, "rate-limited");
        }
        Object rawText = input.containsKey("text") ? input.get("text") : input.get("message");
        String messageText = support.cleanText(rawText, 2000);
        String recipeId = input.get("recipeId") == null
                ? null : text(input.get("recipeId"));
        if (messageText.isBlank() && (recipeId == null || recipeId.isBlank())) {
            Map<String, Object> body = support.errorBody("message-empty");
            body.put("fields", List.of("text"));
            return new MemberSupport.Result(400, body);
        }
        if (recipeId != null && !recipeId.isBlank()) {
            Map<String, Object> shared = support.recipeById(recipeId);
            if (shared == null || !"approved".equals(shared.get("moderationStatus"))) {
                return support.error(404, "recipe-not-found");
            }
        }
        Map<String, Object> replyTo = null;
        if (input.get("replyToId") != null) {
            replyTo = messageById(text(input.get("replyToId")));
            if (replyTo == null
                    || !conversationId.equals(text(replyTo.get("conversationId")))
                    || !"approved".equals(
                            replyTo.getOrDefault("moderationStatus", "approved"))) {
                return support.error(400, "reply-target-not-found");
            }
        }
        Map<String, Object> message = createMessage(
                conversation, user, messageText, recipeId, replyTo, false, null);
        if (message == null) {
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(201,
                publicMessage(message, support.usersById(), recipesById()));
    }

    private MemberSupport.Result threadRefusal(
            Map<String, Object> user, Map<String, Object> conversation) {
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(conversation.get("from")))
                && !id(user).equals(text(conversation.get("to")))) {
            return support.error(403, "forbidden");
        }
        if (!"approved".equals(conversation.get("status"))) {
            Map<String, Object> body = support.errorBody("connection-not-approved");
            body.put("status", conversation.get("status"));
            return new MemberSupport.Result(403, body);
        }
        if (!Boolean.TRUE.equals(conversation.get("adminDirect"))
                && support.auth.isPaused(user)) {
            return support.pausedRefusal();
        }
        if (!Boolean.TRUE.equals(conversation.get("adminDirect"))
                && !"approved".equals(user.get("moderationStatus"))) {
            return support.pendingRefusal(user);
        }
        return null;
    }

    public synchronized MemberSupport.Result markRead(
            String authorization, String conversationId) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> conversation = conversationById(conversationId);
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        if (!id(check.user()).equals(text(conversation.get("from")))
                && !id(check.user()).equals(text(conversation.get("to")))) {
            return support.error(403, "forbidden");
        }
        int marked = 0;
        for (Map<String, Object> message : messages()) {
            if (conversationId.equals(text(message.get("conversationId")))
                    && id(check.user()).equals(text(message.get("recipientId")))
                    && message.get("readAt") == null) {
                message.put("readAt", Instant.now().toString());
                if (!saveMessage(message)) {
                    return support.error(503, "persistence-failed");
                }
                marked++;
            }
        }
        Map<String, Object> body = support.okBody();
        body.put("marked", marked);
        body.put("unreadCount", 0);
        return new MemberSupport.Result(200, body);
    }

    // --- Actions sur un message -------------------------------------------------------------

    public synchronized MemberSupport.Result messageAction(
            String authorization, String messageId, String action,
            Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> message = messageById(messageId);
        if (message == null || !"approved".equals(
                message.getOrDefault("moderationStatus", "approved"))) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(message.get("senderId")))
                && !id(user).equals(text(message.get("recipientId")))) {
            return support.error(403, "forbidden");
        }
        Map<String, Object> conversation =
                conversationById(text(message.get("conversationId")));

        switch (action) {
            case "reaction" -> {
                String emoji = text(input.get("emoji"));
                if (!REACTIONS.contains(emoji)) {
                    return support.error(400, "invalid-reaction");
                }
                List<Map<String, Object>> reactions = reactions(message);
                Map<String, Object> mine = reactions.stream()
                        .filter(item -> id(user).equals(text(item.get("userId"))))
                        .findFirst().orElse(null);
                if (mine != null && emoji.equals(mine.get("emoji"))) {
                    reactions.remove(mine);
                } else if (mine != null) {
                    mine.put("emoji", emoji);
                } else {
                    Map<String, Object> reaction = new LinkedHashMap<>();
                    reaction.put("userId", id(user));
                    reaction.put("emoji", emoji);
                    reactions.add(reaction);
                }
                message.put("reactions", reactions);
                if (!saveMessage(message)) {
                    return support.error(503, "persistence-failed");
                }
                Map<String, Object> body = support.okBody();
                body.put("message", publicMessage(
                        message, support.usersById(), recipesById()));
                return new MemberSupport.Result(200, body);
            }
            case "pin" -> {
                if (conversation == null) {
                    return support.error(404, "not-found");
                }
                conversation.put("pinnedMessageId",
                        Boolean.FALSE.equals(input.get("pinned")) ? null : messageId);
                if (!saveConversation(conversation)) {
                    return support.error(503, "persistence-failed");
                }
                Map<String, Object> body = support.okBody();
                body.put("pinnedMessageId", conversation.get("pinnedMessageId"));
                body.put("pinnedMessage", conversation.get("pinnedMessageId") == null
                        ? null : publicMessage(
                                message, support.usersById(), recipesById()));
                return new MemberSupport.Result(200, body);
            }
            case "hide" -> {
                List<String> hidden = new ArrayList<>(hiddenFor(message));
                if (!hidden.contains(id(user))) {
                    hidden.add(id(user));
                }
                message.put("hiddenFor", hidden);
                if (!saveMessage(message)) {
                    return support.error(503, "persistence-failed");
                }
                Map<String, Object> body = support.okBody();
                body.put("hiddenForMe", true);
                return new MemberSupport.Result(200, body);
            }
            case "translate" -> {
                String targetLang = text(input.get("targetLang"));
                if (!List.of("fr", "en", "es").contains(targetLang)) {
                    Map<String, Object> body = support.errorBody("invalid-target-lang");
                    body.put("fields", List.of("targetLang"));
                    return new MemberSupport.Result(400, body);
                }
                if (text(message.get("text")).isBlank()) {
                    return support.error(400, "nothing-to-translate");
                }
                TranslationService.Result result = translations.translate(
                        List.of(text(message.get("text"))), targetLang, "auto");
                if (!result.ok()) {
                    Map<String, Object> body = support.errorBody(result.error());
                    body.put("configured", result.configured());
                    return new MemberSupport.Result(result.configured() ? 502 : 501, body);
                }
                Map<String, Object> body = support.okBody();
                body.put("configured", true);
                body.put("targetLang", targetLang);
                body.put("translatedText", result.translations().get(0));
                return new MemberSupport.Result(200, body);
            }
            case "forward" -> {
                return forward(user, message, input);
            }
            default -> {
                return support.error(404, "not-found");
            }
        }
    }

    private MemberSupport.Result forward(Map<String, Object> user,
                                         Map<String, Object> message,
                                         Map<String, Object> input) {
        List<Object> rawIds = input.get("userIds") instanceof List<?> list
                ? new ArrayList<>(list) : List.of(input.get("userId"));
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (Object raw : rawIds) {
            String value = text(raw);
            if (!value.isBlank() && !value.equals(id(user))) {
                unique.add(value);
            }
        }
        List<String> ids = unique.stream().limit(20).toList();
        if (ids.isEmpty()) {
            return support.error(400, "invalid-recipient");
        }
        Map<String, Map<String, Object>> byId = support.usersById();
        List<Map<String, Object>> results = new ArrayList<>();
        for (String recipientId : ids) {
            Map<String, Object> recipient = byId.get(recipientId);
            Map<String, Object> conversation = approvedConversation(id(user), recipientId);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("userId", recipientId);
            boolean available = recipient != null && conversation != null
                    && "approved".equals(recipient.get("moderationStatus"))
                    && !support.auth.isPaused(recipient)
                    && !support.auth.isBanned(recipient)
                    && !support.eitherBlocked(user, recipient)
                    && (!"admin".equals(recipient.get("role"))
                            || "admin".equals(user.get("role")));
            if (!available) {
                result.put("ok", false);
                result.put("error", "connection-not-approved");
            } else {
                String forwardedText = text(message.get("text"));
                if (forwardedText.isBlank() && message.get("recipeId") != null) {
                    forwardedText = sharePreset(text(input.get("preset")),
                            text(input.getOrDefault("lang", user.get("lang"))));
                }
                Map<String, Object> forwarded = createMessage(conversation, user,
                        forwardedText, textOrNull(message.get("recipeId")),
                        null, false, null);
                if (forwarded == null) {
                    result.put("ok", false);
                    result.put("error", "persistence-failed");
                } else {
                    result.put("ok", true);
                    result.put("conversationId", conversation.get("id"));
                    result.put("message", publicMessage(forwarded, byId, recipesById()));
                }
            }
            results.add(result);
        }
        boolean anyOk = results.stream()
                .anyMatch(result -> Boolean.TRUE.equals(result.get("ok")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", results.stream()
                .allMatch(result -> Boolean.TRUE.equals(result.get("ok"))));
        body.put("results", results);
        return new MemberSupport.Result(anyOk ? 201 : 403, body);
    }

    public synchronized MemberSupport.Result reportMessage(
            String authorization, String messageId, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> message = messageById(messageId);
        if (message == null || !"approved".equals(
                message.getOrDefault("moderationStatus", "approved"))) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(message.get("senderId")))
                && !id(user).equals(text(message.get("recipientId")))) {
            return support.error(403, "forbidden");
        }
        if (id(user).equals(text(message.get("senderId")))) {
            return support.error(400, "cannot-report-own-content");
        }
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if ("content-report".equals(item.get("kind"))
                    && "pending".equals(item.get("status"))
                    && "message".equals(item.get("contentType"))
                    && messageId.equals(text(item.get("contentId")))
                    && id(user).equals(text(item.get("reporterId")))) {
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
        item.put("contentType", "message");
        item.put("contentId", messageId);
        item.put("ownerId", message.get("senderId"));
        item.put("reporterId", id(user));
        item.put("reporterName", support.displayName(user));
        item.put("recipeId", message.get("recipeId") == null
                ? null : text(message.get("recipeId")));
        item.put("conversationId", message.get("conversationId"));
        item.put("snapshot", support.cleanText(message.get("text"), 500));
        item.put("status", "pending");
        String reason = support.cleanText(input.get("reason"), 120);
        item.put("reason", reason.isBlank() ? "reported-by-member" : reason);
        item.put("createdAt", Instant.now().toString());
        if (!support.saveModerationItem(item)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "content-report");
        event.put("queueId", item.get("id"));
        event.put("contentType", "message");
        event.put("contentId", messageId);
        event.put("reporterId", id(user));
        event.put("reporterName", support.displayName(user));
        event.put("createdAt", item.get("createdAt"));
        support.adminNotifier.notifyAdmin(event);
        Map<String, Object> body = support.okBody();
        body.put("reported", true);
        body.put("duplicate", false);
        body.put("reportId", item.get("id"));
        return new MemberSupport.Result(201, body);
    }

    public synchronized MemberSupport.Result deleteMessage(
            String authorization, String messageId, String ip) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> message = messageById(messageId);
        if (message == null) {
            return support.error(404, "not-found");
        }
        if (!id(user).equals(text(message.get("senderId")))
                && !List.of("admin", "moderator").contains(text(user.get("role")))) {
            return support.error(403, "forbidden");
        }
        // Admin supprimant son propre message : direct, confirmation simple.
        if ("admin".equals(user.get("role"))
                && id(user).equals(text(message.get("senderId")))) {
            message.put("text", "");
            message.put("recipeId", null);
            message.put("recipeName", "");
            message.put("recipeSlug", "");
            message.put("moderationStatus", "deleted");
            message.put("deletedAt", Instant.now().toString());
            if (!saveMessage(message)) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> conversation =
                    conversationById(text(message.get("conversationId")));
            if (conversation != null
                    && messageId.equals(text(conversation.get("pinnedMessageId")))) {
                conversation.put("pinnedMessageId", null);
                saveConversation(conversation);
            }
            Map<String, Object> body = support.okBody();
            body.put("deleted", true);
            body.put("direct", true);
            body.put("id", messageId);
            return new MemberSupport.Result(200, body);
        }
        if (support.rateLimited("deletion-request:" + id(user) + ":" + ip,
                20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        return deletions.request(user,
                List.of(Map.of("type", "message", "id", messageId)), null);
    }

    // --- Préférences de conversation et mode répondable --------------------------------------

    public synchronized MemberSupport.Result conversationPreferences(
            String authorization, String conversationId, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> conversation = conversationById(conversationId);
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        String userId = id(check.user());
        if (!userId.equals(text(conversation.get("from")))
                && !userId.equals(text(conversation.get("to")))) {
            return support.error(403, "forbidden");
        }
        Map<String, Object> allPrefs = mutablePrefs(conversation);
        Map<String, Object> mine = new LinkedHashMap<>(prefs(conversation, userId));
        if (input.get("pinned") instanceof Boolean pinned) {
            mine.put("pinned", pinned);
        }
        if (input.get("muted") instanceof Boolean muted) {
            mine.put("muted", muted);
        }
        if (Boolean.TRUE.equals(input.get("deleted"))) {
            mine.put("deletedAt", Instant.now().toString());
            mine.put("pinned", false);
        }
        if (Boolean.FALSE.equals(input.get("deleted"))) {
            mine.put("deletedAt", null);
        }
        allPrefs.put(userId, mine);
        conversation.put("prefs", allPrefs);
        if (!saveConversation(conversation)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("conversationId", conversationId);
        body.put("pinned", Boolean.TRUE.equals(mine.get("pinned")));
        body.put("muted", Boolean.TRUE.equals(mine.get("muted")));
        body.put("deleted", mine.get("deletedAt") != null);
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result setReplyable(
            String authorization, String conversationId, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if (!"admin".equals(user.get("role"))
                || !"approved".equals(user.get("moderationStatus"))
                || !Boolean.TRUE.equals(user.get("verified"))) {
            return support.error(403, "admin-session-required");
        }
        Map<String, Object> conversation = conversationById(conversationId);
        if (conversation == null) {
            return support.error(404, "not-found");
        }
        if (!Boolean.TRUE.equals(conversation.get("adminDirect"))
                || (!id(user).equals(text(conversation.get("from")))
                        && !id(user).equals(text(conversation.get("to"))))) {
            return support.error(403, "admin-direct-only");
        }
        if (!(input.get("replyable") instanceof Boolean replyable)) {
            Map<String, Object> body = support.errorBody("invalid-replyable");
            body.put("fields", List.of("replyable"));
            return new MemberSupport.Result(400, body);
        }
        conversation.put("replyable", replyable);
        conversation.put("updatedAt", Instant.now().toString());
        if (!saveConversation(conversation)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("conversationId", conversationId);
        body.put("adminDirect", true);
        body.put("replyable", replyable);
        return new MemberSupport.Result(200, body);
    }

    // --- Notifications ---------------------------------------------------------------------

    public synchronized MemberSupport.Result notifications(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Map<String, Object>> byId = support.usersById();
        Map<String, Map<String, Object>> conversationsById = new LinkedHashMap<>();
        for (Map<String, Object> conversation : conversations()) {
            conversationsById.put(text(conversation.get("id")), conversation);
        }
        List<String> muted = mutedCategories(user);
        List<Map<String, Object>> mine = notifications().stream()
                .filter(notification -> id(user).equals(text(notification.get("userId"))))
                .filter(notification -> !adminInvitation(notification, user, byId))
                .filter(notification -> {
                    Map<String, Object> conversation = conversationsById.get(
                            text(notification.get("conversationId")));
                    return conversation == null
                            || Boolean.TRUE.equals(conversation.get("adminDirect"))
                            || !Boolean.TRUE.equals(
                                    prefs(conversation, id(user)).get("muted"));
                })
                .sorted(Comparator.comparing(
                        (Map<String, Object> item) -> text(item.get("createdAt")))
                        .reversed())
                .limit(100)
                .toList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> notification : mine) {
            Map<String, Object> actor = notification.get("actorId") == null ? null
                    : byId.get(text(notification.get("actorId")));
            String category = category(text(notification.get("type")));
            Map<String, Object> item = new LinkedHashMap<>(notification);
            item.put("category", category);
            item.put("muted", muted.contains(category));
            if (notification.get("actorId") != null && actor == null) {
                item.put("actorName", "Chef not found");
            } else if (notification.get("actorName") != null) {
                item.put("actorName", support.normalizeAdminName(
                        notification.get("actorName"), actor));
            }
            item.put("actorPhoto", actor != null && !"admin".equals(actor.get("role"))
                    ? actor.get("photo") : null);
            out.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("notifications", out);
        body.put("unreadCount", unreadCount(user, byId, conversationsById));
        body.put("preferences", preferences(user));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result notificationPreferences(
            String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if (input.containsKey("mutedCategories")
                && !(input.get("mutedCategories") instanceof List<?>)) {
            return support.error(400, "invalid-preferences");
        }
        Map<String, Object> before = new LinkedHashMap<>(user);
        if (input.get("mutedCategories") instanceof List<?> list) {
            LinkedHashSet<String> clean = new LinkedHashSet<>();
            for (Object item : list) {
                if (NOTIF_CATEGORIES.contains(text(item))) {
                    clean.add(text(item));
                }
            }
            user.put("mutedNotificationCategories", new ArrayList<>(clean));
        }
        if (input.get("soundEnabled") instanceof Boolean sound) {
            user.put("notificationSoundEnabled", sound);
        }
        if (input.get("soundVolume") instanceof Number volume
                && Double.isFinite(volume.doubleValue())) {
            user.put("notificationSoundVolume",
                    Math.min(1, Math.max(0, volume.doubleValue())));
        }
        if (input.get("vibrationEnabled") instanceof Boolean vibration) {
            user.put("notificationVibrationEnabled", vibration);
        }
        if (!support.users.save(user)) {
            support.users.save(before);
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("preferences", preferences(user));
        body.put("unreadCount", unreadCount(user));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result markNotificationRead(
            String authorization, String notificationId) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        for (Map<String, Object> notification : notifications()) {
            if (notificationId.equals(text(notification.get("id")))
                    && id(check.user()).equals(text(notification.get("userId")))) {
                notification.put("read", true);
                if (!support.data.save("cc_notifications", notification)) {
                    return support.error(503, "persistence-failed");
                }
                Map<String, Object> body = support.okBody();
                body.put("notification", notification);
                body.put("unreadCount", unreadCount(check.user()));
                return new MemberSupport.Result(200, body);
            }
        }
        return support.error(404, "not-found");
    }

    public synchronized MemberSupport.Result markAllNotificationsRead(
            String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        for (Map<String, Object> notification : notifications()) {
            if (id(check.user()).equals(text(notification.get("userId")))
                    && !Boolean.TRUE.equals(notification.get("read"))) {
                notification.put("read", true);
                if (!support.data.save("cc_notifications", notification)) {
                    return support.error(503, "persistence-failed");
                }
            }
        }
        Map<String, Object> body = support.okBody();
        body.put("unreadCount", 0);
        return new MemberSupport.Result(200, body);
    }

    private Map<String, Object> preferences(Map<String, Object> user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mutedCategories", mutedCategories(user));
        out.put("soundEnabled",
                !Boolean.FALSE.equals(user.get("notificationSoundEnabled")));
        out.put("soundVolume", user.get("notificationSoundVolume") instanceof Number number
                ? number.doubleValue() : 0.7);
        out.put("vibrationEnabled",
                !Boolean.FALSE.equals(user.get("notificationVibrationEnabled")));
        return out;
    }

    private List<String> mutedCategories(Map<String, Object> user) {
        if (!(user.get("mutedNotificationCategories") instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf)
                .filter(NOTIF_CATEGORIES::contains).toList();
    }

    private String category(String type) {
        if (List.of("message-received", "admin-announcement", "admin-notification")
                .contains(type)) {
            return "messages";
        }
        if (type.startsWith("request-")) {
            return "invitations";
        }
        if (type.startsWith("recipe-")) {
            return "recipes";
        }
        if (type.startsWith("comment-")) {
            return "comments";
        }
        return "account";
    }

    private int unreadCount(Map<String, Object> user) {
        Map<String, Map<String, Object>> conversationsById = new LinkedHashMap<>();
        for (Map<String, Object> conversation : conversations()) {
            conversationsById.put(text(conversation.get("id")), conversation);
        }
        return unreadCount(user, support.usersById(), conversationsById);
    }

    private int unreadCount(Map<String, Object> user,
                            Map<String, Map<String, Object>> byId,
                            Map<String, Map<String, Object>> conversationsById) {
        List<String> muted = mutedCategories(user);
        int count = 0;
        for (Map<String, Object> notification : notifications()) {
            if (!id(user).equals(text(notification.get("userId")))
                    || Boolean.TRUE.equals(notification.get("read"))
                    || adminInvitation(notification, user, byId)
                    || muted.contains(category(text(notification.get("type"))))) {
                continue;
            }
            Map<String, Object> conversation = conversationsById.get(
                    text(notification.get("conversationId")));
            if (conversation != null
                    && !Boolean.TRUE.equals(conversation.get("adminDirect"))
                    && Boolean.TRUE.equals(prefs(conversation, id(user)).get("muted"))) {
                continue;
            }
            count++;
        }
        return count;
    }

    private boolean adminInvitation(Map<String, Object> notification,
                                    Map<String, Object> recipient,
                                    Map<String, Map<String, Object>> byId) {
        if (!text(notification.get("type")).startsWith("request-")) {
            return false;
        }
        Map<String, Object> actor = notification.get("actorId") == null ? null
                : byId.get(text(notification.get("actorId")));
        return "admin".equals(recipient.get("role"))
                || (actor != null && "admin".equals(actor.get("role")));
    }

    // --- Fil direct admin, prêt pour le lot 5 -----------------------------------------------

    // Conversation admin <-> membre : approuvée, directe, non répondable
    // par défaut. Le membre ne peut jamais l'initier.
    public synchronized Map<String, Object> adminConversation(
            Map<String, Object> admin, Map<String, Object> target, Boolean replyable) {
        Map<String, Object> conversation = null;
        for (Map<String, Object> item : conversations()) {
            if (between(item, id(admin), id(target))) {
                conversation = item;
                break;
            }
        }
        if (conversation == null) {
            conversation = new LinkedHashMap<>();
            conversation.put("id", support.token(12));
            conversation.put("from", id(admin));
            conversation.put("to", id(target));
            conversation.put("status", "approved");
            conversation.put("adminDirect", true);
            conversation.put("replyable", false);
            conversation.put("createdAt", Instant.now().toString());
        }
        conversation.put("status", "approved");
        conversation.put("adminDirect", true);
        if (replyable != null) {
            conversation.put("replyable", replyable);
        } else if (conversation.get("replyable") == null) {
            conversation.put("replyable", false);
        }
        conversation.put("updatedAt", Instant.now().toString());
        return saveConversation(conversation) ? conversation : null;
    }

    public synchronized Map<String, Object> adminMessage(
            Map<String, Object> admin, Map<String, Object> target,
            String messageText, boolean replyable, boolean announcement) {
        Map<String, Object> conversation = adminConversation(admin, target, replyable);
        if (conversation == null) {
            return null;
        }
        return createMessage(conversation, admin, messageText, null, null,
                announcement, announcement ? "admin-announcement" : null);
    }

    // Notification admin seule : cloche uniquement, aucun fil créé.
    public synchronized Map<String, Object> adminNotifyOnly(
            Map<String, Object> admin, Map<String, Object> target, String messageText) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actorId", id(admin));
        fields.put("actorName", "Chefs’ Compass");
        fields.put("text", messageText);
        fields.put("replyable", false);
        return support.notifyReturning(id(target), "admin-notification", fields);
    }

    // --- Création et affichage des messages ---------------------------------------------------

    private Map<String, Object> createMessage(
            Map<String, Object> conversation, Map<String, Object> sender,
            String messageText, String recipeId, Map<String, Object> replyTo,
            boolean system, String notifyType) {
        String recipientId = otherId(conversation, id(sender));
        Map<String, Object> shared = recipeId == null ? null
                : support.recipeById(recipeId);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("id", support.token(16));
        message.put("conversationId", conversation.get("id"));
        message.put("senderId", id(sender));
        message.put("recipientId", recipientId);
        message.put("senderName", support.senderDisplayName(sender));
        message.put("text", support.cleanText(messageText, 2000));
        message.put("recipeId", recipeId == null || recipeId.isBlank() ? null : recipeId);
        message.put("recipeName", support.recipeLabel(shared));
        message.put("recipeSlug", shared == null ? ""
                : support.firstText(shared, "slug", "recipeSlug"));
        message.put("moderationStatus", "approved");
        message.put("system", system);
        message.put("readAt", null);
        message.put("createdAt", Instant.now().toString());
        message.put("reactions", new ArrayList<>());
        message.put("hiddenFor", new ArrayList<>());
        if (replyTo == null) {
            message.put("replyTo", null);
        } else {
            Map<String, Object> replySender =
                    support.users.findById(text(replyTo.get("senderId")));
            Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("id", replyTo.get("id"));
            reply.put("senderId", replyTo.get("senderId"));
            reply.put("senderName", replySender != null
                    ? support.senderDisplayName(replySender)
                    : text(replyTo.get("senderName")));
            reply.put("text", support.cleanText(replyTo.get("text"), 300));
            reply.put("recipeName", replyTo.get("recipeName"));
            message.put("replyTo", reply);
        }
        if (!saveMessage(message)) {
            return null;
        }
        conversation.put("updatedAt", message.get("createdAt"));
        if (!saveConversation(conversation)) {
            return null;
        }
        boolean muted = Boolean.TRUE.equals(
                prefs(conversation, recipientId).get("muted"));
        if (Boolean.TRUE.equals(conversation.get("adminDirect")) || !muted) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("actorId", id(sender));
            fields.put("actorName", support.senderDisplayName(sender));
            fields.put("conversationId", conversation.get("id"));
            fields.put("replyable", Boolean.TRUE.equals(conversation.get("adminDirect"))
                    ? Boolean.TRUE.equals(conversation.get("replyable")) : true);
            fields.put("messageId", message.get("id"));
            fields.put("recipeId", message.get("recipeId"));
            fields.put("recipeName", message.get("recipeName"));
            if ("admin-announcement".equals(notifyType)) {
                fields.put("text", message.get("text"));
            }
            support.notify(recipientId,
                    notifyType == null ? "message-received" : notifyType, fields);
        }
        return message;
    }

    private Map<String, Object> publicMessage(
            Map<String, Object> message,
            Map<String, Map<String, Object>> byId,
            Map<String, Map<String, Object>> recipesById) {
        Map<String, Object> sender = byId.get(text(message.get("senderId")));
        Map<String, Object> shared = message.get("recipeId") == null ? null
                : recipesById.get(text(message.get("recipeId")));
        String recipeName = support.recipeLabel(shared);
        if (recipeName.isBlank()) {
            Map<String, Object> stored = new LinkedHashMap<>();
            stored.put("name", message.get("recipeName"));
            recipeName = support.recipeLabel(stored);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", message.get("id"));
        out.put("conversationId", message.get("conversationId"));
        out.put("senderId", message.get("senderId"));
        out.put("recipientId", message.get("recipientId"));
        out.put("senderName", sender == null ? "Chef not found"
                : support.senderDisplayName(sender));
        out.put("senderPhoto", sender != null && !"admin".equals(sender.get("role"))
                ? sender.get("photo") : null);
        out.put("senderRole", sender == null ? null : sender.get("role"));
        out.put("text", "hidden".equals(message.get("moderationStatus"))
                ? "" : text(message.get("text")));
        out.put("recipeId", message.get("recipeId"));
        out.put("recipeName", recipeName);
        out.put("recipeSlug", message.get("recipeSlug") != null
                && !text(message.get("recipeSlug")).isBlank()
                ? message.get("recipeSlug")
                : shared == null ? "" : support.firstText(shared, "slug", "recipeSlug"));
        out.put("moderationStatus",
                message.getOrDefault("moderationStatus", "approved"));
        out.put("system", Boolean.TRUE.equals(message.get("system")));
        out.put("reactions", reactions(message));
        out.put("replyTo", message.get("replyTo"));
        out.put("readAt", message.get("readAt"));
        out.put("createdAt", message.get("createdAt"));
        return out;
    }

    // --- Données et petits helpers --------------------------------------------------------------

    private List<Map<String, Object>> conversations() {
        return support.data.rows("cc_conversations");
    }

    private List<Map<String, Object>> messages() {
        return support.data.rows("cc_messages");
    }

    private List<Map<String, Object>> notifications() {
        return support.data.rows("cc_notifications");
    }

    private Map<String, Object> conversationById(String id) {
        return conversations().stream()
                .filter(item -> id.equals(text(item.get("id"))))
                .findFirst().orElse(null);
    }

    private Map<String, Object> messageById(String id) {
        return messages().stream()
                .filter(item -> id.equals(text(item.get("id"))))
                .findFirst().orElse(null);
    }

    private Map<String, Object> approvedConversation(String a, String b) {
        return conversations().stream()
                .filter(item -> "approved".equals(item.get("status"))
                        && between(item, a, b))
                .findFirst().orElse(null);
    }

    private boolean between(Map<String, Object> conversation, String a, String b) {
        return (a.equals(text(conversation.get("from")))
                && b.equals(text(conversation.get("to"))))
                || (b.equals(text(conversation.get("from")))
                        && a.equals(text(conversation.get("to"))));
    }

    private String otherId(Map<String, Object> conversation, String userId) {
        return userId.equals(text(conversation.get("from")))
                ? text(conversation.get("to")) : text(conversation.get("from"));
    }

    private boolean involvesAdmin(Map<String, Object> conversation,
                                  Map<String, Map<String, Object>> byId) {
        if (Boolean.TRUE.equals(conversation.get("adminDirect"))) {
            return false;
        }
        Map<String, Object> from = byId.get(text(conversation.get("from")));
        Map<String, Object> to = byId.get(text(conversation.get("to")));
        return (from != null && "admin".equals(from.get("role")))
                || (to != null && "admin".equals(to.get("role")));
    }

    private Map<String, Object> prefs(Map<String, Object> conversation, String userId) {
        if (conversation.get("prefs") instanceof Map<?, ?> all
                && all.get(userId) instanceof Map<?, ?> mine) {
            Map<String, Object> out = new LinkedHashMap<>();
            mine.forEach((key, value) -> out.put(String.valueOf(key), value));
            return out;
        }
        return Map.of();
    }

    private Map<String, Object> mutablePrefs(Map<String, Object> conversation) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (conversation.get("prefs") instanceof Map<?, ?> all) {
            all.forEach((key, value) -> out.put(String.valueOf(key), value));
        }
        return out;
    }

    private List<String> hiddenFor(Map<String, Object> message) {
        if (!(message.get("hiddenFor") instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).toList();
    }

    private List<Map<String, Object>> reactions(Map<String, Object> message) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (message.get("reactions") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> reaction = new LinkedHashMap<>();
                    reaction.put("userId", map.get("userId"));
                    reaction.put("emoji", map.get("emoji"));
                    out.add(reaction);
                }
            }
        }
        return out;
    }

    private Map<String, Map<String, Object>> recipesById() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> recipe : support.allRecipes()) {
            out.put(text(recipe.get("id")), recipe);
        }
        return out;
    }

    private boolean deleteConversationAndMessages(String conversationId) {
        boolean ok = true;
        for (Map<String, Object> message : messages()) {
            if (conversationId.equals(text(message.get("conversationId")))) {
                ok &= support.data.delete("cc_messages", text(message.get("id")));
            }
        }
        ok &= support.data.delete("cc_conversations", conversationId);
        return ok;
    }

    private boolean saveConversation(Map<String, Object> conversation) {
        return support.data.save("cc_conversations", conversation);
    }

    private boolean saveMessage(Map<String, Object> message) {
        return support.data.save("cc_messages", message);
    }

    private String sharePreset(String preset, String lang) {
        if ("none".equals(preset)) {
            return "";
        }
        String cleanLang = List.of("fr", "en", "es").contains(lang) ? lang : "fr";
        return SHARE_PRESETS.getOrDefault(preset, SHARE_PRESETS.get("look"))
                .get(cleanLang);
    }

    private String id(Map<String, Object> user) {
        return text(user.get("id"));
    }

    private String text(Object value) {
        return support.text(value);
    }

    private String textOrNull(Object value) {
        String text = text(value);
        return text.isBlank() ? null : text;
    }
}
