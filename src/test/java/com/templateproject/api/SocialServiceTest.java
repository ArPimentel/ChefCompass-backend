package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.templateproject.api.service.AccountService;
import com.templateproject.api.service.AdminNotifier;
import com.templateproject.api.service.AuthMailer;
import com.templateproject.api.service.AuthService;
import com.templateproject.api.service.CcDataStore;
import com.templateproject.api.service.CcUserStore;
import com.templateproject.api.service.DeletionRequestService;
import com.templateproject.api.service.DeviceService;
import com.templateproject.api.service.ImageModerationService;
import com.templateproject.api.service.MemberSupport;
import com.templateproject.api.service.PasswordService;
import com.templateproject.api.service.PublicDataService;
import com.templateproject.api.service.SocialService;
import com.templateproject.api.service.TranslationService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

// Parcours social du lot 4, sans base ni envoi réel.
class SocialServiceTest {

    static class FakeMailer implements AuthMailer {
        public boolean isConfigured() { return true; }
        public boolean sendVerification(Map<String, Object> user, String rawToken) { return true; }
        public boolean sendPasswordReset(Map<String, Object> user, String rawToken) { return true; }
        public boolean sendWelcome(Map<String, Object> user) { return true; }
        public boolean sendPasswordChanged(Map<String, Object> user) { return true; }
        public boolean sendAccountDeleted(String email, String lang) { return true; }
        public boolean sendCommentSanction(Map<String, Object> user, String sanction, String until) {
            return true;
        }
    }

    static class FakeNotifier implements AdminNotifier {
        List<Map<String, Object>> events = new ArrayList<>();

        public Result notifyAdmin(Map<String, Object> event) {
            events.add(event);
            return new Result(true, "test");
        }
    }

    private final FakeMailer mailer = new FakeMailer();
    private final FakeNotifier notifier = new FakeNotifier();
    private final CcDataStore data = new CcDataStore((JdbcTemplate) null);
    private final CcUserStore users = new CcUserStore(data);
    private final PasswordService passwords = new PasswordService();
    private final DeviceService devices = new DeviceService();
    private final AuthService auth = new AuthService(users, passwords, mailer, devices,
            "admin@example.com", "", "", "");
    private final PublicDataService publicData = new PublicDataService(data, users);
    private final MemberSupport support = new MemberSupport(
            auth, users, data, publicData, notifier, mailer);
    private final DeletionRequestService deletions = new DeletionRequestService(
            support, "https://chef-compass.fr", "admin@example.com");
    private final AccountService account = new AccountService(
            support, new ImageModerationService(), passwords, deletions);
    private final SocialService social = new SocialService(
            support, deletions, new TranslationService());

    @Test
    void demandeAmiChatCompletEtNotifications() {
        String alice = createUser("alice@example.com", "Alice");
        String bob = createUser("bob@example.com", "Bob");
        String carol = createUser("carol@example.com", "Carol");

        MemberSupport.Result request = social.requestConversation(
                bearer(alice), Map.of("userId", "id-bob@example.com"));
        assertEquals(201, request.status());
        String conversationId = String.valueOf(body(request).get("id"));
        assertEquals(200, social.requestConversation(
                bearer(alice), Map.of("userId", "id-bob@example.com")).status());
        assertTrue(notifications(bob).stream().anyMatch(item ->
                "request-received".equals(item.get("type"))));

        assertEquals(403, social.messages(bearer(alice), conversationId, null).status());
        assertEquals(200, social.approveOrReject(bearer(bob), conversationId, true).status());
        assertEquals(List.of("id-bob@example.com"), social.friends(bearer(alice)).body());

        MemberSupport.Result sent = social.sendMessage(bearer(alice), conversationId,
                Map.of("text", "Salut Bob"));
        assertEquals(201, sent.status());
        String messageId = String.valueOf(body(sent).get("id"));
        MemberSupport.Result reply = social.sendMessage(bearer(bob), conversationId,
                Map.of("text", "Salut Alice", "replyToId", messageId));
        assertEquals(201, reply.status());
        assertEquals(messageId, map(body(reply).get("replyTo")).get("id"));

        assertEquals(200, social.messageAction(bearer(bob), messageId, "reaction",
                Map.of("emoji", "❤️")).status());
        assertEquals(200, social.messageAction(bearer(alice), messageId, "pin",
                Map.of("pinned", true)).status());
        Map<String, Object> thread = body(social.messages(bearer(alice), conversationId, 50));
        assertEquals(messageId, map(thread.get("pinnedMessage")).get("id"));
        assertEquals(1, ((Number) thread.get("unreadCount")).intValue());
        assertEquals(200, social.markRead(bearer(alice), conversationId).status());
        assertEquals(0, ((Number) body(social.messages(
                bearer(alice), conversationId, 50)).get("unreadCount")).intValue());

        // Transfert seulement vers un ami approuvé.
        String carolConversation = connect(alice, "id-carol@example.com", carol);
        MemberSupport.Result forwarded = social.messageAction(
                bearer(alice), messageId, "forward",
                Map.of("userIds", List.of("id-carol@example.com", "id-inconnu")));
        assertEquals(201, forwarded.status());
        assertEquals(2, list(body(forwarded).get("results")).size());
        assertTrue(body(social.messages(bearer(carol), carolConversation, 50))
                .toString().contains("Salut Bob"));

        assertEquals(200, social.messageAction(bearer(bob), messageId, "hide",
                Map.of()).status());
        assertTrue(list(body(social.messages(bearer(bob), conversationId, 50))
                .get("messages")).stream().map(this::map)
                .noneMatch(item -> messageId.equals(item.get("id"))));
        assertEquals(501, social.messageAction(bearer(alice), messageId, "translate",
                Map.of("targetLang", "es")).status());
        MemberSupport.Result report = social.reportMessage(
                bearer(bob), String.valueOf(body(reply).get("id")), Map.of());
        assertEquals(400, report.status());
        MemberSupport.Result reported = social.reportMessage(
                bearer(alice), String.valueOf(body(reply).get("id")),
                Map.of("reason", "test"));
        assertEquals(201, reported.status());
        assertEquals(200, social.reportMessage(
                bearer(alice), String.valueOf(body(reply).get("id")), Map.of()).status());

        // Préférences : sourdine catégorie + son/volume/vibration persistés.
        MemberSupport.Result prefs = social.notificationPreferences(bearer(bob), Map.of(
                "mutedCategories", List.of("messages", "inconnue"),
                "soundEnabled", false, "soundVolume", 2, "vibrationEnabled", false));
        assertEquals(200, prefs.status());
        Map<String, Object> savedPrefs = map(body(prefs).get("preferences"));
        assertEquals(List.of("messages"), savedPrefs.get("mutedCategories"));
        assertEquals(1.0, ((Number) savedPrefs.get("soundVolume")).doubleValue());
        assertEquals(false, savedPrefs.get("soundEnabled"));
        String notificationId = String.valueOf(notifications(bob).get(0).get("id"));
        assertEquals(200, social.markNotificationRead(bearer(bob), notificationId).status());
        assertEquals(200, social.markAllNotificationsRead(bearer(bob)).status());
        assertEquals(0, ((Number) body(social.notifications(bearer(bob)))
                .get("unreadCount")).intValue());
    }

    @Test
    void partageRecetteDemandePuisLot() {
        String alice = createUser("share-a@example.com", "Alice");
        String bob = createUser("share-b@example.com", "Bob");
        String recipeId = String.valueOf(publicData.publicRecipes().get(0).get("id"));

        MemberSupport.Result shared = social.shareRecipe(bearer(alice), Map.of(
                "userId", "id-share-b@example.com", "recipeId", recipeId,
                "preset", "taste", "lang", "es"));
        assertEquals(201, shared.status());
        String conversationId = String.valueOf(body(shared).get("id"));
        assertEquals("pending", body(shared).get("status"));
        assertEquals(200, social.approveOrReject(bearer(bob), conversationId, true).status());
        Map<String, Object> thread = body(social.messages(bearer(bob), conversationId, 50));
        assertEquals(1, list(thread.get("messages")).size());
        assertEquals(recipeId, map(list(thread.get("messages")).get(0)).get("recipeId"));

        MemberSupport.Result batch = social.shareRecipe(bearer(alice), Map.of(
                "userIds", List.of("id-share-b@example.com"),
                "recipeId", recipeId, "preset", "look", "lang", "fr"));
        assertEquals(201, batch.status());
        assertEquals(true, body(batch).get("ok"));
        assertTrue(body(social.messages(bearer(bob), conversationId, 50))
                .toString().contains("Regarde cette recette"));
    }

    @Test
    void adminInvisibleFilDirectEtNotificationSeule() {
        String member = createUser("member@example.com", "Membre");
        String admin = createUser("admin@example.com", "Admin");
        assertEquals(403, social.requestConversation(bearer(member),
                Map.of("userId", "id-admin@example.com")).status());
        assertEquals(403, social.requestConversation(bearer(admin),
                Map.of("userId", "id-member@example.com")).status());

        Map<String, Object> adminUser = users.findById("id-admin@example.com");
        Map<String, Object> memberUser = users.findById("id-member@example.com");
        Map<String, Object> message = social.adminMessage(
                adminUser, memberUser, "Bonjour du boss", false, false);
        assertNotNull(message);
        String conversationId = String.valueOf(message.get("conversationId"));
        Map<String, Object> inbox = list(social.conversations(bearer(member)).body())
                .stream().map(this::map).findFirst().orElseThrow();
        assertEquals(true, inbox.get("adminDirect"));
        assertEquals(false, inbox.get("replyable"));
        assertEquals(false, inbox.get("isConnectionRequest"));
        assertEquals("Chefs’ Compass", inbox.get("otherName"));
        assertEquals(false, inbox.get("otherOnline"));
        assertEquals(List.of(), social.friends(bearer(member)).body());
        assertEquals(403, social.sendMessage(bearer(member), conversationId,
                Map.of("text", "Merci")).status());
        assertEquals(403, social.setReplyable(bearer(member), conversationId,
                Map.of("replyable", true)).status());
        assertEquals(200, social.setReplyable(bearer(admin), conversationId,
                Map.of("replyable", true)).status());
        assertEquals(201, social.sendMessage(bearer(member), conversationId,
                Map.of("text", "Merci")).status());

        // Sourdine conversation : le fil admin contourne toujours.
        assertEquals(200, social.conversationPreferences(bearer(member), conversationId,
                Map.of("muted", true)).status());
        social.adminMessage(adminUser, memberUser, "Message important", true, false);
        assertTrue(notifications(member).stream().anyMatch(item ->
                "message-received".equals(item.get("type"))
                        && !Boolean.TRUE.equals(item.get("read"))));
        assertTrue(notifications(admin).stream().noneMatch(item ->
                String.valueOf(item.get("type")).startsWith("request-")));

        int conversationsBefore = list(social.conversations(bearer(admin)).body()).size();
        assertNotNull(social.adminNotifyOnly(adminUser, memberUser, "Notif seule"));
        assertEquals(conversationsBefore,
                list(social.conversations(bearer(admin)).body()).size());
        assertTrue(notifications(member).stream().anyMatch(item ->
                "admin-notification".equals(item.get("type"))
                        && item.get("conversationId") == null
                        && Boolean.FALSE.equals(item.get("replyable"))));

        // Suppression directe du propre message admin, niveau 2 pour le membre.
        assertEquals(200, social.deleteMessage(
                bearer(admin), String.valueOf(message.get("id")), "127.0.0.1").status());
        Map<String, Object> memberMessage = list(body(social.messages(
                bearer(member), conversationId, 50)).get("messages")).stream()
                .map(this::map)
                .filter(item -> "Merci".equals(item.get("text")))
                .findFirst().orElseThrow();
        assertEquals(202, social.deleteMessage(bearer(member),
                String.valueOf(memberMessage.get("id")), "127.0.0.1").status());
    }

    @Test
    void blocageEtChefIntrouvable() {
        String alice = createUser("block-a@example.com", "Alice");
        String bob = createUser("block-b@example.com", "Bob");
        String admin = createUser("admin@example.com", "Admin");
        String conversationId = connect(alice, "id-block-b@example.com", bob);
        assertEquals(403, account.block(bearer(alice),
                "id-admin@example.com", true).status());
        assertEquals(200, account.block(bearer(alice),
                "id-block-b@example.com", true).status());
        assertEquals(List.of(), social.conversations(bearer(alice)).body());
        assertEquals(403, social.requestConversation(bearer(bob),
                Map.of("userId", "id-block-a@example.com")).status());
        assertEquals(200, account.block(bearer(alice),
                "id-block-b@example.com", false).status());

        String carol = createUser("gone@example.com", "Carol");
        String keptConversation = connect(alice, "id-gone@example.com", carol);
        social.sendMessage(bearer(carol), keptConversation, Map.of("text", "Au revoir"));
        users.delete("id-gone@example.com");
        Map<String, Object> thread = body(social.messages(
                bearer(alice), keptConversation, 50));
        assertEquals(true, thread.get("otherDeleted"));
        assertEquals("Chef not found", thread.get("otherName"));
        assertEquals(false, thread.get("replyable"));
        assertEquals(403, social.sendMessage(bearer(alice), keptConversation,
                Map.of("text", "Tu es là ?")).status());
        assertFalse(social.friends(bearer(alice)).body().toString()
                .contains("id-gone@example.com"));
        assertNotNull(conversationId);
        assertNotNull(admin);
    }

    @Test
    void appareilsRegroupesPresenceEtRevocation() {
        String token = createUser("device@example.com", "Device");
        Map<String, String> chrome = Map.of(
                "user-agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 Chrome/120.0 Safari/537.36",
                "cf-ipcity", "Lille", "cf-ipcountry", "FR",
                "cf-iplatitude", "50.63", "cf-iplongitude", "3.08");
        String chromeToken = login("device@example.com", chrome, Map.of());
        String duplicateToken = login("device@example.com", chrome, Map.of());
        Map<String, String> xiaomi = Map.of(
                "user-agent", "Mozilla/5.0 (Linux; Android 14; Redmi Note 13) "
                        + "AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
        String phoneToken = login("device@example.com", xiaomi,
                Map.of("model", "Redmi Note 13", "platform", "Android", "mobile", true));

        AuthService.Result sessions = auth.listSessions(bearer(chromeToken), chrome);
        assertEquals(200, sessions.status());
        assertEquals(3, ((Number) sessions.body().get("count")).intValue());
        assertEquals(4, ((Number) sessions.body().get("sessionCount")).intValue());
        Map<String, Object> current = list(sessions.body().get("sessions")).stream()
                .map(this::map).filter(item -> Boolean.TRUE.equals(item.get("current")))
                .findFirst().orElseThrow();
        assertEquals(2, ((Number) current.get("groupedCount")).intValue());
        assertEquals("Lille", current.get("city"));
        Map<String, Object> phone = list(sessions.body().get("sessions")).stream()
                .map(this::map).filter(item -> "Xiaomi".equals(item.get("brand")))
                .findFirst().orElseThrow();
        assertEquals("Redmi Note 13", phone.get("model"));
        assertEquals(400, auth.revokeSession(
                bearer(chromeToken), String.valueOf(current.get("id"))).status());
        assertEquals(404, auth.revokeSession(bearer(chromeToken), "inconnu").status());
        assertEquals(200, auth.revokeSession(
                bearer(chromeToken), String.valueOf(phone.get("id"))).status());
        assertEquals(401, auth.session(bearer(phoneToken)).status());

        MemberSupport.Result heartbeat = account.heartbeat(bearer(duplicateToken),
                Map.of("tabId", "pc", "deviceHints",
                        Map.of("platform", "Windows", "mobile", false)), chrome);
        assertEquals(true, body(heartbeat).get("online"));
        AuthService.Result after = auth.listSessions(bearer(chromeToken), chrome);
        Map<String, Object> active = list(after.body().get("sessions")).stream()
                .map(this::map).filter(item -> Boolean.TRUE.equals(item.get("current")))
                .findFirst().orElseThrow();
        assertEquals(true, active.get("active"));
        AuthService.Result revoked = auth.revokeOtherSessions(bearer(chromeToken));
        assertEquals(200, revoked.status());
        assertEquals(1, ((Number) revoked.body().get("count")).intValue());
        assertEquals(401, auth.session(bearer(token)).status());
        assertEquals(200, auth.session(bearer(duplicateToken)).status());
    }

    @Test
    void descriptionAppareilSansMarqueInventee() {
        Map<String, Object> opaque = devices.describe(
                "Mozilla/5.0 (Linux; Android 14; 2201116SG) Chrome/120.0 Mobile",
                Map.of());
        assertEquals("", opaque.get("brand"));
        assertEquals("2201116SG", opaque.get("model"));
        Map<String, Object> poco = devices.describe(
                "Mozilla/5.0 (Linux; Android 14; K) Chrome/120.0 Mobile",
                Map.of("model", "POCO X6", "platform", "Android", "mobile", true));
        assertEquals("Xiaomi", poco.get("brand"));
        assertEquals("POCO X6", poco.get("model"));
        assertEquals("unknown", devices.describe("", Map.of()).get("device"));
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private String connect(String fromToken, String toId, String toToken) {
        MemberSupport.Result request = social.requestConversation(
                bearer(fromToken), Map.of("userId", toId));
        assertEquals(201, request.status(), String.valueOf(request.body()));
        String conversationId = String.valueOf(body(request).get("id"));
        assertEquals(200, social.approveOrReject(
                bearer(toToken), conversationId, true).status());
        return conversationId;
    }

    private List<Map<String, Object>> notifications(String token) {
        return list(body(social.notifications(bearer(token))).get("notifications"))
                .stream().map(this::map).toList();
    }

    private String createUser(String email, String firstName) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "id-" + email);
        user.put("email", email);
        user.put("firstName", firstName);
        user.put("lastName", "Chef");
        user.put("role", "admin@example.com".equals(email) ? "admin" : "user");
        user.put("moderationStatus", "approved");
        user.put("verified", true);
        user.put("emailVerificationRequired", false);
        user.put("bio", "Une bio assez longue pour être visible dans la communauté.");
        user.put("specialties", List.of("Cuisine maison"));
        user.put("lang", "fr");
        user.put("passwordHash", passwords.encode("motdepasse123"));
        users.save(user);
        return login(email);
    }

    private String login(String email) {
        return login(email, Map.of("user-agent", "test"), Map.of());
    }

    private String login(String email, Map<String, String> headers,
                         Map<String, Object> hints) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("email", email);
        input.put("password", "motdepasse123");
        input.put("deviceHints", hints);
        AuthService.Result result = auth.login(input, "127.0.0.1", headers);
        assertEquals(200, result.status(), String.valueOf(result.body()));
        return String.valueOf(result.body().get("token"));
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(MemberSupport.Result result) {
        return (Map<String, Object>) result.body();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(Object value) {
        return (List<Object>) value;
    }
}
