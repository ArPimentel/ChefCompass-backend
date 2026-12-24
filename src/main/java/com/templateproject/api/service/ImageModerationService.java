package com.templateproject.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Modération photo — 0 € strict, aucun service payant, aucune clé inventée.
// Validation serveur : type réel (magic bytes), taille, dimensions.
// Reconnaissance IA : provider HTTP configurable par variables d'environnement.
// Sans provider, doute ou erreur : pending (modération manuelle),
// jamais approved par défaut.
@Service
public class ImageModerationService {

    static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    static final int MIN_DIM = 200;
    static final int MAX_DIM = 6000;
    private static final Pattern DATA_URL = Pattern.compile(
            "^data:(image/(?:jpeg|png|webp));base64,([A-Za-z0-9+/=]+)$");

    private final String providerUrl;
    private final String providerKey;
    private final double threshold;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public ImageModerationService(
            @Value("${app.image-moderation.url:}") String providerUrl,
            @Value("${app.image-moderation.api-key:}") String providerKey,
            @Value("${app.image-moderation.threshold:0.7}") double threshold) {
        this.providerUrl = providerUrl == null ? "" : providerUrl.trim();
        this.providerKey = providerKey == null ? "" : providerKey.trim();
        this.threshold = Math.min(0.99, Math.max(0.5, threshold));
    }

    // Constructeur de test : aucun provider, donc pending honnête.
    public ImageModerationService() {
        this("", "", 0.7);
    }

    public record Validation(boolean ok, Map<String, Object> body) {
    }

    public record Classification(String status, String reason, Double score, List<String> labels) {
        Map<String, Object> body() {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", status);
            body.put("reason", reason);
            if (score != null) {
                body.put("score", score);
            }
            if (labels != null && !labels.isEmpty()) {
                body.put("labels", labels);
            }
            return body;
        }
    }

    // Retourne {ok, mime, bytes, width, height} ou {ok:false, error}.
    public Validation validate(String value) {
        Matcher matcher = value == null ? null : DATA_URL.matcher(value);
        if (matcher == null || !matcher.matches()) {
            return invalid("image-type-not-allowed");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(matcher.group(2));
        } catch (IllegalArgumentException e) {
            return invalid("image-type-not-allowed");
        }
        if (bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) {
            Map<String, Object> body = error("image-too-large");
            body.put("maxBytes", MAX_IMAGE_BYTES);
            return new Validation(false, body);
        }
        String real = sniffType(bytes);
        if (real == null || !real.equals(matcher.group(1))) {
            return invalid("image-content-mismatch");
        }
        int[] dim = dimensions(bytes, real);
        if (dim == null) {
            return invalid("image-unreadable");
        }
        if (dim[0] < MIN_DIM || dim[1] < MIN_DIM) {
            Map<String, Object> body = error("image-too-small");
            body.put("minDimension", MIN_DIM);
            body.put("width", dim[0]);
            body.put("height", dim[1]);
            return new Validation(false, body);
        }
        if (dim[0] > MAX_DIM || dim[1] > MAX_DIM) {
            Map<String, Object> body = error("image-dimensions-too-large");
            body.put("maxDimension", MAX_DIM);
            body.put("width", dim[0]);
            body.put("height", dim[1]);
            return new Validation(false, body);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("mime", real);
        body.put("bytes", bytes.length);
        body.put("width", dim[0]);
        body.put("height", dim[1]);
        return new Validation(true, body);
    }

    // Le provider reçoit {image, task:'food-or-not'} et répond
    // {food:boolean, score:0..1, labels?:string[]}.
    public Classification classify(String imageDataUrl) {
        if (providerUrl.isBlank()) {
            return new Classification("pending", "ai-not-configured", null, List.of());
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("image", imageDataUrl);
            payload.put("task", "food-or-not");
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(providerUrl))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload)));
            if (!providerKey.isBlank()) {
                request.header("Authorization", "Bearer " + providerKey);
            }
            HttpResponse<String> response = http.send(request.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new Classification("pending", "ai-provider-error", null, List.of());
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> data = mapper.readValue(response.body(), Map.class);
            Double score = data.get("score") instanceof Number number ? number.doubleValue() : null;
            List<String> labels = new ArrayList<>();
            if (data.get("labels") instanceof List<?> list) {
                list.stream().limit(10)
                        .forEach(label -> labels.add(String.valueOf(label).substring(
                                0, Math.min(60, String.valueOf(label).length()))));
            }
            if (Boolean.TRUE.equals(data.get("food")) && score != null && score >= threshold) {
                return new Classification("approved", "ai-food", score, labels);
            }
            if (Boolean.FALSE.equals(data.get("food")) && score != null && score >= threshold) {
                return new Classification("rejected", "ai-not-food", score, labels);
            }
            return new Classification("pending", "ai-uncertain", score, labels);
        } catch (Exception e) {
            return new Classification("pending", "ai-provider-unreachable", null, List.of());
        }
    }

    private Validation invalid(String code) {
        return new Validation(false, error(code));
    }

    private Map<String, Object> error(String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", code);
        return body;
    }

    private String sniffType(byte[] buf) {
        if (buf.length >= 3 && (buf[0] & 0xff) == 0xff && (buf[1] & 0xff) == 0xd8
                && (buf[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        if (buf.length >= 8 && (buf[0] & 0xff) == 0x89 && buf[1] == 'P' && buf[2] == 'N'
                && buf[3] == 'G' && buf[4] == 0x0d && buf[5] == 0x0a
                && buf[6] == 0x1a && buf[7] == 0x0a) {
            return "image/png";
        }
        if (buf.length >= 12 && "RIFF".equals(ascii(buf, 0, 4))
                && "WEBP".equals(ascii(buf, 8, 4))) {
            return "image/webp";
        }
        return null;
    }

    private int[] dimensions(byte[] buf, String type) {
        try {
            if ("image/png".equals(type) && buf.length >= 24 && "IHDR".equals(ascii(buf, 12, 4))) {
                return new int[] { uint32be(buf, 16), uint32be(buf, 20) };
            }
            if ("image/jpeg".equals(type)) {
                int i = 2;
                while (i + 9 < buf.length) {
                    if ((buf[i] & 0xff) != 0xff) {
                        i++;
                        continue;
                    }
                    int marker = buf[i + 1] & 0xff;
                    if (marker >= 0xc0 && marker <= 0xcf && marker != 0xc4
                            && marker != 0xc8 && marker != 0xcc) {
                        return new int[] { uint16be(buf, i + 7), uint16be(buf, i + 5) };
                    }
                    int len = uint16be(buf, i + 2);
                    if (len < 2) {
                        break;
                    }
                    i += 2 + len;
                }
                return null;
            }
            if ("image/webp".equals(type) && buf.length >= 30) {
                String chunk = ascii(buf, 12, 4);
                if ("VP8X".equals(chunk)) {
                    return new int[] { 1 + uint24le(buf, 24), 1 + uint24le(buf, 27) };
                }
                if ("VP8L".equals(chunk)) {
                    int bits = uint32le(buf, 21);
                    return new int[] { 1 + (bits & 0x3fff), 1 + ((bits >> 14) & 0x3fff) };
                }
                if ("VP8 ".equals(chunk)) {
                    return new int[] { uint16le(buf, 26) & 0x3fff, uint16le(buf, 28) & 0x3fff };
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private String ascii(byte[] buf, int offset, int length) {
        return new String(buf, offset, length, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private int uint16be(byte[] buf, int offset) {
        return ((buf[offset] & 0xff) << 8) | (buf[offset + 1] & 0xff);
    }

    private int uint16le(byte[] buf, int offset) {
        return (buf[offset] & 0xff) | ((buf[offset + 1] & 0xff) << 8);
    }

    private int uint24le(byte[] buf, int offset) {
        return (buf[offset] & 0xff) | ((buf[offset + 1] & 0xff) << 8)
                | ((buf[offset + 2] & 0xff) << 16);
    }

    private int uint32be(byte[] buf, int offset) {
        return ((buf[offset] & 0xff) << 24) | ((buf[offset + 1] & 0xff) << 16)
                | ((buf[offset + 2] & 0xff) << 8) | (buf[offset + 3] & 0xff);
    }

    private int uint32le(byte[] buf, int offset) {
        return (buf[offset] & 0xff) | ((buf[offset + 1] & 0xff) << 8)
                | ((buf[offset + 2] & 0xff) << 16) | ((buf[offset + 3] & 0xff) << 24);
    }
}
