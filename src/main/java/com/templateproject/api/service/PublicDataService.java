package com.templateproject.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// Lecture publique (lot 1) : mêmes réponses JSON que le backend Node.
// On lit les tables cc_* JSONB de Neon sans migrer les données.
// Si la base est absente, on sert les recettes de référence (seed), comme Node.
@Service
public class PublicDataService {

    private final CcDataStore data;
    private final CcUserStore users;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public PublicDataService(CcDataStore data, CcUserStore users) {
        this.data = data;
        this.users = users;
    }

    // Constructeur de test historique : un seul store partagé.
    public PublicDataService(JdbcTemplate jdbc) {
        this.data = new CcDataStore(jdbc);
        this.users = new CcUserStore(this.data);
    }

    public boolean isDatabaseOk() {
        return data.isDatabaseOk();
    }

    // --- Recettes publiques -------------------------------------------------

    public List<Map<String, Object>> publicRecipes() {
        Map<String, Map<String, Object>> users = usersById();
        List<Map<String, Object>> recipes = allRecipes();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> recipe : recipes) {
            if (isRecipePublic(recipe, users)) {
                out.add(recipe);
            }
        }
        return out;
    }

    // Seed + recettes en base (la base écrase le seed, tombstones retirés).
    List<Map<String, Object>> allRecipes() {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> recipe : seedRecipes()) {
            byId.put(String.valueOf(recipe.get("id")), recipe);
        }
        for (String deletedId : deletedSeedIds()) {
            byId.remove(deletedId);
        }
        for (Map<String, Object> recipe : rows("cc_recipes")) {
            byId.put(String.valueOf(recipe.get("id")), recipe);
        }
        return new ArrayList<>(byId.values());
    }

    List<Map<String, Object>> seedRecipes() {
        try (InputStream in = getClass().getResourceAsStream("/data/recipes.json")) {
            List<Map<String, Object>> seed = mapper.readValue(in, new TypeReference<>() {});
            List<Map<String, Object>> out = new ArrayList<>();
            int index = 1;
            for (Map<String, Object> recipe : seed) {
                Map<String, Object> copy = new LinkedHashMap<>(recipe);
                copy.put("id", recipe.getOrDefault("id", String.valueOf(index)));
                copy.put("ownerId", null);
                copy.put("reference", true);
                copy.put("moderationStatus", "approved");
                out.add(copy);
                index++;
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    boolean isRecipePublic(Map<String, Object> recipe, Map<String, Map<String, Object>> users) {
        if (!"approved".equals(recipe.get("moderationStatus"))) {
            return false;
        }
        Object ownerId = recipe.get("ownerId");
        if (ownerId == null) {
            return true;
        }
        Map<String, Object> owner = users.get(String.valueOf(ownerId));
        return owner == null || (!isBanned(owner) && !isPaused(owner));
    }

    // --- Profils communauté ---------------------------------------------------

    public List<Map<String, Object>> visibleProfiles() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> user : users.allUsersOrEmpty()) {
            if (!"admin".equals(user.get("role")) && isProfileVisible(user)) {
                out.add(publicProfile(user));
            }
        }
        return out;
    }

    // Même règle que Node : approuvé + e-mail vérifié + bio >= 30 + spécialité,
    // pas en pause, pas banni.
    public boolean isProfileVisible(Map<String, Object> user) {
        if (user == null || "admin".equals(user.get("role")) || isBanned(user) || isPaused(user)) {
            return false;
        }
        if (!"approved".equals(user.get("moderationStatus")) || !Boolean.TRUE.equals(user.get("verified"))
                || Boolean.TRUE.equals(user.get("emailVerificationRequired"))) {
            return false;
        }
        String bio = user.get("bio") == null ? "" : String.valueOf(user.get("bio")).trim();
        return bio.length() >= 30 && hasSpecialty(user);
    }

    Map<String, Object> publicProfile(Map<String, Object> user) {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.get("id"));
        boolean admin = "admin".equals(user.get("role"));
        profile.put("firstName", admin ? "Chefs’" : user.get("firstName"));
        profile.put("lastName", admin ? "Compass" : user.get("lastName"));
        profile.put("photo", admin ? null : user.get("photo"));
        profile.put("bio", admin ? "" : user.getOrDefault("bio", ""));
        profile.put("specialties", admin ? List.of() : user.getOrDefault("specialties", List.of()));
        profile.put("moderationStatus", user.get("moderationStatus"));
        profile.put("profilePaused", isPaused(user));
        profile.put("online", isOnline(user));
        profile.put("contactable", !"admin".equals(user.get("role")));
        profile.put("isTestProfile", Boolean.TRUE.equals(user.get("isTestProfile")));
        return profile;
    }

    private boolean isOnline(Map<String, Object> user) {
        if ("admin".equals(user.get("role")) || Boolean.TRUE.equals(user.get("hideOnline"))
                || isPaused(user) || isBanned(user)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (user.get("sessions") instanceof List<?> sessions) {
            for (Object item : sessions) {
                if (item instanceof Map<?, ?> session
                        && session.get("expiresAt") instanceof Number expires
                        && session.get("lastSeenAt") instanceof Number lastSeen
                        && expires.longValue() > now
                        && now - lastSeen.longValue() < 60_000) {
                    long offlineAt = session.get("presenceOfflineAt") instanceof Number offline
                            ? offline.longValue() : 0;
                    if (lastSeen.longValue() > offlineAt) {
                        return true;
                    }
                }
            }
            return false;
        }
        Object lastSeen = user.get("lastSeenAt");
        return lastSeen instanceof Number number && now - number.longValue() < 60_000;
    }

    // --- Contenu du site --------------------------------------------------------

    public Map<String, Object> siteContent() {
        Map<String, Object> saved = null;
        List<Map<String, Object>> rows = settingRows();
        if (!rows.isEmpty()) {
            saved = rows.get(0);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("content", mergedContent(saved));
        response.put("customized", saved != null);
        return response;
    }

    Map<String, Object> contentDefaults() {
        return mergedContent(null);
    }

    Map<String, Object> savedSiteContent() {
        List<Map<String, Object>> rows = settingRows();
        return rows.isEmpty() ? null : rows.get(0);
    }

    // Défauts identiques à backend/site-content.js côté Node.
    Map<String, Object> mergedContent(Map<String, Object> saved) {
        Map<String, Object> home = new LinkedHashMap<>();
        home.put("fr", lang("Bienvenue sur Chefs’ Compass", "Les saveurs du monde depuis ta cuisine",
                "Bienvenue sur Chefs’ Compass. Explore les saveurs et l’inspiration du bout des doigts"));
        home.put("en", lang("Welcome to Chefs’ Compass", "Global flavours from your kitchen",
                "Welcome to Chefs’ Compass. Explore flavors and inspiration at your fingertips"));
        home.put("es", lang("Bienvenido a Chefs’ Compass", "Los sabores del mundo desde tu cocina",
                "Bienvenido a Chefs’ Compass. Explora sabores e inspiración al alcance de tu mano"));
        Map<String, Object> maintenanceText = new LinkedHashMap<>();
        maintenanceText.put("fr", "Nous améliorons Chefs’ Compass. Si quelque chose ne fonctionne pas, recharge la page dans quelques minutes.");
        maintenanceText.put("en", "We are improving Chefs’ Compass. If something does not work, please reload in a few minutes.");
        maintenanceText.put("es", "Estamos mejorando Chefs’ Compass. Si algo no funciona, recarga la página en unos minutos.");
        Map<String, Object> maintenance = new LinkedHashMap<>();
        maintenance.put("enabled", false);
        maintenance.put("text", maintenanceText);

        Map<String, Object> content = new LinkedHashMap<>();
        content.put("home", home);
        content.put("maintenance", maintenance);
        content.put("primaryColor", "#f96b11");
        content.put("bannerImage", "");
        if (saved == null) {
            return content;
        }
        // Fusion simple : le contenu enregistré écrase les défauts, clé par clé.
        for (String key : List.of("primaryColor", "bannerImage")) {
            if (saved.get(key) instanceof String value && !value.isBlank()) {
                content.put(key, value);
            }
        }
        if (saved.get("home") instanceof Map<?, ?> savedHome) {
            for (String lang : List.of("fr", "en", "es")) {
                if (savedHome.get(lang) instanceof Map<?, ?> savedLang
                        && home.get(lang) instanceof Map<?, ?> target) {
                    for (String field : List.of("title", "slogan", "subtitle")) {
                        if (savedLang.get(field) instanceof String value) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> targetMap = (Map<String, Object>) target;
                            targetMap.put(field, value);
                        }
                    }
                }
            }
        }
        if (saved.get("maintenance") instanceof Map<?, ?> savedMaintenance) {
            if (savedMaintenance.get("enabled") instanceof Boolean enabled) {
                maintenance.put("enabled", enabled);
            }
            if (savedMaintenance.get("text") instanceof Map<?, ?> savedText) {
                for (String lang : List.of("fr", "en", "es")) {
                    if (savedText.get(lang) instanceof String value) {
                        maintenanceText.put(lang, value);
                    }
                }
            }
        }
        return content;
    }

    private Map<String, Object> lang(String title, String slogan, String subtitle) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("title", title);
        map.put("slogan", slogan);
        map.put("subtitle", subtitle);
        return map;
    }

    // --- Référentiels dérivés des recettes publiques ----------------------------

    public List<String> referenceValues(String field) {
        Set<String> values = new LinkedHashSet<>();
        for (Map<String, Object> recipe : publicRecipes()) {
            Object value = recipe.get(field);
            if (value instanceof List<?> list) {
                list.forEach(item -> values.add(String.valueOf(item)));
            } else if (value != null && !String.valueOf(value).isBlank()) {
                // Ancien format seed : "['vegetarian']" en texte.
                String text = String.valueOf(value).trim();
                if (text.startsWith("[")) {
                    for (String part : text.replaceAll("[\\[\\]']", "").split(",")) {
                        if (!part.isBlank()) {
                            values.add(part.trim());
                        }
                    }
                } else {
                    values.add(text);
                }
            }
        }
        List<String> out = new ArrayList<>(values);
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    // --- Petits helpers ---------------------------------------------------------

    public static String fold(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase().trim();
    }

    Map<String, Map<String, Object>> usersById() {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> user : users.allUsersOrEmpty()) {
            byId.put(String.valueOf(user.get("id")), user);
        }
        return byId;
    }

    private List<String> deletedSeedIds() {
        return new ArrayList<>(data.deletedSeedIds());
    }

    private List<Map<String, Object>> settingRows() {
        try {
            Object saved = data.setting("site-content");
            if (saved instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> content = (Map<String, Object>) map;
                return List.of(content);
            }
            return List.of();
        } catch (CcDataStore.PersistenceException e) {
            return List.of();
        }
    }

    // Lit une table JSONB. Base absente = liste vide, pas d'erreur 500.
    List<Map<String, Object>> rows(String table) {
        return data.rowsOrEmpty(table);
    }

    boolean isPaused(Map<String, Object> user) {
        return user != null && Boolean.TRUE.equals(user.get("profilePaused"));
    }

    boolean isBanned(Map<String, Object> user) {
        if (user == null || !"banned".equals(user.get("moderationStatus"))) {
            return false;
        }
        Object until = user.get("bannedUntil");
        if (until instanceof String text && !text.isBlank()) {
            try {
                return Instant.parse(text).isAfter(Instant.now());
            } catch (Exception ignored) {
                return true;
            }
        }
        return true;
    }

    private boolean hasSpecialty(Map<String, Object> user) {
        if (user.get("specialties") instanceof List<?> list) {
            return list.stream().anyMatch(item -> item != null && !String.valueOf(item).isBlank());
        }
        return false;
    }
}
