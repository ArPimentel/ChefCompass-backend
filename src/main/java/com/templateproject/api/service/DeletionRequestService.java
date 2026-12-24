package com.templateproject.api.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Suppression sécurisée niveau 2, côté demande : aucune suppression
// sensible directe. Clic -> demande serveur + e-mail admin (lien 1 h,
// un usage, jeton haché, e-mail admin en design complet depuis le
// lot 6). Confirmation dans AdminService ; rien n'est supprimé ici.
@Service
public class DeletionRequestService {

    private final MemberSupport support;
    private final String frontendBaseUrl;
    private final String adminEmail;

    @Autowired
    public DeletionRequestService(MemberSupport support,
                           @Value("${app.frontend.base-url:https://chef-compass.fr}") String frontendBaseUrl,
                           @Value("${app.admin.email:}") String adminEmail) {
        this.support = support;
        this.frontendBaseUrl = frontendBaseUrl == null ? "https://chef-compass.fr"
                : frontendBaseUrl.replaceAll("/$", "");
        this.adminEmail = adminEmail == null ? "" : adminEmail.trim().toLowerCase();
    }

    public synchronized MemberSupport.Result request(Map<String, Object> requester, Object rawItems, Object rawReason) {
        Map<String, Map<String, Object>> itemsByKey = new LinkedHashMap<>();
        if (rawItems instanceof List<?> list) {
            for (Object raw : list.stream().limit(50).toList()) {
                if (raw instanceof Map<?, ?> map) {
                    String type = support.text(map.get("type"));
                    String id = support.text(map.get("id"));
                    itemsByKey.put(type + ":" + id, Map.of("type", type, "id", id));
                }
            }
        }
        List<Map<String, Object>> items = new ArrayList<>(itemsByKey.values());
        if (items.isEmpty()) {
            return support.error(400, "deletion-items-required");
        }
        for (Map<String, Object> item : items) {
            if (target(item) == null) {
                Map<String, Object> body = support.errorBody("not-found");
                body.put("item", item);
                return new MemberSupport.Result(404, body);
            }
            if (!canRequest(requester, item)) {
                Map<String, Object> body = support.errorBody("forbidden");
                body.put("item", item);
                return new MemberSupport.Result(403, body);
            }
        }
        // Suppression d'un profil : motif obligatoire avant le niveau 2.
        String reason = support.cleanText(rawReason, 500);
        if (items.stream().anyMatch(item -> "user".equals(item.get("type")))
                && reason.length() < 3) {
            Map<String, Object> body = support.errorBody("deletion-reason-required");
            body.put("fields", List.of("reason"));
            body.put("message", "Écris le motif de la suppression : il sera envoyé à la personne et gardé dans l’historique.");
            return new MemberSupport.Result(400, body);
        }

        String rawToken = support.token(64);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", support.token(12));
        request.put("tokenHash", support.hash(rawToken));
        request.put("reason", reason.isBlank() ? null : reason);
        List<Map<String, Object>> requestItems = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Map<String, Object> stored = new LinkedHashMap<>(item);
            stored.put("label", label(item));
            if ("user".equals(item.get("type"))) {
                Map<String, Object> target = target(item);
                stored.put("reason", reason);
                stored.put("targetEmail", target.get("email"));
                stored.put("targetFirstName", target.getOrDefault("firstName", ""));
                stored.put("targetName", support.displayName(target));
                stored.put("targetLang", lang(target));
            }
            requestItems.add(stored);
        }
        request.put("items", requestItems);
        request.put("requestedBy", requester.get("id"));
        request.put("createdAt", Instant.now().toString());
        request.put("expiresAt", System.currentTimeMillis() + 3_600_000);
        request.put("usedAt", null);

        List<Map<String, Object>> historyEntries = new ArrayList<>();
        for (Map<String, Object> item : requestItems) {
            if ("user".equals(item.get("type"))) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", request.get("id") + ":" + item.get("id"));
                entry.put("requestId", request.get("id"));
                entry.put("type", "user");
                entry.put("userId", item.get("id"));
                entry.put("name", item.get("targetName"));
                entry.put("email", item.get("targetEmail"));
                entry.put("reason", reason);
                entry.put("requestedBy", requester.get("id"));
                entry.put("requestedAt", request.get("createdAt"));
                entry.put("status", "requested");
                entry.put("deletedAt", null);
                entry.put("personEmailSent", null);
                historyEntries.add(entry);
            }
        }

        List<Object> requests = settingList("deletion-requests");
        List<Object> history = settingList("deletion-history");
        requests.add(request);
        history.addAll(historyEntries);
        if (!support.data.saveSetting("deletion-requests", requests)
                || !support.data.saveSetting("deletion-history", history)) {
            requests.remove(request);
            history.removeAll(historyEntries);
            support.data.saveSetting("deletion-requests", requests);
            support.data.saveSetting("deletion-history", history);
            return support.error(503, "persistence-failed");
        }

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "deletion-confirmation");
        event.put("link", frontendBaseUrl + "/confirmation-suppression?token=" + rawToken);
        event.put("deletionSummary", String.join(", ",
                requestItems.stream().map(item -> support.text(item.get("label"))).toList()));
        event.put("deletionReason", reason.isBlank() ? null : reason);
        event.put("createdAt", request.get("createdAt"));
        if (!support.adminNotifier.notifyAdmin(event).sent()) {
            requests.remove(request);
            history.removeAll(historyEntries);
            support.data.saveSetting("deletion-requests", requests);
            support.data.saveSetting("deletion-history", history);
            Map<String, Object> body = support.errorBody("deletion-email-not-sent");
            body.put("message", "E-mail de confirmation non envoyé : rien n’a été supprimé.");
            return new MemberSupport.Result(503, body);
        }

        Map<String, Object> body = support.okBody();
        body.put("deletionRequested", true);
        body.put("requestId", request.get("id"));
        body.put("count", items.size());
        body.put("emailSent", true);
        body.put("expiresInMinutes", 60);
        body.put("message", "Demande envoyée par e-mail à l’administrateur. Rien n’est encore supprimé.");
        return new MemberSupport.Result(202, body);
    }

    private Map<String, Object> target(Map<String, Object> item) {
        String type = support.text(item.get("type"));
        String id = support.text(item.get("id"));
        return switch (type) {
            case "recipe" -> support.recipeById(id);
            case "review" -> findRow("cc_reviews", id);
            case "user", "photo" -> support.users.findById(id);
            case "message" -> findRow("cc_messages", id);
            default -> null;
        };
    }

    private Map<String, Object> findRow(String table, String id) {
        for (Map<String, Object> row : support.data.rows(table)) {
            if (id.equals(String.valueOf(row.get("id")))) {
                return row;
            }
        }
        return null;
    }

    private boolean canRequest(Map<String, Object> requester, Map<String, Object> item) {
        Map<String, Object> target = target(item);
        if (target == null || requester == null) {
            return false;
        }
        boolean staff = List.of("admin", "moderator").contains(support.text(requester.get("role")));
        String requesterId = support.text(requester.get("id"));
        return switch (support.text(item.get("type"))) {
            case "recipe" -> requesterId.equals(support.text(target.get("ownerId"))) || staff;
            case "review" -> requesterId.equals(support.text(target.get("userId"))) || staff;
            case "message" -> requesterId.equals(support.text(target.get("senderId"))) || staff;
            case "photo" -> "admin".equals(requester.get("role"));
            case "user" -> "admin".equals(requester.get("role"))
                    && !requesterId.equals(support.text(target.get("id")))
                    && !"admin".equals(target.get("role"))
                    && !adminEmail.equals(support.text(target.get("email")).toLowerCase());
            default -> false;
        };
    }

    private String label(Map<String, Object> item) {
        Map<String, Object> target = target(item);
        if (target == null) {
            return item.get("type") + " " + item.get("id");
        }
        return switch (support.text(item.get("type"))) {
            case "recipe" -> "recette « " + cut(support.firstText(target,
                    "name", "title", "recipe_name", "id"), 120) + " »";
            case "review" -> "commentaire de " + cut(support.firstText(target,
                    "authorName", "author", "userName"), 80);
            case "user" -> "profil " + support.displayName(target)
                    + " (" + target.get("email") + ")";
            case "photo" -> "photo de profil de " + support.displayName(target);
            default -> "message de " + cut(support.text(target.get("senderName")), 80);
        };
    }

    private List<Object> settingList(String key) {
        Object value = support.data.setting(key);
        return value instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>();
    }

    private String lang(Map<String, Object> user) {
        String lang = support.text(user.get("lang"));
        return List.of("fr", "en", "es").contains(lang) ? lang : "fr";
    }

    private String cut(String value, int max) {
        String text = value == null || value.isBlank() ? "membre" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }
}
