package com.templateproject.api.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

// Recettes membre (lot 3) : lecture viewer-aware, créer/modifier,
// favoris, modération photo. Suppression = demande niveau 2, comme Node.
@Service
public class RecipeMemberService {

    // Champs serveur jamais acceptés depuis le navigateur.
    private static final Set<String> PROTECTED_FIELDS = Set.of(
            "id", "ownerId", "ownerModerationStatus", "ownerProfilePaused",
            "reference", "moderationStatus", "moderationReason",
            "createdAt", "updatedAt", "anonymized");

    private final MemberSupport support;
    private final RecipeValidation validation;
    private final ImageModerationService images;
    private final DeletionRequestService deletions;
    private final AccountService account;

    public RecipeMemberService(MemberSupport support, RecipeValidation validation,
                        ImageModerationService images, DeletionRequestService deletions,
                        AccountService account) {
        this.support = support;
        this.validation = validation;
        this.images = images;
        this.deletions = deletions;
        this.account = account;
    }

    // --- Lecture ---------------------------------------------------------------------

    public MemberSupport.Result recipes(String authorization) {
        Map<String, Object> viewer = support.optionalViewer(authorization);
        boolean admin = support.isAdminViewer(viewer);
        Map<String, Map<String, Object>> byId = support.usersByIdOrEmpty();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> recipe : support.allRecipes()) {
            if (!admin && !support.isRecipePublic(recipe, byId)) {
                continue;
            }
            Map<String, Object> owner = recipe.get("ownerId") == null ? null
                    : byId.get(support.text(recipe.get("ownerId")));
            if (!admin && viewer != null && owner != null
                    && support.eitherBlocked(viewer, owner)) {
                continue;
            }
            out.add(recipeForViewer(recipe, viewer, byId));
        }
        return new MemberSupport.Result(200, out);
    }

    private Map<String, Object> recipeForViewer(Map<String, Object> recipe,
                                                Map<String, Object> viewer,
                                                Map<String, Map<String, Object>> byId) {
        if (!support.isAdminViewer(viewer)) {
            return recipe;
        }
        Map<String, Object> out = new LinkedHashMap<>(recipe);
        Map<String, Object> owner = recipe.get("ownerId") == null ? null
                : byId.get(support.text(recipe.get("ownerId")));
        out.put("ownerModerationStatus", owner == null ? "" : owner.get("moderationStatus"));
        out.put("ownerProfilePaused", owner != null && support.auth.isPaused(owner));
        return out;
    }

    public MemberSupport.Result myRecipes(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        String userId = support.text(check.user().get("id"));
        List<Map<String, Object>> mine = support.allRecipes().stream()
                .filter(recipe -> userId.equals(support.text(recipe.get("ownerId"))))
                .toList();
        return new MemberSupport.Result(200, mine);
    }

    // Communauté viewer-aware : admin voit les profils en attente,
    // les blocages filtrent dans les deux sens, admin toujours invisible.
    public MemberSupport.Result communityProfiles(String authorization, String q,
                                           Integer limit, Integer offset) {
        Map<String, Object> viewer = support.optionalViewer(authorization);
        boolean admin = support.isAdminViewer(viewer);
        List<Map<String, Object>> profiles = new ArrayList<>();
        for (Map<String, Object> user : support.users.allUsersOrEmpty()) {
            if ("admin".equals(user.get("role"))) {
                continue;
            }
            if (!admin && !support.publicData.isProfileVisible(user)) {
                continue;
            }
            if (viewer != null && !admin
                    && !support.text(viewer.get("id")).equals(support.text(user.get("id")))
                    && support.eitherBlocked(viewer, user)) {
                continue;
            }
            Map<String, Object> profile = support.publicData.publicProfile(user);
            profile.put("online", account.isOnline(user));
            profiles.add(profile);
        }
        if (q == null && limit == null && offset == null) {
            return new MemberSupport.Result(200, profiles);
        }
        String query = PublicDataService.fold(q);
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> profile : profiles) {
            String haystack = PublicDataService.fold(profile.get("firstName") + " "
                    + profile.get("lastName") + " " + profile.get("specialties")
                    + " " + profile.get("bio"));
            if (query.isEmpty() || haystack.contains(query)) {
                filtered.add(profile);
            }
        }
        filtered.sort((a, b) -> PublicDataService.fold(a.get("firstName") + " " + a.get("lastName"))
                .compareTo(PublicDataService.fold(b.get("firstName") + " " + b.get("lastName"))));
        int total = filtered.size();
        int safeLimit = Math.min(50, Math.max(1, limit == null ? 20 : limit));
        int safeOffset = Math.max(0, offset == null ? 0 : offset);
        int end = Math.min(total, safeOffset + safeLimit);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profiles", safeOffset >= total ? List.of() : filtered.subList(safeOffset, end));
        body.put("total", total);
        body.put("limit", safeLimit);
        body.put("offset", safeOffset);
        body.put("hasMore", safeOffset + safeLimit < total);
        return new MemberSupport.Result(200, body);
    }

    // --- Créer / modifier -----------------------------------------------------------------

    public synchronized MemberSupport.Result createRecipe(String authorization, Map<String, Object> input) {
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
        RecipeValidation.Result valid = validation.validate(input, false);
        if (!valid.ok()) {
            return invalidRecipe(valid);
        }
        Map<String, Object> recipe = sanitized(input);
        String now = Instant.now().toString();
        recipe.put("id", support.token(12));
        recipe.put("ownerId", user.get("id"));
        recipe.put("author", cut(support.text(input.get("author")).trim(), 30));
        recipe.put("createdAt", now);
        recipe.put("updatedAt", now);

        ModerationOutcome moderation = moderateImage(recipe, imageOf(input));
        if (moderation.error() != null) {
            return moderation.error();
        }
        if (!support.data.save("cc_recipes", recipe)) {
            return support.error(503, "persistence-failed");
        }
        if (!finishModeration(recipe, user, moderation)) {
            support.data.delete("cc_recipes", support.text(recipe.get("id")));
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(201, recipe);
    }

    public synchronized MemberSupport.Result updateRecipe(String authorization, String recipeId,
                                      Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Map<String, Object> user = check.user();
        Map<String, Object> existing = support.recipeById(recipeId);
        if (existing == null) {
            return support.error(404, "not-found");
        }
        boolean owner = support.text(user.get("id"))
                .equals(support.text(existing.get("ownerId")));
        if (!owner && !"admin".equals(user.get("role"))) {
            return support.error(403, "forbidden");
        }
        RecipeValidation.Result valid = validation.validate(input, true);
        if (!valid.ok()) {
            return invalidRecipe(valid);
        }
        Map<String, Object> recipe = new LinkedHashMap<>(existing);
        recipe.putAll(sanitized(input));
        recipe.put("id", existing.get("id"));
        recipe.put("ownerId", existing.get("ownerId"));
        recipe.put("createdAt", existing.get("createdAt"));
        recipe.put("reference", existing.getOrDefault("reference", false));
        recipe.put("moderationStatus", existing.get("moderationStatus"));
        if (existing.containsKey("moderationReason")) {
            recipe.put("moderationReason", existing.get("moderationReason"));
        }
        recipe.put("updatedAt", Instant.now().toString());
        if (input.containsKey("author")) {
            recipe.put("author", cut(support.text(input.get("author")).trim(), 30));
        }

        ModerationOutcome moderation = null;
        String image = imageOf(input);
        if (image != null && !image.isBlank()) {
            moderation = moderateImage(recipe, image);
            if (moderation.error() != null) {
                return moderation.error();
            }
        }
        if (!support.data.save("cc_recipes", recipe)) {
            return support.error(503, "persistence-failed");
        }
        if (moderation != null && !finishModeration(recipe, user, moderation)) {
            support.data.save("cc_recipes", existing);
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(200, recipe);
    }

    public MemberSupport.Result deleteRecipe(String authorization, String recipeId, String ip) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        if (support.rateLimited("deletion-request:" + check.user().get("id") + ":" + ip,
                20, 600_000)) {
            return support.error(429, "rate-limited");
        }
        return deletions.request(check.user(),
                List.of(Map.of("type", "recipe", "id", recipeId)), null);
    }

    private MemberSupport.Result invalidRecipe(RecipeValidation.Result valid) {
        Map<String, Object> body = support.errorBody("invalid-recipe");
        body.put("fields", valid.fields());
        return new MemberSupport.Result(400, body);
    }

    private Map<String, Object> sanitized(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        input.forEach((key, value) -> {
            if (!PROTECTED_FIELDS.contains(key)) {
                out.put(key, value);
            }
        });
        return out;
    }

    private String imageOf(Map<String, Object> input) {
        for (String key : List.of("picture", "imageUrl", "image")) {
            if (input.get(key) != null && !support.text(input.get(key)).isBlank()) {
                return support.text(input.get(key));
            }
        }
        return null;
    }

    // --- Modération photo recette --------------------------------------------------------------

    private record ModerationOutcome(MemberSupport.Result error, String status, String reason) {
    }

    // Décide le statut sans écrire la file : l'appelant sauvegarde d'abord
    // la recette, puis finishModeration crée l'item et prévient l'admin.
    private ModerationOutcome moderateImage(Map<String, Object> recipe, String image) {
        if (image == null || !image.startsWith("data:")) {
            recipe.put("moderationStatus", "pending");
            recipe.put("moderationReason", "image-missing-or-external");
            return new ModerationOutcome(null, "pending", "image-missing-or-external");
        }
        ImageModerationService.Validation validationResult = images.validate(image);
        if (!validationResult.ok()) {
            return new ModerationOutcome(
                    new MemberSupport.Result(400, validationResult.body()), null, null);
        }
        ImageModerationService.Classification classification = images.classify(image);
        recipe.put("moderationStatus", classification.status());
        recipe.put("moderationReason", classification.reason());
        return new ModerationOutcome(null, classification.status(), classification.reason());
    }

    private boolean finishModeration(Map<String, Object> recipe, Map<String, Object> user,
                                     ModerationOutcome moderation) {
        if ("pending".equals(moderation.status())) {
            Map<String, Object> item = support.moderationItem("image",
                    support.text(recipe.get("id")), support.text(recipe.get("ownerId")),
                    moderation.reason());
            if (!support.saveModerationItem(item)) {
                return false;
            }
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", "image-pending");
            event.put("queueId", item.get("id"));
            event.put("recipeId", recipe.get("id"));
            event.put("recipeName", support.firstText(recipe, "name", "title"));
            event.put("ownerId", recipe.get("ownerId"));
            event.put("ownerName", support.displayName(user));
            event.put("reason", moderation.reason());
            event.put("createdAt", item.get("createdAt"));
            support.adminNotifier.notifyAdmin(event);
        } else if (recipe.get("ownerId") != null
                && List.of("approved", "rejected").contains(moderation.status())) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("recipeId", support.text(recipe.get("id")));
            fields.put("recipeName", support.firstText(recipe, "name", "title"));
            support.notify(support.text(recipe.get("ownerId")),
                    "approved".equals(moderation.status()) ? "recipe-approved" : "recipe-rejected",
                    fields);
        }
        return true;
    }

    // Photo seule : validation + classification, file si pending.
    public MemberSupport.Result moderationImage(String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        Object image = input.get("image");
        ImageModerationService.Validation validationResult =
                images.validate(image instanceof String text ? text : null);
        if (!validationResult.ok()) {
            return new MemberSupport.Result(400, validationResult.body());
        }
        ImageModerationService.Classification classification =
                images.classify(String.valueOf(image));
        Map<String, Object> body = new LinkedHashMap<>(classification.body());
        if ("pending".equals(classification.status())) {
            Map<String, Object> item = support.moderationItem("image",
                    input.get("recipeId") == null ? null : support.text(input.get("recipeId")),
                    support.text(check.user().get("id")), classification.reason());
            if (!support.saveModerationItem(item)) {
                return support.error(503, "persistence-failed");
            }
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", "image-pending");
            event.put("queueId", item.get("id"));
            event.put("ownerId", check.user().get("id"));
            event.put("ownerName", support.displayName(check.user()));
            event.put("email", check.user().get("email"));
            event.put("reason", classification.reason());
            event.put("createdAt", item.get("createdAt"));
            support.adminNotifier.notifyAdmin(event);
            body.put("queueId", item.get("id"));
            body.put("image", validationResult.body());
            return new MemberSupport.Result(202, body);
        }
        body.put("image", validationResult.body());
        return new MemberSupport.Result(
                "approved".equals(classification.status()) ? 200 : 422, body);
    }

    // --- Favoris ---------------------------------------------------------------------------------

    public MemberSupport.Result favorites(String authorization) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        return new MemberSupport.Result(200,
                support.data.favorites(support.text(check.user().get("id"))));
    }

    public synchronized MemberSupport.Result addFavorite(String authorization, Map<String, Object> input) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        String recipeId = support.text(input.get("recipeId")).trim();
        if (recipeId.isBlank()) {
            Map<String, Object> body = support.errorBody("invalid-fields");
            body.put("fields", List.of("recipeId"));
            return new MemberSupport.Result(400, body);
        }
        if (support.recipeById(recipeId) == null) {
            return support.error(404, "recipe-not-found");
        }
        String userId = support.text(check.user().get("id"));
        List<String> favorites = new ArrayList<>(support.data.favorites(userId));
        if (!favorites.contains(recipeId)) {
            favorites.add(recipeId);
        }
        if (!support.data.saveFavorites(userId, favorites)) {
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(200, favorites);
    }

    public synchronized MemberSupport.Result removeFavorite(String authorization, String recipeId) {
        MemberSupport.AuthCheck check = support.requireUser(authorization);
        if (!check.ok()) {
            return check.refusal();
        }
        String userId = support.text(check.user().get("id"));
        List<String> favorites = support.data.favorites(userId).stream()
                .filter(id -> !id.equals(recipeId)).toList();
        if (!support.data.saveFavorites(userId, favorites)) {
            return support.error(503, "persistence-failed");
        }
        return new MemberSupport.Result(200, favorites);
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
