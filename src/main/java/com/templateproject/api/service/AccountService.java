package com.templateproject.api.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

// Compte membre (lot 3) : profil, pause, présence, blocages,
// suppression de compte. Mêmes chemins et réponses que Node.
@Service
public class AccountService {

    static final int BIO_MIN_LENGTH = 30;
    private static final long PRESENCE_TTL_MS = 60_000;

    private final MemberSupport support;
    private final ImageModerationService images;
    private final PasswordService passwords;
    private final DeletionRequestService deletions;
    private DeviceService devices = new DeviceService();
    // Onglets ouverts par membre : userId -> tabId -> [sessionId, lastSeenAt]
    private final Map<String, Map<String, long[]>> presenceTabs = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> presenceTabSessions = new ConcurrentHashMap<>();

    public AccountService(MemberSupport support, ImageModerationService images,
                   PasswordService passwords, DeletionRequestService deletions) {
        this.support = support;
        this.images = images;
        this.passwords = passwords;
        this.deletions = deletions;
    }

    @Autowired
    void setDevices(DeviceService devices) {
        this.devices = devices;
    }

    // Demande de suppression niveau 2 (recettes, commentaires, profils...).
    public MemberSupport.Result deletionRequest(String authorization,
                                                Map<String, Object> input, String ip) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        if (support.rateLimited("deletion-request:" + check.user().get("id") + ":" + ip,
                20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        return deletions.request(check.user(), input.get("items"),
                input.containsKey("reason") ? input.get("reason") : input.get("motif"));
    }

    // --- Profil ---------------------------------------------------------------------

    public MemberSupport.Result profile(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> pendingPhoto = pendingProfilePhoto(support.text(user.get("id")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", user.get("id"));
        body.put("email", user.get("email"));
        body.put("firstName", user.get("firstName"));
        body.put("lastName", user.get("lastName"));
        body.put("role", user.get("role"));
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("profilePaused", support.auth.isPaused(user));
        body.put("hideOnline", Boolean.TRUE.equals(user.get("hideOnline")));
        body.put("verified", Boolean.TRUE.equals(user.get("verified")));
        body.put("hasPassword", user.get("passwordHash") != null
                && !support.text(user.get("passwordHash")).isBlank());
        body.put("emailVerificationRequired",
                Boolean.TRUE.equals(user.get("emailVerificationRequired")));
        body.put("photo", user.get("photo"));
        body.put("bio", user.getOrDefault("bio", ""));
        body.put("bioMinLength", BIO_MIN_LENGTH);
        body.put("profileVisible", support.publicData.isProfileVisible(user));
        body.put("specialties", user.getOrDefault("specialties", List.of()));
        body.put("photoPending", pendingPhoto != null);
        body.put("pendingPhoto", pendingPhoto == null ? null : pendingPhoto.get("image"));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result updateProfile(String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if ("admin".equals(user.get("role"))) {
            return updateAdminProfile(user, input);
        }

        Map<String, Object> before = new LinkedHashMap<>(user);
        String nextBio = input.get("bio") instanceof String bio
                ? cut(bio.trim(), 500) : support.text(user.get("bio")).trim();
        boolean profileSave = input.containsKey("firstName") || input.containsKey("lastName")
                || input.containsKey("bio") || input.containsKey("specialties");
        if (profileSave) {
            String nextFirst = input.get("firstName") instanceof String first
                    ? first.trim() : support.text(user.get("firstName")).trim();
            String nextLast = input.get("lastName") instanceof String last
                    ? last.trim() : support.text(user.get("lastName")).trim();
            List<String> nextSpecs = input.get("specialties") instanceof List<?> list
                    ? cleanSpecialties(list, false) : specialtiesOf(user);
            List<String> missing = new ArrayList<>();
            if (nextFirst.isBlank()) {
                missing.add("firstName");
            }
            if (nextLast.isBlank()) {
                missing.add("lastName");
            }
            if (nextBio.length() < BIO_MIN_LENGTH) {
                missing.add("bio");
            }
            if (nextSpecs.isEmpty()) {
                missing.add("specialties");
            }
            if (!missing.isEmpty()) {
                Map<String, Object> body = support.errorBody("profile-incomplete");
                body.put("fields", missing);
                body.put("minBioLength", BIO_MIN_LENGTH);
                return new MemberSupport.Result(400, body);
            }
        }

        if (input.get("firstName") instanceof String first && !first.isBlank()) {
            user.put("firstName", cut(first.trim(), 60));
        }
        if (input.get("lastName") instanceof String last && !last.isBlank()) {
            user.put("lastName", cut(last.trim(), 60));
        }
        user.put("bio", nextBio);
        if (input.get("specialties") instanceof List<?> list) {
            user.put("specialties", cleanSpecialties(list, true));
        }

        String photoStatus = null;
        Map<String, Object> queueItem = null;
        Object photo = input.get("photo");
        if (photo != null && !support.text(photo).isBlank()) {
            ImageModerationService.Validation validation =
                    images.validate(photo instanceof String text ? text : null);
            if (!validation.ok()) {
                return new MemberSupport.Result(400, validation.body());
            }
            ImageModerationService.Classification classification =
                    images.classify(String.valueOf(photo));
            photoStatus = classification.status();
            if ("approved".equals(photoStatus)) {
                user.put("photo", photo);
            } else if ("pending".equals(photoStatus)) {
                queueItem = support.moderationItem("profile-photo", null,
                        support.text(user.get("id")), classification.reason());
                queueItem.put("image", photo);
            }
        }

        if (!support.users.save(user)) {
            Map<String, Object> body = support.errorBody("persistence-failed");
            body.put("message", "Profil non enregistré, réessaie.");
            return new MemberSupport.Result(503, body);
        }
        if (queueItem != null && !support.saveModerationItem(queueItem)) {
            support.users.save(before);
            return support.error(503, "persistence-failed");
        }
        if (queueItem != null) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", "profile-photo-pending");
            event.put("queueId", queueItem.get("id"));
            event.put("ownerId", user.get("id"));
            event.put("firstName", user.get("firstName"));
            event.put("lastName", user.get("lastName"));
            event.put("email", user.get("email"));
            event.put("createdAt", queueItem.get("createdAt"));
            support.adminNotifier.notifyAdmin(event);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", user.get("id"));
        body.put("email", user.get("email"));
        body.put("firstName", user.get("firstName"));
        body.put("lastName", user.get("lastName"));
        body.put("role", user.get("role"));
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("profilePaused", support.auth.isPaused(user));
        body.put("photo", user.get("photo"));
        body.put("bio", user.getOrDefault("bio", ""));
        body.put("specialties", user.getOrDefault("specialties", List.of()));
        body.put("photoStatus", photoStatus);
        body.put("photoPending", "pending".equals(photoStatus));
        body.put("pendingPhoto", "pending".equals(photoStatus) ? photo : null);
        return new MemberSupport.Result(200, body);
    }

    // Admin : seuls prénom/nom sont modifiables ici, profil toujours privé.
    private MemberSupport.Result updateAdminProfile(Map<String, Object> user,
                                                    Map<String, Object> input) {
        String nextFirst = input.get("firstName") instanceof String first
                ? cut(first.trim(), 60) : support.text(user.get("firstName"));
        String nextLast = input.get("lastName") instanceof String last
                ? cut(last.trim(), 60) : support.text(user.get("lastName"));
        if (nextFirst.isBlank() || nextLast.isBlank()) {
            Map<String, Object> body = support.errorBody("profile-incomplete");
            List<String> fields = new ArrayList<>();
            if (nextFirst.isBlank()) {
                fields.add("firstName");
            }
            if (nextLast.isBlank()) {
                fields.add("lastName");
            }
            body.put("fields", fields);
            return new MemberSupport.Result(400, body);
        }
        user.put("firstName", nextFirst);
        user.put("lastName", nextLast);
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", user.get("id"));
        body.put("email", user.get("email"));
        body.put("firstName", user.get("firstName"));
        body.put("lastName", user.get("lastName"));
        body.put("role", user.get("role"));
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("profilePaused", false);
        body.put("photo", null);
        body.put("bio", "");
        body.put("specialties", List.of());
        body.put("photoStatus", null);
        body.put("photoPending", false);
        body.put("pendingPhoto", null);
        return new MemberSupport.Result(200, body);
    }

    private Map<String, Object> pendingProfilePhoto(String userId) {
        Map<String, Object> latest = null;
        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if ("profile-photo".equals(item.get("kind"))
                    && userId.equals(support.text(item.get("ownerId")))
                    && "pending".equals(item.get("status"))) {
                latest = item;
            }
        }
        return latest;
    }

    // --- Pause / reprise ---------------------------------------------------------------

    public synchronized MemberSupport.Result pause(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        user.put("profilePaused", true);
        user.put("pausedAt", Instant.now().toString());
        user.put("accountStatus", support.auth.accountStatus(user));
        user.put("sessions", new ArrayList<>());
        user.put("sessionTokenHash", null);
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        presenceTabs.remove(support.text(user.get("id")));
        presenceTabSessions.remove(support.text(user.get("id")));
        Map<String, Object> body = support.okBody();
        body.put("profilePaused", true);
        body.put("signedOutAll", true);
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("accountStatus", user.get("accountStatus"));
        return new MemberSupport.Result(200, body);
    }

    public synchronized MemberSupport.Result resume(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        user.put("profilePaused", false);
        user.put("pausedAt", null);
        user.put("accountStatus", support.auth.accountStatus(user));
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("profilePaused", false);
        body.put("moderationStatus", user.get("moderationStatus"));
        body.put("accountStatus", user.get("accountStatus"));
        return new MemberSupport.Result(200, body);
    }

    // --- Présence -------------------------------------------------------------------------

    public MemberSupport.Result setPresence(String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        user.put("hideOnline", Boolean.TRUE.equals(input.get("hideOnline")));
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("hideOnline", user.get("hideOnline"));
        return new MemberSupport.Result(200, body);
    }

    public MemberSupport.Result heartbeat(String authorization, Map<String, Object> input) {
        return heartbeat(authorization, input, Map.of());
    }

    public MemberSupport.Result heartbeat(String authorization, Map<String, Object> input,
                                          Map<String, String> headers) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (check.user() == null) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> session = check.session();
        long now = System.currentTimeMillis();
        if (session != null) {
            session.put("lastSeenAt", now);
            session.remove("presenceOfflineAt");
            if (session.get("id") == null) {
                session.put("id", support.token(16));
            }
            devices.updateSession(session, DeviceService.lowerHeaders(headers),
                    input.get("deviceHints"));
        }
        user.put("lastSeenAt", now);
        support.users.save(user);
        String userId = support.text(user.get("id"));
        String tabId = cut(support.text(input.getOrDefault("tabId",
                session == null ? "session" : session.get("id"))), 80);
        presenceTabs.computeIfAbsent(userId, key -> new ConcurrentHashMap<>())
                .put(tabId, new long[] { now });
        presenceTabSessions.computeIfAbsent(userId, key -> new ConcurrentHashMap<>())
                .put(tabId, session == null ? "" : support.text(session.get("id")));
        Map<String, Object> body = support.okBody();
        body.put("online", isOnline(user));
        body.put("hideOnline", Boolean.TRUE.equals(user.get("hideOnline")));
        body.put("serverTime", now);
        body.put("ttlMs", PRESENCE_TTL_MS);
        return new MemberSupport.Result(200, body);
    }

    public MemberSupport.Result offline(String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (check.user() == null) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> session = check.session();
        String userId = support.text(user.get("id"));
        Map<String, long[]> tabs = presenceTabs.get(userId);
        Map<String, String> tabSessions = presenceTabSessions.get(userId);
        if (tabs != null) {
            if (input.get("tabId") != null) {
                String tabId = cut(support.text(input.get("tabId")), 80);
                tabs.remove(tabId);
                if (tabSessions != null) {
                    tabSessions.remove(tabId);
                }
            } else if (tabSessions != null && session != null) {
                String sessionId = support.text(session.get("id"));
                tabSessions.entrySet().removeIf(entry -> {
                    if (sessionId.equals(entry.getValue())) {
                        tabs.remove(entry.getKey());
                        return true;
                    }
                    return false;
                });
            }
            if (tabs.isEmpty()) {
                presenceTabs.remove(userId);
                presenceTabSessions.remove(userId);
            }
        }
        boolean sessionStillOpen = tabSessions != null && session != null
                && tabSessions.containsValue(support.text(session.get("id")));
        if (!sessionStillOpen && session != null) {
            session.put("presenceOfflineAt", System.currentTimeMillis());
            support.users.save(user);
        }
        Map<String, Object> body = support.okBody();
        body.put("online", isOnline(user));
        return new MemberSupport.Result(200, body);
    }

    public MemberSupport.Result presence(String authorization) {
        Map<String, Object> viewer = support.optionalViewer(authorization);
        long now = System.currentTimeMillis();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> user : support.users.allUsersOrEmpty()) {
            if (user.get("id") == null || "admin".equals(user.get("role"))) {
                continue;
            }
            boolean self = viewer != null
                    && support.text(viewer.get("id")).equals(support.text(user.get("id")));
            if (!support.publicData.isProfileVisible(user) && !self) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", user.get("id"));
            item.put("name", support.senderDisplayName(user));
            item.put("online", isOnline(user));
            list.add(item);
        }
        Map<String, Object> body = support.okBody();
        body.put("serverTime", now);
        body.put("ttlMs", PRESENCE_TTL_MS);
        body.put("presence", list);
        return new MemberSupport.Result(200, body);
    }

    boolean isOnline(Map<String, Object> user) {
        if (user == null || "admin".equals(user.get("role"))
                || Boolean.TRUE.equals(user.get("hideOnline"))
                || support.auth.isPaused(user) || support.auth.isBanned(user)) {
            return false;
        }
        long now = System.currentTimeMillis();
        Map<String, long[]> tabs = presenceTabs.get(support.text(user.get("id")));
        Map<String, String> tabSessions = presenceTabSessions.get(support.text(user.get("id")));
        if (tabs != null && tabSessions != null) {
            for (Map.Entry<String, long[]> entry : tabs.entrySet()) {
                if (now - entry.getValue()[0] < PRESENCE_TTL_MS
                        && sessionValid(user, tabSessions.get(entry.getKey()), now)) {
                    return true;
                }
            }
        }
        return support.isOnline(user);
    }

    private boolean sessionValid(Map<String, Object> user, String sessionId, long now) {
        if (user.get("sessions") instanceof List<?> sessions) {
            for (Object item : sessions) {
                if (item instanceof Map<?, ?> session
                        && support.text(session.get("id")).equals(sessionId)
                        && session.get("expiresAt") instanceof Number expires
                        && expires.longValue() > now) {
                    return true;
                }
            }
        }
        return false;
    }

    // --- Blocages ---------------------------------------------------------------------------

    public MemberSupport.Result blocks(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Map<String, Object>> byId = support.usersById();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : support.blockedIds(check.user())) {
            Map<String, Object> other = byId.get(id);
            if (other != null) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", other.get("id"));
                item.put("firstName", other.get("firstName"));
                item.put("lastName", other.get("lastName"));
                item.put("photo", other.get("photo"));
                out.add(item);
            }
        }
        return new MemberSupport.Result(200, out);
    }

    public synchronized MemberSupport.Result block(String authorization, String targetId, boolean block) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> target = support.users.findById(targetId);
        if (target == null || support.text(target.get("id")).equals(support.text(user.get("id")))) {
            return support.error(400, "invalid-user");
        }
        List<String> blocked = new ArrayList<>(support.blockedIds(user));
        if (block) {
            if ("admin".equals(user.get("role")) || "admin".equals(target.get("role"))) {
                return support.error(403, "cannot-block-admin");
            }
            if (!blocked.contains(targetId)) {
                blocked.add(targetId);
            }
        } else {
            blocked.remove(targetId);
        }
        user.put("blockedIds", blocked);
        if (!support.users.save(user)) {
            return support.error(503, "persistence-failed");
        }
        if (block && !deleteConversationsBetween(
                support.text(user.get("id")), targetId)) {
            return support.error(503, "persistence-failed");
        }
        Map<String, Object> body = support.okBody();
        body.put("blocked", block);
        body.put("userId", target.get("id"));
        body.put("blockedIds", blocked);
        return new MemberSupport.Result(200, body);
    }

    private boolean deleteConversationsBetween(String a, String b) {
        boolean ok = true;
        List<String> conversationIds = new ArrayList<>();
        for (Map<String, Object> conversation : support.data.rows("cc_conversations")) {
            String from = support.text(conversation.get("from"));
            String to = support.text(conversation.get("to"));
            if ((from.equals(a) && to.equals(b)) || (from.equals(b) && to.equals(a))) {
                conversationIds.add(support.text(conversation.get("id")));
            }
        }
        for (Map<String, Object> message : support.data.rows("cc_messages")) {
            if (conversationIds.contains(support.text(message.get("conversationId")))) {
                ok &= support.data.delete("cc_messages", support.text(message.get("id")));
            }
        }
        for (String id : conversationIds) {
            ok &= support.data.delete("cc_conversations", id);
        }
        return ok;
    }

    // --- Suppression de compte -----------------------------------------------------------------

    public synchronized MemberSupport.Result deleteAccount(String authorization, Map<String, Object> input, String ip) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        if (support.rateLimited("delete-account:" + user.get("id") + ":" + ip,
                20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        String confirmation = support.text(input.get("confirmation")).trim().toUpperCase();
        if (!List.of("SUPPRIMER", "DELETE", "ELIMINAR").contains(confirmation)) {
            Map<String, Object> body = support.errorBody("confirmation-required");
            body.put("fields", List.of("confirmation"));
            return new MemberSupport.Result(400, body);
        }
        String recipesChoice = support.text(input.get("recipes"));
        if (!List.of("delete", "anonymize").contains(recipesChoice)) {
            Map<String, Object> body = support.errorBody("recipes-choice-required");
            body.put("fields", List.of("recipes"));
            return new MemberSupport.Result(400, body);
        }
        String stored = support.text(user.get("passwordHash"));
        if (!stored.isBlank() && !passwords.matches(support.text(input.get("password")), stored)) {
            Map<String, Object> body = support.errorBody("invalid-password");
            body.put("fields", List.of("password"));
            return new MemberSupport.Result(401, body);
        }
        String email = support.text(user.get("email"));
        String lang = List.of("fr", "en", "es").contains(support.text(input.get("lang")))
                ? support.text(input.get("lang")) : "fr";
        Map<String, Object> deleted = purgeAccount(user, recipesChoice);
        Map<String, Object> body = support.okBody();
        body.put("accountDeleted", true);
        body.put("recipesChoice", recipesChoice);
        body.put("deleted", deleted);
        body.put("confirmationEmailSent", support.mailer.sendAccountDeleted(email, lang));
        body.put("emailConfigured", support.mailer.isConfigured());
        return new MemberSupport.Result(200, body);
    }

    // Purge complète : recettes selon le choix, avis, favoris, modération,
    // notifications, blocages chez les autres. Les discussions sont gardées
    // pour l'autre membre, signées « Chef not found », comme Node.
    Map<String, Object> purgeAccount(Map<String, Object> user, String recipesChoice) {
        String userId = support.text(user.get("id"));
        List<Map<String, Object>> owned = support.allRecipes().stream()
                .filter(recipe -> userId.equals(support.text(recipe.get("ownerId")))).toList();
        List<String> deletedRecipeIds = "delete".equals(recipesChoice)
                ? owned.stream().map(recipe -> support.text(recipe.get("id"))).toList()
                : List.of();
        List<Map<String, Object>> anonymized = "anonymize".equals(recipesChoice) ? owned : List.of();
        for (Map<String, Object> recipe : anonymized) {
            recipe.put("ownerId", null);
            recipe.put("author", "Former member");
            recipe.remove("authorPhoto");
            recipe.remove("authorId");
            recipe.put("anonymized", true);
            support.data.save("cc_recipes", recipe);
        }
        for (String id : deletedRecipeIds) {
            support.data.delete("cc_recipes", id);
        }

        List<String> removedReviewIds = new ArrayList<>();
        for (Map<String, Object> review : support.data.rows("cc_reviews")) {
            if (userId.equals(support.text(review.get("userId")))
                    || deletedRecipeIds.contains(support.text(review.get("recipeId")))) {
                removedReviewIds.add(support.text(review.get("id")));
                support.data.delete("cc_reviews", support.text(review.get("id")));
            }
        }

        int keptConversations = 0;
        for (Map<String, Object> conversation : support.data.rows("cc_conversations")) {
            if (!userId.equals(support.text(conversation.get("from")))
                    && !userId.equals(support.text(conversation.get("to")))) {
                continue;
            }
            keptConversations++;
            if (conversation.get("prefs") instanceof Map<?, ?> prefs && prefs.containsKey(userId)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> mutable = (Map<String, Object>) prefs;
                mutable.remove(userId);
                support.data.save("cc_conversations", conversation);
            }
        }
        for (Map<String, Object> message : support.data.rows("cc_messages")) {
            boolean changed = false;
            if (message.get("reactions") instanceof List<?> reactions
                    && reactions.stream().anyMatch(item -> item instanceof Map<?, ?> map
                            && userId.equals(support.text(map.get("userId"))))) {
                message.put("reactions", reactions.stream()
                        .filter(item -> !(item instanceof Map<?, ?> map
                                && userId.equals(support.text(map.get("userId"))))).toList());
                changed = true;
            }
            if (message.get("hiddenFor") instanceof List<?> hidden
                    && hidden.stream().anyMatch(id -> userId.equals(support.text(id)))) {
                message.put("hiddenFor", hidden.stream()
                        .filter(id -> !userId.equals(support.text(id))).toList());
                changed = true;
            }
            if (userId.equals(support.text(message.get("senderId")))
                    && !"Chef not found".equals(message.get("senderName"))) {
                message.put("senderName", "Chef not found");
                changed = true;
            }
            if (message.get("replyTo") instanceof Map<?, ?> reply
                    && userId.equals(support.text(reply.get("senderId")))
                    && !"Chef not found".equals(reply.get("senderName"))) {
                @SuppressWarnings("unchecked")
                Map<String, Object> mutable = (Map<String, Object>) reply;
                mutable.put("senderName", "Chef not found");
                changed = true;
            }
            if (changed) {
                support.data.save("cc_messages", message);
            }
        }

        for (Map<String, Object> item : support.data.rows("cc_moderation_queue")) {
            if (userId.equals(support.text(item.get("ownerId")))
                    || userId.equals(support.text(item.get("reporterId")))
                    || deletedRecipeIds.contains(support.text(item.get("recipeId")))
                    || removedReviewIds.contains(support.text(item.get("contentId")))) {
                support.data.delete("cc_moderation_queue", support.text(item.get("id")));
            }
        }
        for (Map<String, Object> translation : support.data.rows("cc_recipe_translations")) {
            if (deletedRecipeIds.contains(support.text(translation.get("recipeId")))) {
                support.data.delete("cc_recipe_translations", support.text(translation.get("id")));
            }
        }

        int removedFavorites = support.data.favorites(userId).size();
        support.data.saveFavorites(userId, List.of());
        if (!deletedRecipeIds.isEmpty()) {
            for (Map<String, Object> other : support.users.allUsers()) {
                String otherId = support.text(other.get("id"));
                List<String> favorites = support.data.favorites(otherId);
                List<String> kept = favorites.stream()
                        .filter(id -> !deletedRecipeIds.contains(id)).toList();
                if (kept.size() != favorites.size()) {
                    support.data.saveFavorites(otherId, kept);
                }
            }
        }

        int removedNotifications = 0;
        for (Map<String, Object> notification : support.data.rows("cc_notifications")) {
            if (userId.equals(support.text(notification.get("userId")))
                    || deletedRecipeIds.contains(support.text(notification.get("recipeId")))
                    || removedReviewIds.contains(support.text(notification.get("commentId")))) {
                support.data.delete("cc_notifications", support.text(notification.get("id")));
                removedNotifications++;
            } else if (userId.equals(support.text(notification.get("actorId")))
                    && !"Chef not found".equals(notification.get("actorName"))) {
                notification.put("actorName", "Chef not found");
                support.data.save("cc_notifications", notification);
            }
        }

        for (Map<String, Object> other : support.users.allUsers()) {
            if (userId.equals(support.text(other.get("id")))) {
                continue;
            }
            List<String> blocked = support.blockedIds(other);
            if (blocked.contains(userId)) {
                other.put("blockedIds", blocked.stream().filter(id -> !id.equals(userId)).toList());
                support.users.save(other);
            }
        }

        presenceTabs.remove(userId);
        presenceTabSessions.remove(userId);
        support.users.delete(userId);
        cleanDeletionRequests(userId, deletedRecipeIds, removedReviewIds);

        Map<String, Object> deleted = new LinkedHashMap<>();
        deleted.put("recipes", deletedRecipeIds.size());
        deleted.put("anonymizedRecipes", anonymized.size());
        deleted.put("reviews", removedReviewIds.size());
        deleted.put("conversations", 0);
        deleted.put("messages", 0);
        deleted.put("keptConversations", keptConversations);
        deleted.put("favorites", removedFavorites);
        deleted.put("notifications", removedNotifications);
        return deleted;
    }

    private void cleanDeletionRequests(String userId, List<String> recipeIds, List<String> reviewIds) {
        Object value = support.data.setting("deletion-requests");
        if (!(value instanceof List<?> requests)) {
            return;
        }
        List<Object> keptRequests = new ArrayList<>();
        boolean changed = false;
        for (Object raw : requests) {
            if (!(raw instanceof Map<?, ?> request)
                    || !(request.get("items") instanceof List<?> items)) {
                keptRequests.add(raw);
                continue;
            }
            List<Object> keptItems = items.stream().filter(item -> {
                if (!(item instanceof Map<?, ?> map)) {
                    return true;
                }
                String type = support.text(map.get("type"));
                String id = support.text(map.get("id"));
                return !(("user".equals(type) && userId.equals(id))
                        || ("recipe".equals(type) && recipeIds.contains(id))
                        || ("review".equals(type) && reviewIds.contains(id)));
            }).map(item -> (Object) item).toList();
            if (keptItems.size() == items.size()) {
                keptRequests.add(raw);
            } else {
                changed = true;
                if (!keptItems.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mutable = new LinkedHashMap<>((Map<String, Object>) request);
                    mutable.put("items", keptItems);
                    keptRequests.add(mutable);
                }
            }
        }
        if (changed) {
            support.data.saveSetting("deletion-requests", keptRequests);
        }
    }

    // --- Helpers -----------------------------------------------------------------------------

    private List<String> specialtiesOf(Map<String, Object> user) {
        return user.get("specialties") instanceof List<?> list
                ? cleanSpecialties(list, false) : List.of();
    }

    private List<String> cleanSpecialties(List<?> list, boolean forSave) {
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            String value = support.text(item).trim();
            if (!value.isBlank()) {
                out.add(forSave ? cut(value, 40) : value);
            }
            if (forSave && out.size() >= 8) {
                break;
            }
        }
        return out;
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
