package com.templateproject.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Notification admin honnête : webhook (MODERATION_WEBHOOK_URL) et/ou
// e-mail Resend (RESEND_API_KEY + ADMIN_NOTIFICATION_EMAIL, repli
// ADMIN_EMAIL) si configurés ; sinon journal serveur, sent=false.
// E-mail admin dans le design complet (EmailDesign.buildAdmin),
// français simple, jamais de JSON ni de secret dans l'e-mail.
@Service
public class WebhookResendAdminNotifier implements AdminNotifier {

    private final String webhookUrl;
    private final String resendKey;
    private final String notificationEmail;
    private final String mailFrom;
    private final String frontendBaseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public WebhookResendAdminNotifier(
            @Value("${app.moderation.webhook-url:}") String webhookUrl,
            @Value("${app.resend.api-key:}") String resendKey,
            @Value("${app.admin.notification-email:}") String notificationEmail,
            @Value("${app.admin.email:}") String adminEmail,
            @Value("${app.mail.from:Chefs’ Compass <onboarding@resend.dev>}") String mailFrom,
            @Value("${app.frontend.base-url:https://chef-compass.fr}") String frontendBaseUrl) {
        this.webhookUrl = clean(webhookUrl);
        this.resendKey = clean(resendKey);
        this.notificationEmail = !clean(notificationEmail).isBlank()
                ? clean(notificationEmail).toLowerCase() : clean(adminEmail).toLowerCase();
        this.mailFrom = mailFrom;
        this.frontendBaseUrl = frontendBaseUrl == null ? "https://chef-compass.fr"
                : frontendBaseUrl.replaceAll("/$", "");
    }

    @Override
    public Result notifyAdmin(Map<String, Object> event) {
        List<String> channels = new ArrayList<>();
        if (!webhookUrl.isBlank() && post(webhookUrl, event, null)) {
            channels.add("webhook");
        }
        if (!resendKey.isBlank() && !notificationEmail.isBlank() && sendEmail(event)) {
            channels.add("email");
        }
        if (channels.isEmpty()) {
            System.out.println("[moderation] notification admin (aucun canal configuré, journal seulement): "
                    + event.getOrDefault("type", "event"));
            return new Result(false, "log");
        }
        return new Result(true, String.join("+", channels));
    }

    private boolean sendEmail(Map<String, Object> event) {
        EmailDesign.Email email = EmailDesign.buildAdmin(event, frontendBaseUrl);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", mailFrom);
        body.put("to", List.of(notificationEmail));
        body.put("subject", email.subject());
        body.put("text", email.text());
        body.put("html", email.html());
        return post("https://api.resend.com/emails", body, resendKey);
    }

    private boolean post(String url, Map<String, Object> body, String bearer) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            if (bearer != null && !bearer.isBlank()) {
                request.header("Authorization", "Bearer " + bearer);
            }
            HttpResponse<String> response = http.send(request.build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (Exception e) {
            return false;
        }
    }

    private String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
