package com.templateproject.api.controller;

import com.templateproject.api.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Endpoints auth compatibles Node (lot 2). Le front Angular garde
// les mêmes chemins et les mêmes réponses JSON.
@RestController
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @GetMapping("/auth/config")
    public ResponseEntity<Map<String, Object>> config() {
        return respond(auth.config());
    }

    @PostMapping("/auth/register")
    public ResponseEntity<Map<String, Object>> register(@RequestBody Map<String, Object> body,
                                                         HttpServletRequest request) {
        return respond(auth.register(body, ip(request)));
    }

    @GetMapping("/auth/verify-email")
    public ResponseEntity<Map<String, Object>> verifyEmailGet(
            @RequestParam(required = false) String token, HttpServletRequest request) {
        return respond(auth.verifyEmail(token, headers(request), null));
    }

    @PostMapping("/auth/verify-email")
    public ResponseEntity<Map<String, Object>> verifyEmailPost(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        Object token = body.get("token");
        return respond(auth.verifyEmail(token == null ? null : String.valueOf(token),
                headers(request), body.get("deviceHints")));
    }

    @PostMapping("/auth/resend-verification")
    public ResponseEntity<Map<String, Object>> resend(@RequestBody Map<String, Object> body,
                                                       HttpServletRequest request) {
        return respond(auth.resendVerification(body, ip(request)));
    }

    @PostMapping("/auth/forgot-password")
    public ResponseEntity<Map<String, Object>> forgot(@RequestBody Map<String, Object> body,
                                                       HttpServletRequest request) {
        return respond(auth.forgotPassword(body, ip(request)));
    }

    @PostMapping("/auth/reset-password")
    public ResponseEntity<Map<String, Object>> reset(@RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        return respond(auth.resetPassword(body, ip(request)));
    }

    @PostMapping("/auth/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        return respond(auth.login(body, ip(request), headers(request)));
    }

    @PostMapping("/auth/google")
    public ResponseEntity<Map<String, Object>> google(@RequestBody Map<String, Object> body,
                                                       HttpServletRequest request) {
        return respond(auth.googleLogin(body, ip(request), headers(request)));
    }

    @PostMapping("/auth/request-password-change")
    public ResponseEntity<Map<String, Object>> requestPasswordChange(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        return respond(auth.requestPasswordChange(authorization,
                body == null ? Map.of() : body, ip(request)));
    }

    @GetMapping("/auth/session")
    public ResponseEntity<Map<String, Object>> session(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(auth.session(authorization));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Map<String, Object>> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(auth.logout(authorization));
    }

    @GetMapping("/auth/sessions")
    public ResponseEntity<Map<String, Object>> sessions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest request) {
        return respond(auth.listSessions(authorization, headers(request)));
    }

    @PostMapping("/auth/sessions/revoke-others")
    public ResponseEntity<Map<String, Object>> revokeOtherSessions(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return respond(auth.revokeOtherSessions(authorization));
    }

    @DeleteMapping("/auth/sessions/{id}")
    public ResponseEntity<Map<String, Object>> revokeSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String id) {
        return respond(auth.revokeSession(authorization, id));
    }

    private ResponseEntity<Map<String, Object>> respond(AuthService.Result result) {
        return ResponseEntity.status(result.status()).body(result.body());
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
