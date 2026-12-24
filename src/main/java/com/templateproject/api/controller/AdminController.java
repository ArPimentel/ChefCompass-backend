package com.templateproject.api.controller;

import com.templateproject.api.service.AdminService;
import com.templateproject.api.service.CcDataStore;
import com.templateproject.api.service.MemberSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Endpoints Admin/modération compatibles Node (lot 5).
// Les rôles sont vérifiés dans AdminService pour garder les mêmes erreurs.
@RestController
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/admin/users")
    public ResponseEntity<Object> users(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.users(authorization, token));
    }

    @PostMapping("/admin/users")
    public ResponseEntity<Object> createUser(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.createUser(authorization, token, body));
    }

    @PostMapping("/admin/test-profile")
    public ResponseEntity<Object> testProfile(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.createTestProfile(authorization, token, body));
    }

    @PatchMapping("/admin/users/{id}/role")
    public ResponseEntity<Object> role(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> admin.changeRole(authorization, token, id, body));
    }

    @PostMapping("/admin/users/{id}/ban")
    public ResponseEntity<Object> ban(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> admin.banOrUnban(authorization, token, id, true, safe(body)));
    }

    @PostMapping("/admin/users/{id}/unban")
    public ResponseEntity<Object> unban(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> admin.banOrUnban(authorization, token, id, false, safe(body)));
    }

    @PostMapping("/admin/users/{id}/pause")
    public ResponseEntity<Object> pause(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.pauseOrResume(authorization, token, id, true));
    }

    @PostMapping("/admin/users/{id}/resume")
    public ResponseEntity<Object> resume(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.pauseOrResume(authorization, token, id, false));
    }

    @DeleteMapping("/admin/users/{id}")
    public ResponseEntity<Object> deleteUser(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> admin.deleteUser(authorization, token, id, safe(body)));
    }

    @DeleteMapping("/admin/users/{id}/photo")
    public ResponseEntity<Object> deletePhoto(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.deletePhoto(authorization, token, id));
    }

    @PostMapping("/admin/users/{id}/message")
    public ResponseEntity<Object> message(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> admin.messageUser(authorization, token, id, body));
    }

    @PostMapping("/admin/announcement")
    public ResponseEntity<Object> announcement(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.announcement(authorization, token, body));
    }

    @PostMapping("/admin/blank-email")
    public ResponseEntity<Object> blankEmail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.blankEmail(authorization, token, body));
    }

    @PostMapping("/admin/recipes/{action}")
    public ResponseEntity<Object> recipes(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String action, @RequestBody Map<String, Object> body) {
        return respond(() -> admin.recipesAction(authorization, token, action, body));
    }

    @PatchMapping({"/admin/reviews/{id}", "/admin/comments/{id}"})
    public ResponseEntity<Object> editReview(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> admin.editReview(authorization, token, id, body));
    }

    @GetMapping("/admin/site-content")
    public ResponseEntity<Object> siteContentGet(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.siteContent(authorization, token, "GET", Map.of()));
    }

    @PutMapping("/admin/site-content")
    public ResponseEntity<Object> siteContentPut(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.siteContent(authorization, token, "PUT", body));
    }

    @DeleteMapping("/admin/site-content")
    public ResponseEntity<Object> siteContentDelete(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.siteContent(authorization, token, "DELETE", Map.of()));
    }

    @GetMapping("/admin/email-templates")
    public ResponseEntity<Object> templatesGet(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.emailTemplates(authorization, token, "GET", Map.of()));
    }

    @PutMapping("/admin/email-templates")
    public ResponseEntity<Object> templatesPut(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.emailTemplates(authorization, token, "PUT", body));
    }

    @DeleteMapping("/admin/email-templates")
    public ResponseEntity<Object> templatesDelete(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.emailTemplates(authorization, token, "DELETE", Map.of()));
    }

    @PostMapping("/admin/email-templates/test")
    public ResponseEntity<Object> templatesTest(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        return respond(() -> admin.emailTemplates(authorization, token, "TEST", body));
    }

    @GetMapping("/admin/moderation/queue")
    public ResponseEntity<Object> queue(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.moderationQueue(authorization, token));
    }

    @PostMapping("/admin/moderation/profiles/{id}/approve")
    public ResponseEntity<Object> approveProfile(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.decideProfile(authorization, token, id, true));
    }

    @PostMapping("/admin/moderation/profiles/{id}/reject")
    public ResponseEntity<Object> rejectProfile(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.decideProfile(authorization, token, id, false));
    }

    @PostMapping("/admin/moderation/content/{id}/approve")
    public ResponseEntity<Object> approveContent(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.decideContent(authorization, token, id, true));
    }

    @PostMapping("/admin/moderation/content/{id}/reject")
    public ResponseEntity<Object> rejectContent(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id) {
        return respond(() -> admin.decideContent(authorization, token, id, false));
    }

    @PostMapping("/admin/moderation/images/{id}/approve")
    public ResponseEntity<Object> approveImage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> admin.decideImage(authorization, token, id, true, safe(body)));
    }

    @PostMapping("/admin/moderation/images/{id}/reject")
    public ResponseEntity<Object> rejectImage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> admin.decideImage(authorization, token, id, false, safe(body)));
    }

    @GetMapping("/admin/deletion-history")
    public ResponseEntity<Object> deletionHistory(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.deletionHistory(authorization, token));
    }

    @GetMapping("/deletions/confirm")
    public ResponseEntity<Object> deletionConfirmInfo(
            @RequestParam(required = false) String token) {
        return respond(() -> admin.deletionConfirmInfo(token));
    }

    @PostMapping("/deletions/confirm")
    public ResponseEntity<Object> confirmDeletion(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return respond(() -> admin.confirmDeletion(body, ip(request)));
    }

    @RequestMapping("/admin/**")
    public ResponseEntity<Object> unknown(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return respond(() -> admin.unknown(authorization, token));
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

    private Map<String, Object> safe(Map<String, Object> body) {
        return body == null ? Map.of() : body;
    }

    private String ip(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
