package com.templateproject.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Traduction par provider gratuit configurable, comme Node.
// Sans provider : 501 honnête, jamais de faux succès.
@Service
public class TranslationService {

    public record Result(boolean ok, boolean configured, String error,
                         List<String> translations) {
    }

    private final String url;
    private final String apiKey;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    public TranslationService(
            @Value("${app.translation.url:}") String url,
            @Value("${app.translation.api-key:}") String apiKey) {
        this.url = url == null ? "" : url.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public TranslationService() {
        this("", "");
    }

    public Result translate(List<String> texts, String targetLang, String sourceLang) {
        if (url.isBlank()) {
            return new Result(false, false, "translation-not-configured", List.of());
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("texts", texts);
            payload.put("targetLang", targetLang);
            payload.put("sourceLang", sourceLang == null ? "auto" : sourceLang);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            mapper.writeValueAsString(payload)));
            if (!apiKey.isBlank()) {
                request.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> response = http.send(request.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new Result(false, true, "translation-provider-error", List.of());
            }
            JsonNode data = mapper.readTree(response.body());
            List<String> out;
            if (data != null && data.path("translations").isArray()) {
                out = new java.util.ArrayList<>();
                for (JsonNode item : data.path("translations")) {
                    if (!item.isTextual()) {
                        return invalid();
                    }
                    out.add(item.asText());
                }
            } else if (data != null && data.path("translatedText").isTextual()) {
                out = List.of(data.path("translatedText").asText());
            } else {
                return invalid();
            }
            return out.size() == texts.size()
                    ? new Result(true, true, null, out) : invalid();
        } catch (Exception ignored) {
            return new Result(false, true, "translation-provider-unreachable", List.of());
        }
    }

    private Result invalid() {
        return new Result(false, true, "translation-provider-invalid", List.of());
    }
}
