package com.templateproject.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// E-mails via Resend (HTTPS, comme Node : SMTP bloqué sur Render Free).
// Design complet Chefs' Compass FR/EN/ES (EmailDesign) : texte + HTML.
// Sans RESEND_API_KEY : isConfigured() = false et l'inscription est refusée
// honnêtement par AuthService, aucun compte non vérifié utilisable.
@Service
public class ResendAuthMailer implements AuthMailer {

    private final String apiKey;
    private final String mailFrom;
    private final String frontendBaseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public ResendAuthMailer(
            @Value("${app.resend.api-key:}") String apiKey,
            @Value("${app.mail.from:Chefs’ Compass <onboarding@resend.dev>}") String mailFrom,
            @Value("${app.frontend.base-url:https://chef-compass.fr}") String frontendBaseUrl) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.mailFrom = mailFrom;
        this.frontendBaseUrl = frontendBaseUrl.replaceAll("/$", "");
    }

    @Override
    public boolean isConfigured() {
        return !apiKey.isBlank();
    }

    @Override
    public boolean sendVerification(Map<String, Object> user, String rawToken) {
        String lang = lang(user);
        String link = frontendBaseUrl + "/?lang=" + lang
                + "&verify-email-token=" + encode(rawToken);
        return send(user, EmailDesign.build("verify", lang, firstName(user), link,
                frontendBaseUrl, null, null, null, null));
    }

    @Override
    public boolean sendPasswordReset(Map<String, Object> user, String rawToken) {
        String lang = lang(user);
        String link = frontendBaseUrl + "/?lang=" + lang
                + "&reset-password-token=" + encode(rawToken);
        return send(user, EmailDesign.build("reset", lang, firstName(user), link,
                frontendBaseUrl, null, null, null, null));
    }

    @Override
    public boolean sendWelcome(Map<String, Object> user) {
        String lang = lang(user);
        return send(user, EmailDesign.build("welcome", lang, firstName(user),
                frontendBaseUrl + "/mon-profil?lang=" + lang,
                frontendBaseUrl, null, null, null, null));
    }

    @Override
    public boolean sendPasswordChanged(Map<String, Object> user) {
        String lang = lang(user);
        return send(user, EmailDesign.build("passwordChanged", lang, firstName(user),
                frontendBaseUrl + "/?lang=" + lang,
                frontendBaseUrl, null, null, null, null));
    }

    @Override
    public boolean sendAccountDeleted(String email, String lang) {
        String safeLang = EmailDesign.normalizeLang(lang);
        return sendTo(email, EmailDesign.build("deleted", safeLang, "",
                frontendBaseUrl + "/?lang=" + safeLang,
                frontendBaseUrl, null, null, null, null));
    }

    // Sanction commentaire : modèles par défaut (mêmes textes que Node),
    // rendus dans le design complet.
    @Override
    public boolean sendCommentSanction(Map<String, Object> user, String sanction,
                                       String untilIso) {
        String lang = lang(user);
        String kind = switch (sanction == null ? "" : sanction) {
            case "banned" -> "banned";
            case "muted" -> "commentMuted";
            default -> "commentWarning";
        };
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("lien", frontendBaseUrl + "/?lang=" + lang);
        vars.put("date_fin", formatDate(untilIso, lang));
        vars.put("duree", switch (lang) {
            case "en" -> "for 7 days";
            case "es" -> "durante 7 días";
            default -> "pour 7 jours";
        });
        vars.put("motif", switch (lang) {
            case "en" -> "Rude or inappropriate language in a comment";
            case "es" -> "Lenguaje grosero o inapropiado en un comentario";
            default -> "Langage grossier ou inapproprié dans un commentaire";
        });
        return sendTemplate(user, kind, defaultTemplate(kind, lang), vars);
    }

    // Retour après suspension : modèle unbanned par défaut.
    @Override
    public boolean sendBanReturn(Map<String, Object> user) {
        String lang = lang(user);
        return sendTemplate(user, "unbanned", defaultTemplate("unbanned", lang),
                Map.of("lien", frontendBaseUrl + "/?lang=" + lang));
    }

    // Nouvel appareil : détails déjà décrits par AuthService/DeviceService.
    // Ville/pays seulement si connus, jamais d'IP dans l'e-mail.
    @Override
    public boolean sendNewDevice(Map<String, Object> user, Map<String, Object> details) {
        String lang = lang(user);
        Map<String, String> labels = EmailDesign.newDeviceLabels(lang);
        Map<String, Object> info = details == null ? Map.of() : details;
        List<String[]> rows = new ArrayList<>();
        String device = text(info.get("deviceLabel"));
        if (!device.isBlank()) {
            rows.add(new String[]{labels.get("device"), device});
        }
        String browser = text(info.get("browser"));
        if (!browser.isBlank() && !"Browser".equals(browser)) {
            rows.add(new String[]{labels.get("browser"), browser});
        }
        String location = text(info.get("locationLabel"));
        if (!location.isBlank()) {
            rows.add(new String[]{labels.get("location"), location});
        }
        rows.add(new String[]{labels.get("dateTime"), formatDateTime(
                info.get("at") instanceof Number number ? number.longValue()
                        : System.currentTimeMillis(), lang)});
        String security = frontendBaseUrl + "/mon-profil?lang=" + lang
                + "&security=connected-devices#connection-settings-title";
        List<String[]> extra = List.of(
                new String[]{labels.get("changePassword"),
                        frontendBaseUrl + "/?lang=" + lang + "&forgot-password=1"},
                new String[]{labels.get("revokeSessions"), security});
        return send(user, EmailDesign.build("newDevice", lang, firstName(user),
                security, frontendBaseUrl, null, null, rows, extra));
    }

    // Modèle éditable Admin : texte brut rempli, rendu échappé en design.
    @Override
    public boolean sendTemplate(Map<String, Object> user, String kind,
                                Map<String, Object> template, Map<String, Object> vars) {
        if (user == null || template == null) {
            return false;
        }
        Map<String, Object> values = new LinkedHashMap<>(vars == null ? Map.of() : vars);
        values.putIfAbsent("prenom", firstName(user));
        values.putIfAbsent("lien", frontendBaseUrl + "/?lang=" + lang(user));
        EmailDesign.Email email = EmailDesign.build(kind, lang(user), firstName(user),
                text(values.get("lien")), frontendBaseUrl, template, values, null, null);
        return !email.subject().isBlank() && send(user, email);
    }

    // Modèles par défaut livrés avec le projet (mêmes que Node/Admin).
    @SuppressWarnings("unchecked")
    private Map<String, Object> defaultTemplate(String kind, String lang) {
        try (InputStream in = getClass().getResourceAsStream("/data/email-templates.json")) {
            Map<String, Object> root = mapper.readValue(in, new TypeReference<>() {
            });
            Map<String, Object> defaults = (Map<String, Object>) root.get("defaults");
            Map<String, Object> byLang = (Map<String, Object>) defaults.get(kind);
            Object template = byLang == null ? null : byLang.get(lang);
            return template instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
        } catch (Exception e) {
            return Map.of();
        }
    }

    private boolean send(Map<String, Object> user, EmailDesign.Email email) {
        if (user == null || user.get("email") == null) {
            return false;
        }
        return sendTo(String.valueOf(user.get("email")), email);
    }

    private boolean sendTo(String address, EmailDesign.Email email) {
        if (!isConfigured() || address == null || address.isBlank() || email == null) {
            return false;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("from", mailFrom);
            body.put("to", List.of(address));
            body.put("subject", email.subject());
            body.put("text", email.text());
            body.put("html", email.html());
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (Exception e) {
            return false;
        }
    }

    private String formatDate(String iso, String lang) {
        if (iso == null || iso.isBlank()) {
            return "";
        }
        try {
            return DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'à' HH:mm", locale(lang))
                    .withZone(ZoneId.of("Europe/Paris")).format(Instant.parse(iso));
        } catch (Exception e) {
            return iso;
        }
    }

    private String formatDateTime(long millis, String lang) {
        return DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", locale(lang))
                .withZone(ZoneId.of("Europe/Paris"))
                .format(Instant.ofEpochMilli(millis)) + " (Europe/Paris)";
    }

    private Locale locale(String lang) {
        return switch (lang) {
            case "es" -> Locale.forLanguageTag("es-ES");
            case "en" -> Locale.forLanguageTag("en-GB");
            default -> Locale.forLanguageTag("fr-FR");
        };
    }

    private String firstName(Map<String, Object> user) {
        return user == null ? "" : text(user.get("firstName"));
    }

    private String lang(Map<String, Object> user) {
        return EmailDesign.normalizeLang(user == null ? "fr" : user.get("lang"));
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
