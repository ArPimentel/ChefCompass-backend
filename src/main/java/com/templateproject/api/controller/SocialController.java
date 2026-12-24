package com.templateproject.api.controller;

import com.templateproject.api.service.CcDataStore;
import com.templateproject.api.service.MemberSupport;
import com.templateproject.api.service.SocialService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Endpoints social compatibles Node (lot 4) : amis, chat, notifications.
// Session et règles vérifiées dans SocialService, mêmes erreurs que Node.
@RestController
public class SocialController {

    private final SocialService social;

    public SocialController(SocialService social) {
        this.social = social;
    }

    @GetMapping("/conversations")
    public ResponseEntity<Object> conversations(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> social.conversations(authorization));
    }

    @PostMapping("/conversations/requests")
    public ResponseEntity<Object> requestConversation(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> social.requestConversation(authorization, body));
    }

    @PostMapping("/conversations/share-recipe")
    public ResponseEntity<Object> shareRecipe(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> social.shareRecipe(authorization, body));
    }

    @PostMapping("/conversations/{id}/approve")
    public ResponseEntity<Object> approve(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.approveOrReject(authorization, id, true));
    }

    @PostMapping("/conversations/{id}/reject")
    public ResponseEntity<Object> reject(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.approveOrReject(authorization, id, false));
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<Object> cancel(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.cancelConversation(authorization, id));
    }

    @GetMapping("/friends")
    public ResponseEntity<Object> friends(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> social.friends(authorization));
    }

    @DeleteMapping("/friends/{id}")
    public ResponseEntity<Object> deleteFriend(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.deleteFriend(authorization, id));
    }

    @GetMapping("/conversations/{id}/messages")
    public ResponseEntity<Object> messages(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id,
            @RequestParam(required = false) Integer limit) {
        return respond(() -> social.messages(authorization, id, limit));
    }

    @PostMapping("/conversations/{id}/messages")
    public ResponseEntity<Object> sendMessage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.sendMessage(authorization, id, body));
    }

    @PostMapping("/conversations/{id}/read")
    public ResponseEntity<Object> markRead(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.markRead(authorization, id));
    }

    @PostMapping("/conversations/{id}/preferences")
    public ResponseEntity<Object> preferences(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.conversationPreferences(authorization, id, body));
    }

    @PatchMapping("/conversations/{id}/replyable")
    public ResponseEntity<Object> replyable(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.setReplyable(authorization, id, body));
    }

    @PostMapping("/messages/{id}/reaction")
    public ResponseEntity<Object> reaction(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.messageAction(authorization, id, "reaction", body));
    }

    @PostMapping("/messages/{id}/pin")
    public ResponseEntity<Object> pin(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.messageAction(authorization, id, "pin", body));
    }

    @PostMapping("/messages/{id}/hide")
    public ResponseEntity<Object> hide(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> social.messageAction(
                authorization, id, "hide", body == null ? Map.of() : body));
    }

    @PostMapping("/messages/{id}/forward")
    public ResponseEntity<Object> forward(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.messageAction(authorization, id, "forward", body));
    }

    @PostMapping("/messages/{id}/translate")
    public ResponseEntity<Object> translate(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, @RequestBody Map<String, Object> body) {
        return respond(() -> social.messageAction(authorization, id, "translate", body));
    }

    @PostMapping("/messages/{id}/report")
    public ResponseEntity<Object> report(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        return respond(() -> social.reportMessage(
                authorization, id, body == null ? Map.of() : body));
    }

    @DeleteMapping("/messages/{id}")
    public ResponseEntity<Object> deleteMessage(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id, HttpServletRequest request) {
        return respond(() -> social.deleteMessage(authorization, id, ip(request)));
    }

    @GetMapping("/notifications")
    public ResponseEntity<Object> notifications(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> social.notifications(authorization));
    }

    @PostMapping("/notifications/preferences")
    public ResponseEntity<Object> notificationPreferences(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return respond(() -> social.notificationPreferences(authorization, body));
    }

    @PostMapping("/notifications/read-all")
    public ResponseEntity<Object> readAll(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(() -> social.markAllNotificationsRead(authorization));
    }

    @PostMapping("/notifications/{id}/read")
    public ResponseEntity<Object> readOne(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(() -> social.markNotificationRead(authorization, id));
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

    private String ip(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
