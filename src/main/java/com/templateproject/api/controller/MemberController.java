package com.templateproject.api.controller;

import com.templateproject.api.service.AccountService;
import com.templateproject.api.service.CcDataStore;
import com.templateproject.api.service.CommentService;
import com.templateproject.api.service.MemberSupport;
import com.templateproject.api.service.RecipeMemberService;
import com.templateproject.api.service.RecipeTranslationService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Endpoints compte et recettes membre compatibles Node (lot 3).
// Le front Angular garde les mêmes chemins et les mêmes réponses JSON.
// L'authentification est vérifiée dans les services pour renvoyer
// exactement les mêmes codes d'erreur que Node.
@RestController
public class MemberController {

    private final AccountService account;
    private final RecipeMemberService recipes;
    private final CommentService comments;
    private final RecipeTranslationService recipeTranslation;

    public MemberController(AccountService account, RecipeMemberService recipes,
                            CommentService comments, RecipeTranslationService recipeTranslation) {
        this.account = account;
        this.recipes = recipes;
        this.comments = comments;
        this.recipeTranslation = recipeTranslation;
    }

    // --- Lecture publique viewer-aware ---------------------------------------------------

    @GetMapping("/recipes")
    public ResponseEntity<Object> recipes(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> recipes.recipes(authorization));
    }

    @GetMapping("/community/profiles")
    public ResponseEntity<Object> communityProfiles(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return respond(() -> recipes.communityProfiles(authorization, q, limit, offset));
    }

    @GetMapping("/recipes/{id}/comments")
    public ResponseEntity<Object> comments(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> comments.list(authorization, id));
    }

    @GetMapping("/recipes/{id}/reviews")
    public ResponseEntity<Object> reviews(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> comments.list(authorization, id));
    }

    // --- Profil -----------------------------------------------------------------------------

    @GetMapping("/profile")
    public ResponseEntity<Object> profile(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> account.profile(authorization));
    }

    @PutMapping("/profile")
    public ResponseEntity<Object> updateProfile(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> account.updateProfile(authorization, body));
    }

    @PostMapping("/profile/pause")
    public ResponseEntity<Object> pause(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> account.pause(authorization));
    }

    @PostMapping("/profile/resume")
    public ResponseEntity<Object> resume(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> account.resume(authorization));
    }

    @PostMapping("/profile/presence")
    public ResponseEntity<Object> setPresence(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> account.setPresence(authorization, body));
    }

    @GetMapping("/profile/blocks")
    public ResponseEntity<Object> blocks(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> account.blocks(authorization));
    }

    @PostMapping("/users/{id}/block")
    public ResponseEntity<Object> block(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> account.block(authorization, id, true));
    }

    @PostMapping("/users/{id}/unblock")
    public ResponseEntity<Object> unblock(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> account.block(authorization, id, false));
    }

    @DeleteMapping("/account")
    public ResponseEntity<Object> deleteAccount(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return respond(() -> account.deleteAccount(authorization, body, ip(request)));
    }

    @DeleteMapping("/profile")
    public ResponseEntity<Object> deleteProfileAccount(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return respond(() -> account.deleteAccount(authorization, body, ip(request)));
    }

    // --- Présence ------------------------------------------------------------------------------

    @PostMapping("/presence/heartbeat")
    public ResponseEntity<Object> heartbeat(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        return respond(() -> account.heartbeat(authorization,
                body == null ? Map.of() : body, headers(request)));
    }

    @PostMapping("/presence/offline")
    public ResponseEntity<Object> offline(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> account.offline(authorization, body == null ? Map.of() : body));
    }

    @GetMapping("/presence")
    public ResponseEntity<Object> presence(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> account.presence(authorization));
    }

    // --- Recettes ---------------------------------------------------------------------------------

    @GetMapping("/recipes/mine")
    public ResponseEntity<Object> myRecipes(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> recipes.myRecipes(authorization));
    }

    @PostMapping("/recipes")
    public ResponseEntity<Object> createRecipe(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> recipes.createRecipe(authorization, body));
    }

    @PutMapping("/recipes/{id}")
    public ResponseEntity<Object> updateRecipe(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> recipes.updateRecipe(authorization, id, body));
    }

    @DeleteMapping("/recipes/{id}")
    public ResponseEntity<Object> deleteRecipe(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, HttpServletRequest request) {
        return respond(() -> recipes.deleteRecipe(authorization, id, ip(request)));
    }

    @PostMapping("/moderation/image")
    public ResponseEntity<Object> moderationImage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> recipes.moderationImage(authorization, body));
    }

    // --- Favoris --------------------------------------------------------------------------------------

    @GetMapping("/favorites")
    public ResponseEntity<Object> favorites(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> recipes.favorites(authorization));
    }

    @PostMapping("/favorites")
    public ResponseEntity<Object> addFavorite(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> recipes.addFavorite(authorization, body));
    }

    @DeleteMapping("/favorites/{id}")
    public ResponseEntity<Object> removeFavorite(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> recipes.removeFavorite(authorization, id));
    }

    // --- Commentaires et avis ------------------------------------------------------------------------------

    @PostMapping("/recipes/{id}/comments")
    public ResponseEntity<Object> addComment(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> comments.add(authorization, id, body));
    }

    @PostMapping("/recipes/{id}/reviews")
    public ResponseEntity<Object> addReview(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> comments.add(authorization, id, body));
    }

    @PostMapping("/comments/{id}/report")
    public ResponseEntity<Object> reportComment(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> comments.report(authorization, id, body == null ? Map.of() : body));
    }

    @PostMapping("/reviews/{id}/report")
    public ResponseEntity<Object> reportReview(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> comments.report(authorization, id, body == null ? Map.of() : body));
    }

    @DeleteMapping("/comments/{id}")
    public ResponseEntity<Object> deleteComment(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, HttpServletRequest request) {
        return respond(() -> comments.delete(authorization, id, ip(request)));
    }

    @DeleteMapping("/reviews/{id}")
    public ResponseEntity<Object> deleteReview(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, HttpServletRequest request) {
        return respond(() -> comments.delete(authorization, id, ip(request)));
    }

    // --- Traduction de recette (cache séparé, original jamais écrasé) ----------------

    @PostMapping("/recipes/{id}/translate")
    public ResponseEntity<Object> translateRecipe(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        RecipeTranslationService.Result result =
                recipeTranslation.translate(id, body == null ? Map.of() : body, false);
        return ResponseEntity.status(result.status()).body(result.body());
    }

    @PostMapping("/recipes/{id}/translate/report")
    public ResponseEntity<Object> reportRecipeTranslation(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        RecipeTranslationService.Result result =
                recipeTranslation.translate(id, body == null ? Map.of() : body, true);
        return ResponseEntity.status(result.status()).body(result.body());
    }

    // --- Demande de suppression niveau 2 ------------------------------------------------------------------------

    @PostMapping("/deletions/request")
    public ResponseEntity<Object> deletionRequest(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return respond(() -> account.deletionRequest(authorization, body, ip(request)));
    }

    private interface Call {
        MemberSupport.Result run();
    }

    private ResponseEntity<Object> respond(Call call) {
        try {
            MemberSupport.Result result = call.run();
            return ResponseEntity.status(result.status()).body(result.body());
        } catch (CcDataStore.PersistenceException e) {
            return ResponseEntity.status(503).body(Map.of("error", "persistence-failed"));
        }
    }

    private Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        Collections.list(request.getHeaderNames()).forEach(name ->
                headers.put(name.toLowerCase(), request.getHeader(name)));
        headers.put("remote-addr", request.getRemoteAddr());
        return headers;
    }

    private String ip(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
