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
import com.templateproject.api.service.CommentService;
import com.templateproject.api.service.DeletionRequestService;
import com.templateproject.api.service.ImageModerationService;
import com.templateproject.api.service.MemberSupport;
import com.templateproject.api.service.PasswordService;
import com.templateproject.api.service.ProfanityFilter;
import com.templateproject.api.service.PublicDataService;
import com.templateproject.api.service.RecipeMemberService;
import com.templateproject.api.service.RecipeValidation;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

// Parcours compte et recettes du lot 3, sans base ni envoi réel :
// store mémoire partagé, faux mailer, faux notifier admin.
class MemberServiceTest {

    static class FakeMailer implements AuthMailer {
        String lastResetToken;
        int accountDeleted;
        List<String> sanctions = new ArrayList<>();

        public boolean isConfigured() {
            return true;
        }

        public boolean sendVerification(Map<String, Object> user, String rawToken) {
            return true;
        }

        public boolean sendPasswordReset(Map<String, Object> user, String rawToken) {
            lastResetToken = rawToken;
            return true;
        }

        public boolean sendWelcome(Map<String, Object> user) {
            return true;
        }

        public boolean sendPasswordChanged(Map<String, Object> user) {
            return true;
        }

        public boolean sendAccountDeleted(String email, String lang) {
            accountDeleted++;
            return true;
        }

        public boolean sendCommentSanction(Map<String, Object> user, String sanction, String until) {
            sanctions.add(sanction);
            return true;
        }
    }

    static class FakeNotifier implements AdminNotifier {
        boolean sent = true;
        List<Map<String, Object>> events = new ArrayList<>();

        public Result notifyAdmin(Map<String, Object> event) {
            events.add(event);
            return new Result(sent, sent ? "test" : "log");
        }
    }

    private final FakeMailer mailer = new FakeMailer();
    private final FakeNotifier notifier = new FakeNotifier();
    private final CcDataStore data = new CcDataStore((JdbcTemplate) null);
    private final CcUserStore users = new CcUserStore(data);
    private final PasswordService passwords = new PasswordService();
    private final AuthService auth = new AuthService(users, passwords, mailer,
            "admin@example.com", "", "", "");
    private final PublicDataService publicData = new PublicDataService(data, users);
    private final MemberSupport support = new MemberSupport(
            auth, users, data, publicData, notifier, mailer);
    private final DeletionRequestService deletions = new DeletionRequestService(
            support, "https://chef-compass.fr", "admin@example.com");
    private final AccountService account = new AccountService(
            support, new ImageModerationService(), passwords, deletions);
    private final RecipeMemberService recipes = new RecipeMemberService(
            support, new RecipeValidation(), new ImageModerationService(), deletions, account);
    private final CommentService comments = new CommentService(
            support, new ProfanityFilter(), deletions);

    // --- Profil, pause, présence ------------------------------------------------------

    @Test
    void profilIncompletPuisCompletEtPhotoEnAttente() {
        String token = createUser("profil@example.com", "pending", "", List.of());
        MemberSupport.Result incomplete = account.updateProfile("Bearer " + token,
                Map.of("firstName", "Arturo", "bio", "Trop court"));
        assertEquals(400, incomplete.status());
        assertEquals("profile-incomplete", body(incomplete).get("error"));
        assertTrue(list(body(incomplete).get("fields")).contains("bio"));
        assertTrue(list(body(incomplete).get("fields")).contains("specialties"));

        MemberSupport.Result saved = account.updateProfile("Bearer " + token, Map.of(
                "firstName", "Arturo", "lastName", "Pimentel",
                "bio", "Cuisinier passionné, je partage mes recettes maison.",
                "specialties", List.of("Cuisine maison")));
        assertEquals(200, saved.status());
        assertEquals("Cuisinier passionné, je partage mes recettes maison.",
                body(account.profile("Bearer " + token)).get("bio"));

        // Photo seule : acceptée, mais en modération manuelle sans provider IA.
        String photo = pngDataUrl(240, 240);
        MemberSupport.Result photoResult = account.updateProfile(
                "Bearer " + token, Map.of("photo", photo));
        assertEquals(200, photoResult.status());
        assertEquals("pending", body(photoResult).get("photoStatus"));
        assertEquals(true, body(photoResult).get("photoPending"));
        Map<String, Object> profile = body(account.profile("Bearer " + token));
        assertEquals(true, profile.get("photoPending"));
        assertEquals(photo, profile.get("pendingPhoto"));
        assertEquals(null, profile.get("photo"));
    }

    @Test
    void pauseDeconnecteToutPuisReprise() {
        String token = createUser("pause@example.com", "approved",
                "Une bio assez longue pour être visible dans la communauté.",
                List.of("Pâtisserie"));
        MemberSupport.Result paused = account.pause("Bearer " + token);
        assertEquals(200, paused.status());
        assertEquals(true, body(paused).get("signedOutAll"));
        assertEquals(401, account.profile("Bearer " + token).status());

        String newToken = login("pause@example.com");
        assertEquals(true, body(account.profile("Bearer " + newToken)).get("profilePaused"));
        assertEquals(403, recipes.createRecipe("Bearer " + newToken, validRecipe()).status());
        assertEquals(200, account.resume("Bearer " + newToken).status());
        assertEquals(false, body(account.profile("Bearer " + newToken)).get("profilePaused"));
    }

    @Test
    void presenceHeartbeatOfflineEtMasquee() {
        String token = createUser("presence@example.com", "approved",
                "Une bio assez longue pour être visible dans la communauté.",
                List.of("Pâtisserie"));
        MemberSupport.Result heartbeat = account.heartbeat(
                "Bearer " + token, Map.of("tabId", "onglet-1"));
        assertEquals(true, body(heartbeat).get("online"));
        assertTrue(list(body(account.presence(null)).get("presence")).stream()
                .anyMatch(item -> Boolean.TRUE.equals(map(item).get("online"))));

        MemberSupport.Result offline = account.offline(
                "Bearer " + token, Map.of("tabId", "onglet-1"));
        assertEquals(false, body(offline).get("online"));

        account.heartbeat("Bearer " + token, Map.of("tabId", "onglet-2"));
        account.setPresence("Bearer " + token, Map.of("hideOnline", true));
        assertTrue(list(body(account.presence(null)).get("presence")).stream()
                .allMatch(item -> Boolean.FALSE.equals(map(item).get("online"))));
    }

    // --- Recettes et favoris -------------------------------------------------------------

    @Test
    void recetteCreeeEnAttentePuisVisibleApresApprobation() {
        String token = approvedUser("chef@example.com");
        Map<String, Object> payload = validRecipe();
        payload.put("id", "id-pirate");
        payload.put("ownerId", "quelqu-un-d-autre");
        payload.put("moderationStatus", "approved");
        payload.put("reference", true);
        MemberSupport.Result created = recipes.createRecipe("Bearer " + token, payload);
        assertEquals(201, created.status());
        Map<String, Object> recipe = body(created);
        assertFalse("id-pirate".equals(recipe.get("id")));
        assertEquals("pending", recipe.get("moderationStatus"));
        assertFalse(Boolean.TRUE.equals(recipe.get("reference")));
        String recipeId = String.valueOf(recipe.get("id"));

        assertTrue(list(recipes.recipes(null).body()).stream()
                .noneMatch(item -> recipeId.equals(String.valueOf(map(item).get("id")))));
        assertEquals(1, list(recipes.myRecipes("Bearer " + token).body()).size());

        approveRecipe(recipeId);
        assertTrue(list(recipes.recipes(null).body()).stream()
                .anyMatch(item -> recipeId.equals(String.valueOf(map(item).get("id")))));

        String other = approvedUser("autre@example.com");
        assertEquals(403, recipes.updateRecipe("Bearer " + other, recipeId,
                Map.of("recipe_name", "Recette piratée")).status());
        MemberSupport.Result updated = recipes.updateRecipe("Bearer " + token, recipeId,
                Map.of("recipe_name", "Arepas maison", "servings", 6));
        assertEquals(200, updated.status());
        assertEquals("Arepas maison", body(updated).get("recipe_name"));
        assertEquals(400, recipes.updateRecipe("Bearer " + token, recipeId,
                Map.of("servings", 99)).status());
    }

    @Test
    void validationRecetteEtFavoris() {
        String token = approvedUser("valid@example.com");
        Map<String, Object> bad = validRecipe();
        bad.put("ingredients", List.of("Viande 200g: 200 g", "Riz: une pincée"));
        MemberSupport.Result refused = recipes.createRecipe("Bearer " + token, bad);
        assertEquals(400, refused.status());
        assertEquals(List.of("ingredients"), body(refused).get("fields"));

        String recipeId = createApprovedRecipe(token);
        MemberSupport.Result favorites = recipes.addFavorite(
                "Bearer " + token, Map.of("recipeId", recipeId));
        assertTrue(list(favorites.body()).contains(recipeId));
        assertEquals(404, recipes.addFavorite(
                "Bearer " + token, Map.of("recipeId", "inconnue")).status());
        assertEquals(400, recipes.addFavorite("Bearer " + token, Map.of()).status());
        assertFalse(list(recipes.removeFavorite("Bearer " + token, recipeId).body())
                .contains(recipeId));
    }

    @Test
    void moderationImageInvalideEtEnAttente() {
        String token = approvedUser("photo@example.com");
        assertEquals(400, recipes.moderationImage("Bearer " + token,
                Map.of("image", "data:image/png;base64,"
                        + Base64.getEncoder().encodeToString("pas un png".getBytes()))).status());
        MemberSupport.Result pending = recipes.moderationImage("Bearer " + token,
                Map.of("image", pngDataUrl(300, 300)));
        assertEquals(202, pending.status());
        assertEquals("pending", body(pending).get("status"));
        assertNotNull(body(pending).get("queueId"));
        assertEquals(400, recipes.moderationImage("Bearer " + token,
                Map.of("image", pngDataUrl(100, 300))).status());
    }

    // --- Commentaires -----------------------------------------------------------------------

    @Test
    void commentaireAvisSignalementEtFauxPositifs() {
        String owner = approvedUser("owner@example.com");
        String recipeId = createApprovedRecipe(owner);
        String guest = approvedUser("guest@example.com");

        MemberSupport.Result added = comments.add("Bearer " + guest, recipeId,
                Map.of("content", "Recette culinaire con pollo, a bite of cake, merci !",
                        "rating", 4.5));
        assertEquals(201, added.status());
        assertEquals(4.5, body(added).get("rating"));
        String commentId = String.valueOf(body(added).get("id"));
        assertEquals(1, list(comments.list(null, recipeId).body()).size());
        assertEquals(400, comments.add("Bearer " + guest, recipeId,
                Map.of("content", "x")).status());
        assertEquals(400, comments.add("Bearer " + guest, recipeId,
                Map.of("content", "Très bon plat maison", "rating", 7)).status());

        assertEquals(400, comments.report("Bearer " + guest, commentId, Map.of()).status());
        MemberSupport.Result report = comments.report("Bearer " + owner, commentId, Map.of());
        assertEquals(201, report.status());
        MemberSupport.Result duplicate = comments.report("Bearer " + owner, commentId, Map.of());
        assertEquals(200, duplicate.status());
        assertEquals(true, body(duplicate).get("duplicate"));
    }

    @Test
    void sanctionsProgressivesEtGrave() {
        String owner = approvedUser("sanction-owner@example.com");
        String recipeId = createApprovedRecipe(owner);
        String rude = approvedUser("rude@example.com");

        MemberSupport.Result warning = comments.add("Bearer " + rude, recipeId,
                Map.of("content", "quelle merde cette recette"));
        assertEquals(403, warning.status());
        assertEquals("warning", body(warning).get("sanction"));
        assertTrue(list(comments.list(null, recipeId).body()).isEmpty());

        MemberSupport.Result muted = comments.add("Bearer " + rude, recipeId,
                Map.of("content", "m.e.r.d.e encore"));
        assertEquals("muted", body(muted).get("sanction"));
        assertEquals("comment-muted", body(comments.add("Bearer " + rude, recipeId,
                Map.of("content", "Commentaire propre pendant le silence"))).get("error"));

        // Silence expiré : la troisième faute bannit 7 jours et déconnecte.
        Map<String, Object> rudeUser = users.findByEmail("rude@example.com");
        rudeUser.put("commentMutedUntil", "2000-01-01T00:00:00Z");
        users.save(rudeUser);
        MemberSupport.Result banned = comments.add("Bearer " + rude, recipeId,
                Map.of("content", "encore de la merde"));
        assertEquals("banned", body(banned).get("sanction"));
        assertEquals(401, account.profile("Bearer " + rude).status());
        assertEquals(List.of("warning", "muted", "banned"), mailer.sanctions);

        String severe = approvedUser("severe@example.com");
        MemberSupport.Result severeResult = comments.add("Bearer " + severe, recipeId,
                Map.of("content", "sale arabe, va-t-en"));
        assertEquals("banned", body(severeResult).get("sanction"));
        assertEquals(1, body(severeResult).get("offenseCount"));
    }

    // --- Blocages --------------------------------------------------------------------------------

    @Test
    void blocageFiltreRecettesCommunauteCommentaires() {
        String owner = approvedUser("blocked-owner@example.com");
        String recipeId = createApprovedRecipe(owner);
        String other = approvedUser("blocker@example.com");
        String ownerId = String.valueOf(users.findByEmail("blocked-owner@example.com").get("id"));

        assertEquals(200, account.block("Bearer " + other, ownerId, true).status());
        assertTrue(list(recipes.recipes("Bearer " + other).body()).stream()
                .noneMatch(item -> recipeId.equals(String.valueOf(map(item).get("id")))));
        assertEquals(403, comments.add("Bearer " + other, recipeId,
                Map.of("content", "Merci pour la recette !")).status());
        assertTrue(list(recipes.communityProfiles("Bearer " + other, null, null, null).body())
                .stream().noneMatch(item -> ownerId.equals(String.valueOf(map(item).get("id")))));
        assertEquals(1, list(account.blocks("Bearer " + other).body()).size());

        assertEquals(200, account.block("Bearer " + other, ownerId, false).status());
        assertEquals(0, list(account.blocks("Bearer " + other).body()).size());

        String admin = createUser("admin@example.com", "approved",
                "Profil administrateur privé de Chefs’ Compass, invisible.",
                List.of("Modération"));
        String adminId = String.valueOf(users.findByEmail("admin@example.com").get("id"));
        assertEquals(403, account.block("Bearer " + other, adminId, true).status());
        assertEquals("cannot-block-admin",
                body(account.block("Bearer " + other, adminId, true)).get("error"));
        assertNotNull(admin);
    }

    // --- Suppressions --------------------------------------------------------------------------------

    @Test
    void demandeSuppressionNiveau2RienSupprime() {
        String owner = approvedUser("delete-owner@example.com");
        String recipeId = createApprovedRecipe(owner);
        String other = approvedUser("delete-other@example.com");
        assertEquals(403, recipes.deleteRecipe("Bearer " + other, recipeId, "127.0.0.1").status());

        MemberSupport.Result request = recipes.deleteRecipe(
                "Bearer " + owner, recipeId, "127.0.0.1");
        assertEquals(202, request.status());
        assertEquals(true, body(request).get("deletionRequested"));
        assertTrue(list(recipes.recipes(null).body()).stream()
                .anyMatch(item -> recipeId.equals(String.valueOf(map(item).get("id")))));

        // Sans canal admin : demande annulée, 503 honnête.
        notifier.sent = false;
        MemberSupport.Result refused = recipes.deleteRecipe(
                "Bearer " + owner, recipeId, "127.0.0.1");
        assertEquals(503, refused.status());
        assertEquals("deletion-email-not-sent", body(refused).get("error"));
    }

    @Test
    void suppressionProfilMotifObligatoire() {
        String admin = createUser("admin@example.com", "approved",
                "Profil administrateur privé de Chefs’ Compass, invisible.",
                List.of("Modération"));
        approvedUser("cible@example.com");
        String targetId = String.valueOf(users.findByEmail("cible@example.com").get("id"));
        Map<String, Object> items = Map.of("items",
                List.of(Map.of("type", "user", "id", targetId)));
        MemberSupport.Result noReason = account.deletionRequest(
                "Bearer " + admin, items, "127.0.0.1");
        assertEquals(400, noReason.status());
        assertEquals("deletion-reason-required", body(noReason).get("error"));

        Map<String, Object> withReason = new LinkedHashMap<>(items);
        withReason.put("reason", "Compte de test à retirer");
        assertEquals(202, account.deletionRequest(
                "Bearer " + admin, withReason, "127.0.0.1").status());
        Object history = data.setting("deletion-history");
        assertEquals(1, list(history).size());
        assertEquals("Compte de test à retirer", map(list(history).get(0)).get("reason"));
    }

    @Test
    void suppressionCompteAnonymiseRecettes() {
        String owner = approvedUser("gone@example.com");
        String recipeId = createApprovedRecipe(owner);
        String other = approvedUser("reste@example.com");
        comments.add("Bearer " + other, recipeId,
                Map.of("content", "Merci pour cette recette maison !", "rating", 5));
        recipes.addFavorite("Bearer " + owner, Map.of("recipeId", recipeId));

        assertEquals(400, account.deleteAccount("Bearer " + owner,
                Map.of("password", "motdepasse123", "confirmation", "NON",
                        "recipes", "anonymize"), "127.0.0.1").status());
        assertEquals(401, account.deleteAccount("Bearer " + owner,
                Map.of("password", "mauvais", "confirmation", "SUPPRIMER",
                        "recipes", "anonymize"), "127.0.0.1").status());

        MemberSupport.Result deleted = account.deleteAccount("Bearer " + owner,
                Map.of("password", "motdepasse123", "confirmation", "SUPPRIMER",
                        "recipes", "anonymize", "lang", "fr"), "127.0.0.1");
        assertEquals(200, deleted.status());
        assertEquals(true, body(deleted).get("accountDeleted"));
        assertEquals(1, map(body(deleted).get("deleted")).get("anonymizedRecipes"));
        assertEquals(null, users.findByEmail("gone@example.com"));
        Map<String, Object> recipe = list(recipes.recipes(null).body()).stream()
                .map(this::map)
                .filter(item -> recipeId.equals(String.valueOf(item.get("id"))))
                .findFirst().orElseThrow();
        assertEquals("Former member", recipe.get("author"));
        assertEquals(null, recipe.get("ownerId"));
        assertEquals(1, mailer.accountDeleted);
    }

    @Test
    void changementMotDePasseCooldown() {
        String token = approvedUser("password@example.com");
        AuthService.Result first = auth.requestPasswordChange(
                "Bearer " + token, Map.of("lang", "fr"), "127.0.0.1");
        assertEquals(200, first.status());
        assertNotNull(mailer.lastResetToken);
        AuthService.Result second = auth.requestPasswordChange(
                "Bearer " + token, Map.of("lang", "fr"), "127.0.0.1");
        assertEquals(429, second.status());
        assertEquals("password-change-email-cooldown", second.body().get("error"));
    }

    // --- Helpers -----------------------------------------------------------------------------------------

    private String approvedUser(String email) {
        return createUser(email, "approved",
                "Une bio assez longue pour être visible dans la communauté.",
                List.of("Cuisine maison"));
    }

    private String createUser(String email, String status, String bio, List<String> specialties) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", "id-" + email);
        user.put("email", email);
        user.put("firstName", "Test");
        user.put("lastName", "Chef");
        user.put("role", "admin@example.com".equals(email) ? "admin" : "user");
        user.put("moderationStatus", status);
        user.put("verified", true);
        user.put("emailVerificationRequired", false);
        user.put("bio", bio);
        user.put("specialties", specialties);
        user.put("lang", "fr");
        user.put("passwordHash", passwords.encode("motdepasse123"));
        users.save(user);
        return login(email);
    }

    private String login(String email) {
        AuthService.Result result = auth.login(
                Map.of("email", email, "password", "motdepasse123"), "127.0.0.1", "test");
        assertEquals(200, result.status(), String.valueOf(result.body()));
        return String.valueOf(result.body().get("token"));
    }

    private Map<String, Object> validRecipe() {
        Map<String, Object> recipe = new LinkedHashMap<>();
        recipe.put("recipe_name", "Arepas maison");
        recipe.put("recipeName", "Arepas maison");
        recipe.put("recipeSlug", "Arepas maison");
        recipe.put("recipe_type", "MainDishes");
        recipe.put("country_of_origin", "Venezuela");
        recipe.put("prep_time", 15);
        recipe.put("cook_time", 20);
        recipe.put("servings", 4);
        recipe.put("description", "Des arepas dorées et moelleuses, comme à la maison.");
        recipe.put("author", "Test");
        recipe.put("picture", "https://example.com/arepas.jpg");
        recipe.put("ingredients", List.of("Farine de maïs: 200 g", "Eau: 250 ml"));
        recipe.put("steps", List.of("Mélanger la farine et l’eau tiède.",
                "Former les arepas et les cuire à la poêle."));
        return recipe;
    }

    private String createApprovedRecipe(String token) {
        MemberSupport.Result created = recipes.createRecipe("Bearer " + token, validRecipe());
        assertEquals(201, created.status(), String.valueOf(created.body()));
        String recipeId = String.valueOf(body(created).get("id"));
        approveRecipe(recipeId);
        return recipeId;
    }

    private void approveRecipe(String recipeId) {
        for (Map<String, Object> recipe : data.rows("cc_recipes")) {
            if (recipeId.equals(String.valueOf(recipe.get("id")))) {
                recipe.put("moderationStatus", "approved");
                data.save("cc_recipes", recipe);
            }
        }
    }

    private String pngDataUrl(int width, int height) {
        byte[] png = new byte[64];
        byte[] header = { (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a,
                0, 0, 0, 13, 'I', 'H', 'D', 'R' };
        System.arraycopy(header, 0, png, 0, header.length);
        png[16] = (byte) (width >>> 24);
        png[17] = (byte) (width >>> 16);
        png[18] = (byte) (width >>> 8);
        png[19] = (byte) width;
        png[20] = (byte) (height >>> 24);
        png[21] = (byte) (height >>> 16);
        png[22] = (byte) (height >>> 8);
        png[23] = (byte) height;
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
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
