package com.templateproject.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Appareils connectés (lot 4) : même lecture que Node.
// Type, système, navigateur, marque et modèle viennent du user-agent
// et des Client Hints. Xiaomi seulement sur preuve explicite.
// Lieu approximatif seulement si l'hébergeur le fournit, ou par le
// service gratuit configuré. Aucune IP stockée ni affichée.
@Service
public class DeviceService {

    private static final long PRESENCE_TTL_MS = 60_000;
    private final String ipGeoUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<String, CachedLocation> geoCache = new ConcurrentHashMap<>();

    private record CachedLocation(long at, Map<String, Object> location) {
    }

    @Autowired
    public DeviceService(@Value("${app.ip-geo.url:https://ipwho.is/{ip}}") String ipGeoUrl) {
        this.ipGeoUrl = ipGeoUrl == null ? "off" : ipGeoUrl.trim();
    }

    public DeviceService() {
        this("off");
    }

    // --- Description d'un appareil -------------------------------------------------

    public Map<String, Object> describe(Object userAgent, Object rawHints) {
        String ua = text(userAgent);
        Map<String, Object> hints = cleanHints(rawHints);
        String browser = contains(ua, "MiuiBrowser|XiaoMi") ? "Mi Browser"
                : contains(ua, "Edg/") ? "Edge"
                : contains(ua, "OPR/|Opera") ? "Opera"
                : contains(ua, "SamsungBrowser") ? "Samsung Internet"
                : contains(ua, "Firefox/") ? "Firefox"
                : contains(ua, "CriOS|Chrome/") ? "Chrome"
                : contains(ua, "Safari/") ? "Safari" : "Browser";
        String platform = text(hints.get("platform"));
        String os = ua.contains("Android") || platform.equalsIgnoreCase("Android") ? "Android"
                : contains(ua, "iPhone|iPad|iPod") || platform.equalsIgnoreCase("iOS") ? "iOS"
                : ua.contains("Windows") || platform.equalsIgnoreCase("Windows") ? "Windows"
                : contains(ua, "Macintosh|Mac OS") || platform.equalsIgnoreCase("macOS") ? "macOS"
                : ua.contains("CrOS") || contains(platform, "Chrome ?OS") ? "ChromeOS"
                : ua.contains("Linux") || platform.equalsIgnoreCase("Linux") ? "Linux" : "";

        List<String> segments = new ArrayList<>();
        Matcher matcher = Pattern.compile("\\(([^)]*)\\)").matcher(ua);
        if (matcher.find()) {
            for (String part : matcher.group(1).split(";")) {
                String clean = cleanHint(part.replaceAll("(?i)\\s+Build/.*$", ""));
                if (!clean.isBlank()) {
                    segments.add(clean);
                }
            }
        }
        int androidIndex = -1;
        for (int i = 0; i < segments.size(); i++) {
            if (contains(segments.get(i), "^Android\\b")) {
                androidIndex = i;
                break;
            }
        }
        List<String> candidates = androidIndex >= 0
                ? segments.subList(androidIndex + 1, segments.size()) : List.of();
        String androidModel = candidates.stream()
                .filter(DeviceService::explicitXiaomiModel).findFirst()
                .orElseGet(() -> candidates.stream()
                        .filter(value -> !value.matches("(?i)[a-z]{2}(-[a-z]{2})?"))
                        .findFirst().orElse(""));
        String hintModel = text(hints.get("model"));
        String explicitModel = explicitXiaomiModel(androidModel) ? androidModel
                : explicitXiaomiModel(hintModel) ? hintModel : "";
        String model = !explicitModel.isBlank() ? explicitModel
                : !hintModel.isBlank() ? hintModel
                : androidModel.equalsIgnoreCase("K") ? "" : androidModel;
        String brand = !explicitModel.isBlank()
                || contains(ua, "\\b(?:Xiaomi|Redmi|POCO)\\b|MiuiBrowser|XiaoMi")
                ? "Xiaomi" : "";
        boolean tabletHint = contains(text(hints.get("formFactors")), "Tablet")
                || contains(model, "\\b(?:Xiaomi|Redmi|Mi)\\s+Pad\\b");
        String device = contains(ua, "iPad|Tablet") || tabletHint
                || ("Android".equals(os) && Boolean.FALSE.equals(hints.get("mobile")))
                || (ua.contains("Android") && !ua.contains("Mobile")
                        && !Boolean.TRUE.equals(hints.get("mobile"))) ? "tablet"
                : Boolean.TRUE.equals(hints.get("mobile"))
                        || contains(ua, "Mobile|iPhone|iPod")
                        || "Android".equals(os) ? "phone"
                : !ua.isBlank() || !platform.isBlank() ? "computer" : "unknown";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("device", device);
        out.put("os", os);
        out.put("browser", browser);
        out.put("brand", brand);
        out.put("model", model);
        return out;
    }

    private static boolean explicitXiaomiModel(String value) {
        return value != null && contains(value,
                "\\b(?:Xiaomi|Redmi|POCO)\\b|\\bMi\\s+(?:Note|Mix|Pad|Tablet|A\\d|\\d)");
    }

    public Map<String, Object> cleanHints(Object raw) {
        Map<String, Object> hints = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> map)) {
            return hints;
        }
        String model = cleanHint(text(map.get("model")));
        if (!model.isBlank() && !model.equalsIgnoreCase("unknown")) {
            hints.put("model", model);
        }
        String platform = cleanHint(text(map.get("platform")));
        if (!platform.isBlank() && !platform.equalsIgnoreCase("unknown")) {
            hints.put("platform", platform);
        }
        Object mobile = map.get("mobile");
        if (Boolean.TRUE.equals(mobile) || "1".equals(text(mobile))
                || "?1".equals(text(mobile))) {
            hints.put("mobile", true);
        } else if (Boolean.FALSE.equals(mobile) || "0".equals(text(mobile))
                || "?0".equals(text(mobile))) {
            hints.put("mobile", false);
        }
        Object formFactors = map.get("formFactors");
        String factors = formFactors instanceof List<?> list
                ? cleanHint(String.join(" ", list.stream().map(String::valueOf).toList()))
                : cleanHint(text(formFactors));
        if (!factors.isBlank()) {
            hints.put("formFactors", factors);
        }
        return hints;
    }

    public Map<String, Object> clientHints(Map<String, String> headers, Object supplied) {
        Map<String, Object> fromHeaders = new LinkedHashMap<>();
        fromHeaders.put("model", header(headers, "sec-ch-ua-model"));
        fromHeaders.put("platform", header(headers, "sec-ch-ua-platform"));
        fromHeaders.put("mobile", header(headers, "sec-ch-ua-mobile"));
        fromHeaders.put("formFactors", header(headers, "sec-ch-ua-form-factors"));
        Map<String, Object> hints = cleanHints(fromHeaders);
        hints.putAll(cleanHints(supplied));
        return hints;
    }

    // Un user-agent générique n'efface pas un appareil déjà reconnu.
    public boolean updateSession(Map<String, Object> session,
                                 Map<String, String> headers, Object suppliedHints) {
        String ua = cut(text(header(headers, "user-agent")).trim(), 300);
        Map<String, Object> hints = clientHints(headers, suppliedHints);
        Map<String, Object> incoming = describe(ua, Map.of());
        Map<String, Object> existing = describe(session.get("userAgent"),
                session.get("deviceHints"));
        boolean genericIncoming = ua.isBlank()
                || ("Browser".equals(incoming.get("browser"))
                        && text(incoming.get("os")).isBlank());
        boolean recognizedExisting = !"Browser".equals(existing.get("browser"))
                || !text(existing.get("os")).isBlank();
        boolean changed = false;
        if (!ua.isBlank() && !ua.equals(text(session.get("userAgent")))
                && !(genericIncoming && recognizedExisting)) {
            session.put("userAgent", ua);
            session.put("deviceHints", hints);
            changed = true;
        } else if (!hints.isEmpty()) {
            Map<String, Object> merged = cleanHints(session.get("deviceHints"));
            merged.putAll(hints);
            if (!merged.equals(cleanHints(session.get("deviceHints")))) {
                session.put("deviceHints", merged);
                changed = true;
            }
        }
        Map<String, Object> location = approxLocation(headers);
        if (location != null && !location.equals(session.get("location"))) {
            session.put("location", location);
            changed = true;
        }
        return changed;
    }

    // --- Sessions publiques regroupées ----------------------------------------------

    public boolean ensureIds(List<Map<String, Object>> sessions, java.util.function.Supplier<String> ids) {
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (Map<String, Object> session : sessions) {
            if (session.get("id") == null || text(session.get("id")).isBlank()) {
                session.put("id", ids.get());
                changed = true;
            }
            if (!(session.get("createdAt") instanceof Number)) {
                session.put("createdAt", now);
                changed = true;
            }
            if (!(session.get("lastSeenAt") instanceof Number)) {
                session.put("lastSeenAt", session.get("createdAt"));
                changed = true;
            }
        }
        return changed;
    }

    public boolean isActive(Map<String, Object> session, long now) {
        long lastSeen = number(session.get("lastSeenAt"));
        long offlineAt = number(session.get("presenceOfflineAt"));
        return now - lastSeen < PRESENCE_TTL_MS && lastSeen > offlineAt;
    }

    public Map<String, Object> publicSession(Map<String, Object> session,
                                             boolean current, long now) {
        Map<String, Object> described = describe(session.get("userAgent"),
                session.get("deviceHints"));
        Map<?, ?> location = session.get("location") instanceof Map<?, ?> map ? map : Map.of();
        boolean active = isActive(session, now);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", session.get("id"));
        out.put("device", described.get("device"));
        out.put("os", described.get("os"));
        out.put("browser", described.get("browser"));
        out.put("brand", described.get("brand"));
        out.put("model", described.get("model"));
        out.put("city", text(location.get("city")));
        out.put("country", text(location.get("country")));
        out.put("latitude", coordinate(location.get("latitude")));
        out.put("longitude", coordinate(location.get("longitude")));
        out.put("createdAt", iso(number(session.get("createdAt"))));
        out.put("lastSeenAt", iso(number(session.get("lastSeenAt"))));
        out.put("current", current);
        out.put("active", active);
        out.put("online", active);
        return out;
    }

    public String groupKey(Map<String, Object> session) {
        Map<String, Object> described = describe(session.get("userAgent"),
                session.get("deviceHints"));
        if ("unknown".equals(described.get("device"))) {
            return "unknown";
        }
        if (!text(described.get("model")).isBlank()) {
            return String.join("|", text(described.get("device")), text(described.get("os")),
                    text(described.get("brand")),
                    text(described.get("model")).toLowerCase());
        }
        Map<?, ?> location = session.get("location") instanceof Map<?, ?> map ? map : Map.of();
        return String.join("|", text(described.get("device")), text(described.get("os")),
                text(described.get("browser")),
                text(location.get("city")).trim().toLowerCase(),
                text(location.get("country")).trim().toUpperCase());
    }

    public List<Map<String, Object>> grouped(List<Map<String, Object>> sessions,
                                             Map<String, Object> current, long now) {
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> session : sessions) {
            groups.computeIfAbsent(groupKey(session), key -> new ArrayList<>()).add(session);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<Map<String, Object>> entries : groups.values()) {
            List<Map<String, Object>> ranked = new ArrayList<>(entries);
            ranked.sort(Comparator
                    .comparing((Map<String, Object> session) -> session == current)
                    .thenComparing(session -> isActive(session, now))
                    .thenComparing(session -> {
                        Map<String, Object> pub = publicSession(session, false, now);
                        return !text(pub.get("brand")).isBlank()
                                || !text(pub.get("model")).isBlank();
                    })
                    .thenComparingLong(session -> number(session.get("lastSeenAt")))
                    .reversed());
            Map<String, Object> base = publicSession(ranked.get(0),
                    ranked.get(0) == current, now);
            for (Map<String, Object> entry : ranked) {
                Map<String, Object> pub = publicSession(entry, entry == current, now);
                if (!text(pub.get("brand")).isBlank() || !text(pub.get("model")).isBlank()) {
                    base.put("brand", pub.get("brand"));
                    base.put("model", pub.get("model"));
                    break;
                }
            }
            if (text(base.get("city")).isBlank() && text(base.get("country")).isBlank()
                    && base.get("latitude") == null) {
                for (Map<String, Object> entry : ranked) {
                    Map<String, Object> pub = publicSession(entry, entry == current, now);
                    if (!text(pub.get("city")).isBlank()
                            || !text(pub.get("country")).isBlank()
                            || pub.get("latitude") != null) {
                        base.put("city", pub.get("city"));
                        base.put("country", pub.get("country"));
                        base.put("latitude", pub.get("latitude"));
                        base.put("longitude", pub.get("longitude"));
                        break;
                    }
                }
            }
            base.put("current", entries.contains(current));
            boolean active = entries.stream().anyMatch(session -> isActive(session, now));
            base.put("active", active);
            base.put("online", active);
            base.put("lastSeenAt", iso(entries.stream()
                    .mapToLong(session -> number(session.get("lastSeenAt"))).max().orElse(now)));
            base.put("createdAt", iso(entries.stream()
                    .mapToLong(session -> number(session.get("createdAt"))).min().orElse(now)));
            base.put("sessionIds", entries.stream().map(session -> session.get("id")).toList());
            base.put("groupedCount", entries.size());
            base.put("sessionCount", entries.size());
            out.add(base);
        }
        out.sort(Comparator.comparing(
                (Map<String, Object> item) -> text(item.get("lastSeenAt"))).reversed());
        return out;
    }

    // Anciennes sessions inconnues inactives : nettoyées à la lecture.
    public int pruneUnknown(List<Map<String, Object>> sessions,
                            Map<String, Object> current, long now) {
        int before = sessions.size();
        sessions.removeIf(session -> session != current
                && "unknown".equals(describe(session.get("userAgent"),
                        session.get("deviceHints")).get("device"))
                && !isActive(session, now));
        return before - sessions.size();
    }

    // --- Lieu approximatif --------------------------------------------------------------

    public Map<String, Object> approxLocation(Map<String, String> headers) {
        String city = decode(firstHeader(headers,
                "cf-ipcity", "x-vercel-ip-city", "cloudfront-viewer-city", "x-geo-city"));
        String country = decode(firstHeader(headers,
                "cf-ipcountry", "x-vercel-ip-country",
                "cloudfront-viewer-country", "x-geo-country")).toUpperCase();
        if (!country.matches("[A-Z]{2}") || country.equals("XX") || country.equals("T1")) {
            country = "";
        }
        Double latitude = coordinate(firstHeader(headers,
                "cf-iplatitude", "x-vercel-ip-latitude",
                "cloudfront-viewer-latitude", "x-geo-latitude"), -90, 90);
        Double longitude = coordinate(firstHeader(headers,
                "cf-iplongitude", "x-vercel-ip-longitude",
                "cloudfront-viewer-longitude", "x-geo-longitude"), -180, 180);
        boolean hasCoords = latitude != null && longitude != null;
        if (city.isBlank() && country.isBlank() && !hasCoords) {
            return null;
        }
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("city", city);
        location.put("country", country);
        location.put("latitude", hasCoords ? latitude : null);
        location.put("longitude", hasCoords ? longitude : null);
        return location;
    }

    // Secours gratuit sans clé, comme Node. IP jamais stockée ni affichée.
    public boolean enrichLocation(Map<String, Object> user,
                                  Map<String, Object> session,
                                  Map<String, String> headers) {
        Map<String, Object> headerLocation = approxLocation(headers);
        if (headerLocation != null && headerLocation.get("latitude") != null) {
            session.put("location", headerLocation);
            session.put("locationCheckedAt", System.currentTimeMillis());
            return true;
        }
        Map<?, ?> existing = session.get("location") instanceof Map<?, ?> map ? map : Map.of();
        long checkedAt = number(session.get("locationCheckedAt"));
        if (existing.get("latitude") != null
                && System.currentTimeMillis() - checkedAt < 6 * 3_600_000) {
            return false;
        }
        String ip = publicIp(headers);
        if (ip.isBlank() || ipGeoUrl.equalsIgnoreCase("off")) {
            if (headerLocation != null) {
                session.put("location", headerLocation);
                return true;
            }
            return false;
        }
        if (System.currentTimeMillis() - checkedAt < 3_600_000 && checkedAt > 0) {
            return false;
        }
        session.put("locationCheckedAt", System.currentTimeMillis());
        Map<String, Object> location = geoLocation(ip);
        if (location == null) {
            if (headerLocation != null) {
                session.put("location", headerLocation);
                return true;
            }
            return false;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (headerLocation != null) {
            merged.putAll(headerLocation);
        }
        merged.putAll(location);
        if (text(merged.get("city")).isBlank() && headerLocation != null) {
            merged.put("city", headerLocation.get("city"));
        }
        if (text(merged.get("country")).isBlank() && headerLocation != null) {
            merged.put("country", headerLocation.get("country"));
        }
        session.put("location", merged);
        shareLocation(user, session, merged);
        return true;
    }

    private void shareLocation(Map<String, Object> user, Map<String, Object> session,
                               Map<String, Object> location) {
        if (!(user.get("sessions") instanceof List<?> sessions)) {
            return;
        }
        Map<String, Object> mine = describe(session.get("userAgent"),
                session.get("deviceHints"));
        for (Object item : sessions) {
            if (!(item instanceof Map<?, ?> raw) || raw == session) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> other = (Map<String, Object>) raw;
            Map<?, ?> otherLocation = other.get("location") instanceof Map<?, ?> map
                    ? map : Map.of();
            if (otherLocation.get("latitude") != null) {
                continue;
            }
            Map<String, Object> described = describe(other.get("userAgent"),
                    other.get("deviceHints"));
            if (described.equals(mine)) {
                other.put("location", new LinkedHashMap<>(location));
            }
        }
    }

    private Map<String, Object> geoLocation(String ip) {
        String key = hash(ip);
        CachedLocation cached = geoCache.get(key);
        if (cached != null
                && System.currentTimeMillis() - cached.at() < 24 * 3_600_000) {
            return cached.location() == null ? null
                    : new LinkedHashMap<>(cached.location());
        }
        try {
            String encoded = URLEncoder.encode(ip, StandardCharsets.UTF_8);
            String url = ipGeoUrl.contains("{ip}")
                    ? ipGeoUrl.replace("{ip}", encoded)
                    : ipGeoUrl.replaceAll("/$", "") + "/" + encoded;
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(2500))
                    .header("Accept", "application/json").GET().build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return null;
            }
            JsonNode data = mapper.readTree(response.body());
            if (data == null || data.path("success").asBoolean(true) == false) {
                return null;
            }
            Double latitude = coordinate(data.path("latitude").asText(null), -90, 90);
            Double longitude = coordinate(data.path("longitude").asText(null), -180, 180);
            String city = cut(data.path("city").asText("").trim(), 80);
            String country = data.path("country_code")
                    .asText(data.path("countryCode").asText("")).trim().toUpperCase();
            if (!country.matches("[A-Z]{2}")) {
                country = "";
            }
            if (city.isBlank() && country.isBlank() && latitude == null) {
                return null;
            }
            Map<String, Object> location = new LinkedHashMap<>();
            location.put("city", city);
            location.put("country", country);
            location.put("latitude", latitude);
            location.put("longitude", longitude);
            if (geoCache.size() > 500) {
                geoCache.clear();
            }
            geoCache.put(key, new CachedLocation(
                    System.currentTimeMillis(), new LinkedHashMap<>(location)));
            return location;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String publicIp(Map<String, String> headers) {
        String raw = firstHeader(headers, "cf-connecting-ip", "x-forwarded-for",
                "x-real-ip", "remote-addr").split(",")[0].trim()
                .replaceFirst("(?i)^::ffff:", "");
        if (raw.isBlank() || raw.equals("::1") || raw.startsWith("127.")
                || raw.startsWith("10.") || raw.startsWith("192.168.")
                || raw.matches("172\\.(1[6-9]|2\\d|3[01])\\..*")
                || raw.startsWith("169.254.") || raw.toLowerCase().startsWith("fe80:")
                || raw.toLowerCase().matches("f[cd].*")) {
            return "";
        }
        return raw.matches("[0-9a-fA-F:.]{3,45}") ? raw : "";
    }

    // --- Petits helpers ---------------------------------------------------------------------

    public static Map<String, String> lowerHeaders(Map<String, String> headers) {
        Map<String, String> out = new LinkedHashMap<>();
        if (headers != null) {
            headers.forEach((key, value) -> {
                if (key != null && value != null) {
                    out.put(key.toLowerCase(), value);
                }
            });
        }
        return out;
    }

    private String firstHeader(Map<String, String> headers, String... names) {
        for (String name : names) {
            String value = header(headers, name);
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private String header(Map<String, String> headers, String name) {
        return headers == null ? "" : text(headers.get(name));
    }

    private String decode(String value) {
        try {
            return cut(java.net.URLDecoder.decode(text(value), StandardCharsets.UTF_8)
                    .trim(), 80);
        } catch (Exception ignored) {
            return cut(text(value).trim(), 80);
        }
    }

    private Double coordinate(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private Double coordinate(String value, double min, double max) {
        try {
            double number = Double.parseDouble(text(value));
            return Double.isFinite(number) && number >= min && number <= max
                    ? Math.round(number * 100) / 100.0 : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String iso(long millis) {
        return Instant.ofEpochMilli(millis <= 0 ? System.currentTimeMillis() : millis)
                .toString();
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String cleanHint(String value) {
        return cut(text(value).trim().replaceAll("^\"|\"$", "")
                .replaceAll("[^\\w .+()/-]", "").trim(), 80);
    }

    private String cut(String value, int max) {
        String clean = text(value);
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean contains(String value, String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE)
                .matcher(value == null ? "" : value).find();
    }
}
