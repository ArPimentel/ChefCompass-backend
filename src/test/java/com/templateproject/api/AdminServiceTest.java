package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.templateproject.api.service.AccountService;
import com.templateproject.api.service.AdminNotifier;
import com.templateproject.api.service.AdminService;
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
import com.templateproject.api.service.RecipeValidation;
import com.templateproject.api.service.SocialService;
import com.templateproject.api.service.TranslationService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

// Parcours Admin/modération du lot 5, sans base ni envoi réel.
class AdminServiceTest {

    static class FakeMailer implements AuthMailer {
        List<String> verifications = new ArrayList<>();
        List<String> templates = new ArrayList<>();

        public boolean isConfigured() { return true; }
        public boolean sendVerification(Map<String, Object> user, String rawToken) {
            verifications.add(String.valueOf(user.get("email")));
            return true;
        }
        public boolean sendPasswordReset(Map<String, Object> user, String rawToken) { return true; }
        public boolean sendWelcome(Map<String, Object> user) { return true; }
        public boolean sendPasswordChanged(Map<String, Object> user) { return true; }
        public boolean sendTemplate(Map<String, Object> user, String kind,
                                    Map<String, Object> template, Map<String, Object> vars) {
            templates.add(kind + ":" + user.get("email"));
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
    private final AuthService auth = new AuthService(users, passwords, mailer,
            new DeviceService(), "admin@example.com", "", "", "");
    private final PublicDataService publicData = new PublicDataService(data, users);
    private final MemberSupport support = new MemberSupport(
            auth, users, data, publicData, notifier, mailer);
    private final DeletionRequestService deletions = new DeletionRequestService(
            support, "https://chef-compass.fr", "admin@example.com");
    private final AccountService account = new AccountService(
            support, new ImageModerationService(), passwords, deletions);
    private final SocialService social = new SocialService(
            support, deletions, new TranslationService());
    private final AdminService admin = new AdminService(support, social, deletions,
            account, passwords, new RecipeValidation(),
            "https://chef-compass.fr", "jeton-test");

    @Test
    void rolesMembresSanctionsEtProfilTest() {
        String adminToken = createUser("admin@example.com", "Admin", "admin", true);
        String memberToken = createUser("member@example.com", "Membre", "user", true);
        String moderatorToken = createUser("modo@example.com", "Modo", "moderator", true);

        assertEquals(401, admin.users(null, null).status());
        assertEquals(403, admin.users(bearer(memberToken), null).status());
        assertEquals(403, admin.users(bearer(moderatorToken), null).status());
        assertEquals(200, admin.users(null, "jeton-test").status());
        assertEquals(403, admin.announcement(null, "jeton-test",
                Map.of("text", "Bonjour")).status());
        MemberSupport.Result queue = admin.moderationQueue(bearer(moderatorToken), null);
        assertEquals(200, queue.status());
        assertEquals("moderator", body(queue).get("role"));
        assertEquals(List.of(), body(queue).get("profiles"));

        MemberSupport.Result created = admin.createUser(bearer(adminToken), null, Map.of(
                "email", "nouveau@example.com", "password", "motdepasse123",
                "firstName", "Nouveau", "lastName", "Chef"));
        assertEquals(201, created.status());
        assertEquals(true, body(created).get("verificationEmailSent"));
        assertTrue(mailer.verifications.contains("nouveau@example.com"));
        assertEquals(409, admin.createUser(bearer(adminToken), null, Map.of(
                "email", "nouveau@example.com", "password", "motdepasse123")).status());

        assertEquals(400, admin.createTestProfile(bearer(adminToken), null, Map.of(
                "email", "vrai@gmail.com", "password", "motdepasse123",
                "firstName", "Test")).status());
        MemberSupport.Result test = admin.createTestProfile(bearer(adminToken), null, Map.of(
                "email", "test@example.com", "password", "motdepasse123",
                "firstName", "Test", "approve", true));
        assertEquals(201, test.status());
        assertEquals(true, body(test).get("isTestProfile"));
        assertEquals(false, body(test).get("verificationEmailSent"));

        assertEquals(200, admin.changeRole(bearer(adminToken), null,
                "id-member@example.com", Map.of("role", "moderator")).status());
        assertEquals(200, admin.changeRole(bearer(adminToken), null,
                "id-member@example.com", Map.of("role", "user")).status());
        assertEquals(400, admin.changeRole(bearer(adminToken), null,
                "id-admin@example.com", Map.of("role", "user")).status());

        assertEquals(400, admin.banOrUnban(bearer(adminToken), null,
                "id-member@example.com", true, Map.of("reason", "x")).status());
        assertEquals(400, admin.banOrUnban(bearer(adminToken), null,
                "id-member@example.com", true,
                Map.of("reason", "Insultes répétées", "durationDays", 2)).status());
        MemberSupport.Result banned = admin.banOrUnban(bearer(adminToken), null,
                "id-member@example.com", true,
                Map.of("reason", "Insultes répétées", "durationDays", 7));
        assertEquals(200, banned.status());
        assertEquals(true, body(banned).get("emailSent"));
        assertEquals(401, auth.session(bearer(memberToken)).status());
        assertTrue(mailer.templates.contains("banned:member@example.com"));
        assertEquals(200, admin.banOrUnban(bearer(adminToken), null,
                "id-member@example.com", false, Map.of()).status());
        assertEquals(409, admin.banOrUnban(bearer(adminToken), null,
                "id-member@example.com", false, Map.of()).status());

        assertEquals(200, admin.pauseOrResume(bearer(adminToken), null,
                "id-member@example.com", true).status());
        assertEquals(true, users.findById("id-member@example.com").get("profilePaused"));
        assertEquals(200, admin.pauseOrResume(bearer(adminToken), null,
                "id-member@example.com", false).status());

        Map<String, Object> review = new LinkedHashMap<>();
        review.put("id", "avis-1");
        review.put("recipeId", "1");
        review.put("userId", "id-member@example.com");
        review.put("rating", 4);
        review.put("comment", "Très bon plat maison");
        data.save("cc_reviews", review);
        MemberSupport.Result edited = admin.editReview(bearer(adminToken), null, "avis-1",
                Map.of("rating", 4.5, "comment", "Très bon plat, merci"));
        assertEquals(200, edited.status());
        assertEquals(4.5, ((Number) body(edited).get("rating")).doubleValue());
        assertEquals(400, admin.editReview(bearer(adminToken), null, "avis-1",
                Map.of("rating", 4.2)).status());
    }

    @Test
    void messageAnnonceEtEmailType() {
        String adminToken = createUser("admin@example.com", "Admin", "admin", true);
        String completeToken = createUser("complete@example.com", "Complet", "user", true);
        createUser("incomplete@example.com", "Incomplet", "user", false);

        MemberSupport.Result message = admin.messageUser(bearer(adminToken), null,
                "id-incomplete@example.com", Map.of(
                        "text", "Bonjour, complète ton profil",
                        "mode", "notification", "channel", "both"));
        assertEquals(201, message.status());
        assertEquals(true, body(message).get("emailSent"));
        assertNotNull(body(message).get("notificationId"));

        MemberSupport.Result announcement = admin.announcement(bearer(adminToken), null,
                Map.of("text", "Nouvelle recette de saison", "channel", "both"));
        assertEquals(201, announcement.status());
        assertEquals(1, ((Number) body(announcement).get("recipients")).intValue());
        assertEquals(1, ((Number) body(announcement).get("emailsSent")).intValue());

        MemberSupport.Result blank = admin.blankEmail(bearer(adminToken), null, Map.of(
                "subject", "Atelier cuisine", "title", "Atelier samedi",
                "eyebrow", "Communauté",
                "body", "Nous cuisinons ensemble samedi matin à Lille.",
                "channel", "both"));
        assertEquals(201, blank.status());
        assertEquals(2, ((Number) body(blank).get("recipients")).intValue());
        assertEquals(2, ((Number) body(blank).get("siteSent")).intValue());
        assertEquals(2, ((Number) body(blank).get("emailsSent")).intValue());
        assertEquals(400, admin.blankEmail(bearer(adminToken), null, Map.of(
                "subject", "Test", "title", "Test", "body", "court")).status());

        Map<String, Object> inbox = list(social.conversations(bearer(completeToken)).body())
                .stream().map(this::map).findFirst().orElseThrow();
        assertEquals(true, inbox.get("adminDirect"));
        assertEquals(false, inbox.get("replyable"));
    }

    @Test
    void recettesLotExportImport() {
        String adminToken = createUser("admin@example.com", "Admin", "admin", true);
        String recipeId = String.valueOf(publicData.publicRecipes().get(0).get("id"));

        MemberSupport.Result exported = admin.recipesAction(bearer(adminToken), null,
                "export", Map.of("ids", List.of(recipeId)));
        assertEquals(200, exported.status());
        assertEquals("chefcompass-recipes-v1", body(exported).get("schema"));
        Map<String, Object> exportedRecipe =
                map(list(body(exported).get("recipes")).get(0));

        MemberSupport.Result preview = admin.recipesAction(bearer(adminToken), null,
                "bulk-preview", Map.of("ids", List.of(recipeId),
                        "patch", Map.of("cook_time", 50)));
        assertEquals(200, preview.status());
        assertEquals(true, body(preview).get("preview"));
        assertEquals(1, ((Number) body(preview).get("changedCount")).intValue());
        assertFalse(String.valueOf(publicData.publicRecipes().get(0).get("cook_time"))
                .equals("50"));

        MemberSupport.Result applied = admin.recipesAction(bearer(adminToken), null,
                "bulk-apply", Map.of("ids", List.of(recipeId),
                        "patch", Map.of("cook_time", 50)));
        assertEquals(200, applied.status());
        assertEquals(true, body(applied).get("applied"));
        assertEquals(50, ((Number) recipe(recipeId).get("cook_time")).intValue());

        Map<String, Object> imported = new LinkedHashMap<>(exportedRecipe);
        imported.put("cook_time", 55);
        MemberSupport.Result importPreview = admin.recipesAction(bearer(adminToken), null,
                "import-preview", Map.of("payload", Map.of(
                        "schema", "chefcompass-recipes-v1",
                        "recipes", List.of(imported))));
        assertEquals(200, importPreview.status(),
                String.valueOf(importPreview.body()));
        assertEquals(1, ((Number) body(importPreview).get("changedCount")).intValue());
        assertEquals(400, admin.recipesAction(bearer(adminToken), null,
                "bulk-preview", Map.of("ids", List.of(recipeId),
                        "patch", Map.of("ownerId", "pirate"))).status());
        assertEquals(400, admin.recipesAction(bearer(adminToken), null,
                "export", Map.of("ids", List.of("inconnue"))).status());
    }

    @Test
    void contenuModelesEtModeration() {
        String adminToken = createUser("admin@example.com", "Admin", "admin", true);
        String moderatorToken = createUser("modo@example.com", "Modo", "moderator", true);

        MemberSupport.Result content = admin.siteContent(
                bearer(adminToken), null, "GET", Map.of());
        assertEquals(200, content.status());
        Map<String, Object> editable = map(body(content).get("content"));
        map(map(editable.get("home")).get("fr")).put("title", "Bienvenue chez les chefs");
        assertEquals(200, admin.siteContent(bearer(adminToken), null, "PUT",
                Map.of("content", editable)).status());
        assertTrue(String.valueOf(publicData.siteContent()).contains("Bienvenue chez les chefs"));
        map(map(editable.get("home")).get("fr")).put("title", "<script>alert(1)</script>");
        assertEquals(400, admin.siteContent(bearer(adminToken), null, "PUT",
                Map.of("content", editable)).status());
        assertEquals(200, admin.siteContent(
                bearer(adminToken), null, "DELETE", Map.of()).status());

        MemberSupport.Result templates = admin.emailTemplates(
                bearer(adminToken), null, "GET", Map.of());
        assertEquals(200, templates.status());
        assertTrue(list(body(templates).get("kinds")).contains("profileDeleted"));
        assertEquals(200, admin.emailTemplates(bearer(adminToken), null, "PUT",
                Map.of("templates", body(templates).get("templates"))).status());
        assertEquals(200, admin.emailTemplates(bearer(adminToken), null, "TEST",
                Map.of("kind", "announcement", "lang", "es")).status());
        assertTrue(mailer.templates.contains("announcement:admin@example.com"));
        assertEquals(200, admin.emailTemplates(
                bearer(adminToken), null, "DELETE", Map.of()).status());

        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("id", "id-pending");
        pending.put("email", "pending@example.com");
        pending.put("firstName", "Pending");
        pending.put("lastName", "Chef");
        pending.put("role", "user");
        pending.put("moderationStatus", "pending");
        pending.put("verified", true);
        pending.put("bio", "courte");
        pending.put("specialties", List.of());
        users.save(pending);
        assertEquals(409, admin.decideProfile(
                bearer(adminToken), null, "id-pending", true).status());
        pending.put("bio", "Une bio assez longue pour être visible dans la communauté.");
        pending.put("specialties", List.of("Pâtisserie"));
        users.save(pending);
        assertEquals(200, admin.decideProfile(
                bearer(adminToken), null, "id-pending", true).status());

        Map<String, Object> comment = new LinkedHashMap<>();
        comment.put("id", "avis-signale");
        comment.put("recipeId", "1");
        comment.put("userId", "id-pending");
        comment.put("comment", "Commentaire signalé");
        comment.put("moderationStatus", "approved");
        data.save("cc_reviews", comment);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("id", "report-1");
        report.put("kind", "content-report");
        report.put("contentType", "comment");
        report.put("contentId", "avis-signale");
        report.put("ownerId", "id-pending");
        report.put("status", "pending");
        data.save("cc_moderation_queue", report);
        assertEquals(200, admin.decideContent(
                bearer(moderatorToken), null, "report-1", true).status());
        assertEquals("hidden", data.rows("cc_reviews").stream()
                .filter(row -> "avis-signale".equals(row.get("id")))
                .findFirst().orElseThrow().get("moderationStatus"));
        assertEquals(409, admin.decideContent(
                bearer(moderatorToken), null, "report-1", true).status());

        Map<String, Object> photo = new LinkedHashMap<>();
        photo.put("id", "photo-1");
        photo.put("kind", "profile-photo");
        photo.put("ownerId", "id-pending");
        photo.put("image", "data:image/png;base64,abc");
        photo.put("status", "pending");
        photo.put("reason", "manual");
        data.save("cc_moderation_queue", photo);
        assertEquals(400, admin.decideImage(bearer(moderatorToken), null,
                "photo-1", false, Map.of()).status());
        MemberSupport.Result rejected = admin.decideImage(bearer(moderatorToken), null,
                "photo-1", false, Map.of("reason", "Photo floue"));
        assertEquals(200, rejected.status());
        assertFalse(body(rejected).containsKey("image"));
        assertTrue(mailer.templates.contains("profilePhotoRejected:pending@example.com"));
    }

    @Test
    void suppressionNiveau2HistoriqueEtConfirmation() {
        String adminToken = createUser("admin@example.com", "Admin", "admin", true);
        createUser("gone@example.com", "Gone", "user", true);

        assertEquals(400, admin.deleteUser(bearer(adminToken), null,
                "id-gone@example.com", Map.of()).status());
        MemberSupport.Result requested = admin.deleteUser(bearer(adminToken), null,
                "id-gone@example.com", Map.of("reason", "Compte de test à supprimer"));
        assertEquals(202, requested.status());
        assertNotNull(users.findById("id-gone@example.com"));
        String link = String.valueOf(notifier.events.get(notifier.events.size() - 1).get("link"));
        String rawToken = link.substring(link.indexOf("token=") + 6);

        MemberSupport.Result info = admin.deletionConfirmInfo(rawToken);
        assertEquals(200, info.status());
        assertEquals("Compte de test à supprimer", body(info).get("reason"));
        assertEquals(400, admin.confirmDeletion(Map.of(
                "token", rawToken, "password", "motdepasse123",
                "confirmation", "supprimer"), "127.0.0.1").status());
        assertEquals(401, admin.confirmDeletion(Map.of(
                "token", rawToken, "password", "mauvais",
                "confirmation", "SUPPRIMER"), "127.0.0.1").status());
        MemberSupport.Result confirmed = admin.confirmDeletion(Map.of(
                "token", rawToken, "password", "motdepasse123",
                "confirmation", "SUPPRIMER"), "127.0.0.1");
        assertEquals(200, confirmed.status(), String.valueOf(confirmed.body()));
        assertEquals(1L, ((Number) body(confirmed).get("deleted")).longValue());
        assertEquals(null, users.findById("id-gone@example.com"));
        assertTrue(mailer.templates.contains("profileDeleted:gone@example.com"));
        assertEquals(400, admin.deletionConfirmInfo(rawToken).status());

        MemberSupport.Result history = admin.deletionHistory(bearer(adminToken), null);
        assertEquals(200, history.status());
        Map<String, Object> entry = map(list(body(history).get("history")).get(0));
        assertEquals("deleted", entry.get("status"));
        assertEquals("Compte de test à supprimer", entry.get("reason"));
        assertEquals(true, entry.get("personEmailSent"));

        // Recette seed : demande puis confirmation, tombstone posé.
        String recipeId = String.valueOf(publicData.publicRecipes().get(0).get("id"));
        Map<String, Object> adminUser = users.findById("id-admin@example.com");
        assertEquals(202, deletions.request(adminUser,
                List.of(Map.of("type", "recipe", "id", recipeId)), null).status());
        String recipeLink = String.valueOf(
                notifier.events.get(notifier.events.size() - 1).get("link"));
        String recipeToken = recipeLink.substring(recipeLink.indexOf("token=") + 6);
        assertEquals(200, admin.confirmDeletion(Map.of(
                "token", recipeToken, "password", "motdepasse123",
                "confirmation", "SUPPRIMER"), "127.0.0.1").status());
        assertEquals(null, recipe(recipeId));
        assertTrue(data.deletedSeedIds().contains(recipeId));
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private String createUser(String email, String firstName, String role, boolean complete) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "id-" + email);
        user.put("email", email);
        user.put("firstName", firstName);
        user.put("lastName", "Chef");
        user.put("role", role);
        user.put("moderationStatus", "approved");
        user.put("verified", true);
        user.put("emailVerificationRequired", false);
        user.put("bio", complete
                ? "Une bio assez longue pour être visible dans la communauté." : "courte");
        user.put("specialties", complete ? List.of("Cuisine maison") : List.of());
        user.put("lang", "fr");
        user.put("passwordHash", passwords.encode("motdepasse123"));
        users.save(user);
        AuthService.Result result = auth.login(Map.of(
                "email", email, "password", "motdepasse123"),
                "127.0.0.1", Map.of("user-agent", "test"));
        assertEquals(200, result.status(), String.valueOf(result.body()));
        return String.valueOf(result.body().get("token"));
    }

    private Map<String, Object> recipe(String id) {
        return publicData.publicRecipes().stream()
                .filter(item -> id.equals(String.valueOf(item.get("id"))))
                .findFirst().orElse(null);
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
