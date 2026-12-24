package com.templateproject.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// Accès partagé aux tables cc_* JSONB, même format que Node.
// Base absente ou jamais joignable : mémoire locale, comme Node.
// Base déjà joignable puis en panne : les écritures échouent franchement,
// pour ne jamais répondre « enregistré » sur une donnée qui va disparaître.
@Service
public class CcDataStore {

    private static final Set<String> TABLES = Set.of(
            "cc_users", "cc_recipes", "cc_reviews", "cc_conversations", "cc_messages",
            "cc_moderation_queue", "cc_notifications", "cc_recipe_translations");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Map<String, Map<String, Object>>> memory = new ConcurrentHashMap<>();
    private final Map<String, List<String>> memoryFavorites = new ConcurrentHashMap<>();
    private final Map<String, Object> memorySettings = new ConcurrentHashMap<>();
    private final Set<String> memoryDeletedSeedIds = ConcurrentHashMap.newKeySet();
    private volatile boolean databaseOk = false;
    private volatile boolean databaseEverOk = false;
    private volatile long databaseFailedAt = 0;

    @Autowired
    public CcDataStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Constructeur de test : null = mémoire seulement.
    CcDataStore() {
        this.jdbc = null;
    }

    public boolean isDatabaseOk() {
        return databaseOk;
    }

    public boolean isDatabaseEverOk() {
        return databaseEverOk;
    }

    // --- Lignes JSONB -----------------------------------------------------------

    public List<Map<String, Object>> rows(String table) {
        checkTable(table);
        if (canUseDatabase()) {
            try {
                List<String> jsonRows = jdbc.queryForList(
                        "SELECT data FROM " + table + " ORDER BY created_at", String.class);
                markDatabaseOk();
                List<Map<String, Object>> out = new ArrayList<>();
                Map<String, Map<String, Object>> cache = synchronizedCache();
                for (String json : jsonRows) {
                    Map<String, Object> row = mapper.readValue(json, new TypeReference<>() {});
                    out.add(copy(row));
                    if (row.get("id") != null) {
                        cache.put(String.valueOf(row.get("id")), copy(row));
                    }
                }
                memory.put(table, cache);
                return out;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    // Lecture membre pendant une panne base : mieux vaut un 503
                    // honnête qu'un état périmé présenté comme actuel.
                    throw new PersistenceException(table);
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            throw new PersistenceException(table);
        }
        return memoryRows(table);
    }

    // Lecture publique tolérante : seed/profils restent servis si la base tombe.
    public List<Map<String, Object>> rowsOrEmpty(String table) {
        try {
            return rows(table);
        } catch (PersistenceException e) {
            return memoryRows(table);
        }
    }

    public boolean save(String table, Map<String, Object> row) {
        checkTable(table);
        String id = String.valueOf(row.get("id"));
        if (canUseDatabase()) {
            try {
                jdbc.update(saveSql(table), saveParams(table, row));
                markDatabaseOk();
                memory.computeIfAbsent(table, key -> synchronizedCache())
                        .put(id, copy(row));
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        memory.computeIfAbsent(table, key -> synchronizedCache()).put(id, copy(row));
        return true;
    }

    public boolean delete(String table, String id) {
        checkTable(table);
        if (canUseDatabase()) {
            try {
                jdbc.update("DELETE FROM " + table + " WHERE id = ?", id);
                markDatabaseOk();
                Map<String, Map<String, Object>> cache = memory.get(table);
                if (cache != null) {
                    cache.remove(id);
                }
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        Map<String, Map<String, Object>> cache = memory.get(table);
        if (cache != null) {
            cache.remove(id);
        }
        return true;
    }

    // --- Favoris ------------------------------------------------------------------

    public List<String> favorites(String userId) {
        if (canUseDatabase()) {
            try {
                List<String> ids = jdbc.queryForList(
                        "SELECT recipe_id FROM cc_favorites WHERE user_id = ? ORDER BY created_at",
                        String.class, userId);
                markDatabaseOk();
                memoryFavorites.put(userId, new ArrayList<>(ids));
                return new ArrayList<>(ids);
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    throw new PersistenceException("cc_favorites");
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            throw new PersistenceException("cc_favorites");
        }
        return new ArrayList<>(memoryFavorites.getOrDefault(userId, List.of()));
    }

    public boolean saveFavorites(String userId, List<String> recipeIds) {
        List<String> clean = new ArrayList<>(new LinkedHashSet<>(recipeIds));
        if (canUseDatabase()) {
            try {
                // Remplacement complet en une transaction : jamais de liste à moitié écrite.
                jdbc.execute((Connection connection) -> {
                    boolean autoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                    try {
                        try (PreparedStatement delete = connection.prepareStatement(
                                "DELETE FROM cc_favorites WHERE user_id = ?")) {
                            delete.setString(1, userId);
                            delete.executeUpdate();
                        }
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO cc_favorites (user_id, recipe_id) VALUES (?, ?) "
                                        + "ON CONFLICT DO NOTHING")) {
                            for (String recipeId : clean) {
                                insert.setString(1, userId);
                                insert.setString(2, recipeId);
                                insert.executeUpdate();
                            }
                        }
                        connection.commit();
                        return null;
                    } catch (Exception e) {
                        connection.rollback();
                        throw e;
                    } finally {
                        connection.setAutoCommit(autoCommit);
                    }
                });
                markDatabaseOk();
                memoryFavorites.put(userId, new ArrayList<>(clean));
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        memoryFavorites.put(userId, new ArrayList<>(clean));
        return true;
    }

    // --- Réglages cc_settings -------------------------------------------------------

    @SuppressWarnings("unchecked")
    public <T> T setting(String key) {
        if (canUseDatabase()) {
            try {
                List<String> rows = jdbc.queryForList(
                        "SELECT data FROM cc_settings WHERE key = ?", String.class, key);
                markDatabaseOk();
                if (rows.isEmpty()) {
                    memorySettings.remove(key);
                    return null;
                }
                Object value = mapper.readValue(rows.get(0), Object.class);
                memorySettings.put(key, copyValue(value));
                return (T) copyValue(value);
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    throw new PersistenceException("cc_settings");
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            throw new PersistenceException("cc_settings");
        }
        return (T) copyValue(memorySettings.get(key));
    }

    public boolean saveSetting(String key, Object value) {
        if (canUseDatabase()) {
            try {
                jdbc.update("INSERT INTO cc_settings (key, data, updated_at) VALUES (?, ?::jsonb, now()) "
                                + "ON CONFLICT (key) DO UPDATE SET data = EXCLUDED.data, updated_at = now()",
                        key, mapper.writeValueAsString(value));
                markDatabaseOk();
                memorySettings.put(key, copyValue(value));
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        memorySettings.put(key, copyValue(value));
        return true;
    }

    public boolean deleteSetting(String key) {
        if (canUseDatabase()) {
            try {
                jdbc.update("DELETE FROM cc_settings WHERE key = ?", key);
                markDatabaseOk();
                memorySettings.remove(key);
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        memorySettings.remove(key);
        return true;
    }

    // Recettes Admin en lot : une transaction, aucun changement partiel.
    public boolean saveRecipes(List<Map<String, Object>> recipes) {
        if (recipes == null || recipes.isEmpty()) {
            return true;
        }
        if (canUseDatabase()) {
            try {
                jdbc.execute((Connection connection) -> {
                    boolean autoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                    try {
                        for (Map<String, Object> recipe : recipes) {
                            try (PreparedStatement statement = connection.prepareStatement(
                                    "INSERT INTO cc_recipes (id, owner_id, moderation_status, reference, data, updated_at) "
                                            + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                                            + "owner_id = EXCLUDED.owner_id, moderation_status = EXCLUDED.moderation_status, "
                                            + "reference = EXCLUDED.reference, data = EXCLUDED.data, updated_at = now()")) {
                                statement.setString(1, String.valueOf(recipe.get("id")));
                                statement.setString(2, recipe.get("ownerId") == null
                                        ? null : String.valueOf(recipe.get("ownerId")));
                                statement.setString(3, String.valueOf(
                                        recipe.getOrDefault("moderationStatus", "pending")));
                                statement.setBoolean(4, Boolean.TRUE.equals(recipe.get("reference")));
                                statement.setString(5, mapper.writeValueAsString(recipe));
                                statement.executeUpdate();
                            }
                        }
                        connection.commit();
                        return null;
                    } catch (Exception e) {
                        connection.rollback();
                        if (e instanceof java.sql.SQLException sql) {
                            throw sql;
                        }
                        throw new java.sql.SQLException(e);
                    } finally {
                        connection.setAutoCommit(autoCommit);
                    }
                });
                markDatabaseOk();
                Map<String, Map<String, Object>> cache =
                        memory.computeIfAbsent("cc_recipes", key -> synchronizedCache());
                for (Map<String, Object> recipe : recipes) {
                    cache.put(String.valueOf(recipe.get("id")), copy(recipe));
                }
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        Map<String, Map<String, Object>> cache =
                memory.computeIfAbsent("cc_recipes", key -> synchronizedCache());
        for (Map<String, Object> recipe : recipes) {
            cache.put(String.valueOf(recipe.get("id")), copy(recipe));
        }
        return true;
    }

    public boolean addDeletedSeedId(String id) {
        if (canUseDatabase()) {
            try {
                jdbc.update("INSERT INTO cc_deleted_seed_recipes (id) VALUES (?) "
                        + "ON CONFLICT (id) DO NOTHING", id);
                markDatabaseOk();
                memoryDeletedSeedIds.add(id);
                return true;
            } catch (Exception e) {
                markDatabaseFailed();
                if (databaseEverOk) {
                    return false;
                }
            }
        } else if (databaseEverOk && jdbc != null) {
            return false;
        }
        memoryDeletedSeedIds.add(id);
        return true;
    }

    // --- Recettes seed supprimées -----------------------------------------------------

    public Set<String> deletedSeedIds() {
        if (canUseDatabase()) {
            try {
                List<String> ids = jdbc.queryForList(
                        "SELECT id FROM cc_deleted_seed_recipes", String.class);
                markDatabaseOk();
                memoryDeletedSeedIds.clear();
                memoryDeletedSeedIds.addAll(ids);
                return new LinkedHashSet<>(ids);
            } catch (Exception e) {
                markDatabaseFailed();
            }
        }
        return new LinkedHashSet<>(memoryDeletedSeedIds);
    }

    // --- Interne ------------------------------------------------------------------------

    // Ordre d'insertion gardé, comme les listes en mémoire de Node.
    private Map<String, Map<String, Object>> synchronizedCache() {
        return Collections.synchronizedMap(new LinkedHashMap<>());
    }

    private List<Map<String, Object>> memoryRows(String table) {
        Map<String, Map<String, Object>> cache = memory.get(table);
        if (cache == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (cache) {
            for (Map<String, Object> row : cache.values()) {
                out.add(copy(row));
            }
        }
        return out;
    }

    public static class PersistenceException extends RuntimeException {
        public PersistenceException(String table) {
            super("persistence-failed:" + table);
        }
    }

    private boolean canUseDatabase() {
        return jdbc != null && !databaseRecentlyFailed();
    }

    private boolean databaseRecentlyFailed() {
        return databaseFailedAt > 0 && System.currentTimeMillis() - databaseFailedAt < 60_000;
    }

    private void markDatabaseOk() {
        databaseOk = true;
        databaseEverOk = true;
        databaseFailedAt = 0;
    }

    private void markDatabaseFailed() {
        databaseOk = false;
        databaseFailedAt = System.currentTimeMillis();
    }

    private void checkTable(String table) {
        if (!TABLES.contains(table)) {
            throw new IllegalArgumentException("table inconnue: " + table);
        }
    }

    private Map<String, Object> copy(Map<String, Object> row) {
        return mapper.convertValue(row, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private Object copyValue(Object value) {
        return value == null ? null : mapper.convertValue(value, Object.class);
    }

    private String saveSql(String table) {
        return switch (table) {
            case "cc_users" -> "INSERT INTO cc_users (id, email, role, moderation_status, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "email = EXCLUDED.email, role = EXCLUDED.role, "
                    + "moderation_status = EXCLUDED.moderation_status, data = EXCLUDED.data, updated_at = now()";
            case "cc_recipes" -> "INSERT INTO cc_recipes (id, owner_id, moderation_status, reference, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "owner_id = EXCLUDED.owner_id, moderation_status = EXCLUDED.moderation_status, "
                    + "reference = EXCLUDED.reference, data = EXCLUDED.data, updated_at = now()";
            case "cc_reviews" -> "INSERT INTO cc_reviews (id, recipe_id, user_id, data, updated_at) "
                    + "VALUES (?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "recipe_id = EXCLUDED.recipe_id, user_id = EXCLUDED.user_id, "
                    + "data = EXCLUDED.data, updated_at = now()";
            case "cc_conversations" -> "INSERT INTO cc_conversations (id, from_id, to_id, status, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "from_id = EXCLUDED.from_id, to_id = EXCLUDED.to_id, status = EXCLUDED.status, "
                    + "data = EXCLUDED.data, updated_at = now()";
            case "cc_messages" -> "INSERT INTO cc_messages (id, conversation_id, sender_id, recipient_id, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "conversation_id = EXCLUDED.conversation_id, sender_id = EXCLUDED.sender_id, "
                    + "recipient_id = EXCLUDED.recipient_id, data = EXCLUDED.data, updated_at = now()";
            case "cc_moderation_queue" -> "INSERT INTO cc_moderation_queue (id, kind, owner_id, status, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "kind = EXCLUDED.kind, owner_id = EXCLUDED.owner_id, status = EXCLUDED.status, "
                    + "data = EXCLUDED.data, updated_at = now()";
            case "cc_notifications" -> "INSERT INTO cc_notifications (id, user_id, type, is_read, data, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?::jsonb, now()) ON CONFLICT (id) DO UPDATE SET "
                    + "user_id = EXCLUDED.user_id, type = EXCLUDED.type, is_read = EXCLUDED.is_read, "
                    + "data = EXCLUDED.data, updated_at = now()";
            case "cc_recipe_translations" -> "INSERT INTO cc_recipe_translations (id, recipe_id, target_lang, data, updated_at) "
                    + "VALUES (?, ?, ?, ?::jsonb, now()) ON CONFLICT (recipe_id, target_lang) DO UPDATE SET "
                    + "id = EXCLUDED.id, data = EXCLUDED.data, updated_at = now()";
            default -> throw new IllegalArgumentException("table inconnue: " + table);
        };
    }

    private Object[] saveParams(String table, Map<String, Object> row) throws Exception {
        String json = mapper.writeValueAsString(row);
        return switch (table) {
            case "cc_users" -> new Object[] { text(row.get("id")), text(row.get("email")),
                    text(row.getOrDefault("role", "user")),
                    text(row.getOrDefault("moderationStatus", "pending")), json };
            case "cc_recipes" -> new Object[] { text(row.get("id")), text(row.get("ownerId")),
                    text(row.getOrDefault("moderationStatus", "pending")),
                    Boolean.TRUE.equals(row.get("reference")), json };
            case "cc_reviews" -> new Object[] { text(row.get("id")), text(row.get("recipeId")),
                    text(row.get("userId")), json };
            case "cc_conversations" -> new Object[] { text(row.get("id")), text(row.get("from")),
                    text(row.get("to")), text(row.getOrDefault("status", "pending")), json };
            case "cc_messages" -> new Object[] { text(row.get("id")), text(row.get("conversationId")),
                    text(row.get("senderId")), text(row.get("recipientId")), json };
            case "cc_moderation_queue" -> new Object[] { text(row.get("id")), text(row.get("kind")),
                    text(row.get("ownerId")), text(row.getOrDefault("status", "pending")), json };
            case "cc_notifications" -> new Object[] { text(row.get("id")), text(row.get("userId")),
                    text(row.get("type")), Boolean.TRUE.equals(row.get("read")), json };
            case "cc_recipe_translations" -> new Object[] { text(row.get("id")),
                    text(row.get("recipeId")), text(row.get("targetLang")), json };
            default -> throw new IllegalArgumentException("table inconnue: " + table);
        };
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
