package com.templateproject.api.service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

// Traduction de recette compatible Node (lot 7) :
// original jamais écrasé, traduction séparée en cache cc_recipe_translations.
// Sans provider gratuit configuré : 501 honnête.
@Service
public class RecipeTranslationService {

    public record Result(int status, Map<String, Object> body) {
    }

    private final PublicDataService publicData;
    private final CcDataStore data;
    private final TranslationService translation;
    private final AdminNotifier notifier;
    private final SecureRandom random = new SecureRandom();

    public RecipeTranslationService(PublicDataService publicData, CcDataStore data,
                                    TranslationService translation, AdminNotifier notifier) {
        this.publicData = publicData;
        this.data = data;
        this.translation = translation;
        this.notifier = notifier;
    }

    public Result translate(String recipeId, Map<String, Object> input, boolean report) {
        Map<String, Object> recipe = null;
        for (Map<String, Object> candidate : publicData.publicRecipes()) {
            if (String.valueOf(candidate.get("id")).equals(recipeId)) {
                recipe = candidate;
                break;
            }
        }
        if (recipe == null) {
            return error(404, "not-found");
        }
        String targetLang = input == null ? null : text(input.get("targetLang"));
        if (!List.of("fr", "en", "es").contains(targetLang)) {
            Map<String, Object> body = errorBody("invalid-target-lang");
            body.put("fields", List.of("targetLang"));
            return new Result(400, body);
        }

        Map<String, Object> cached = null;
        for (Map<String, Object> row : data.rowsOrEmpty("cc_recipe_translations")) {
            if (recipeId.equals(text(row.get("recipeId")))
                    && targetLang.equals(text(row.get("targetLang")))) {
                cached = row;
                break;
            }
        }

        if (report) {
            if (cached == null) {
                return error(404, "translation-not-found");
            }
            int reports = cached.get("reports") instanceof Number n ? n.intValue() + 1 : 1;
            cached.put("reports", reports);
            data.save("cc_recipe_translations", cached);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", token(6));
            item.put("kind", "translation-report");
            item.put("recipeId", recipeId);
            item.put("ownerId", recipe.get("ownerId"));
            item.put("status", "pending");
            item.put("reason", "translation-reported-" + targetLang);
            item.put("createdAt", Instant.now().toString());
            data.save("cc_moderation_queue", item);
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", "translation-report");
            event.put("queueId", item.get("id"));
            event.put("recipeId", recipeId);
            event.put("recipeName", firstText(recipe, "name", "title"));
            event.put("targetLang", targetLang);
            event.put("reports", reports);
            event.put("createdAt", item.get("createdAt"));
            notifier.notifyAdmin(event);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("reported", true);
            body.put("reports", reports);
            return new Result(200, body);
        }

        if (cached != null) {
            Map<String, Object> body = new LinkedHashMap<>(cached);
            body.put("cached", true);
            body.put("configured", true);
            return new Result(200, body);
        }

        String title = firstText(recipe, "name", "title", "recipeName", "recipe_name");
        String description = text(recipe.get("description"));
        List<String> ingredientTexts = new ArrayList<>();
        for (Object item : list(recipe.get("ingredients"))) {
            if (item instanceof String s) {
                ingredientTexts.add(s);
            } else if (item instanceof Map<?, ?> map) {
                String name = "";
                if (map.get("ingredient") instanceof Map<?, ?> ingredient) {
                    name = text(ingredient.get("ingredientName"));
                }
                if (name.isBlank()) {
                    name = firstText(map, "ingredientName", "name");
                }
                String quantity = text(map.get("quantity"));
                ingredientTexts.add(quantity.isBlank() ? name : name + ": " + quantity);
            } else {
                ingredientTexts.add("");
            }
        }
        List<String> stepTexts = new ArrayList<>();
        for (Object item : list(recipe.get("steps"))) {
            if (item instanceof String s) {
                stepTexts.add(s);
            } else if (item instanceof Map<?, ?> map) {
                stepTexts.add(firstText(map, "stepDescription", "description"));
            } else {
                stepTexts.add("");
            }
        }

        List<String> texts = new ArrayList<>();
        texts.add(title);
        texts.add(description);
        texts.addAll(ingredientTexts);
        texts.addAll(stepTexts);
        String sourceLang = firstText(recipe, "lang", "language");
        TranslationService.Result result = translation.translate(
                texts, targetLang, sourceLang.isBlank() ? "auto" : sourceLang);
        if (!result.ok()) {
            Map<String, Object> body = errorBody(result.error());
            body.put("configured", result.configured());
            return new Result(result.configured() ? 502 : 501, body);
        }

        List<String> out = result.translations();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", token(8));
        row.put("recipeId", recipeId);
        row.put("targetLang", targetLang);
        row.put("title", out.get(0).isBlank() ? title : out.get(0));
        row.put("description", out.get(1).isBlank() ? description : out.get(1));
        row.put("ingredients", out.subList(2, 2 + ingredientTexts.size()));
        row.put("steps", out.subList(2 + ingredientTexts.size(), out.size()));
        row.put("reports", 0);
        row.put("createdAt", Instant.now().toString());
        data.save("cc_recipe_translations", row);

        Map<String, Object> body = new LinkedHashMap<>(row);
        body.put("cached", false);
        body.put("configured", true);
        return new Result(200, body);
    }

    private String token(int bytes) {
        byte[] raw = new byte[bytes];
        random.nextBytes(raw);
        return HexFormat.of().formatHex(raw);
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String firstText(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            String value = text(map.get(key));
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static Map<String, Object> errorBody(String error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        return body;
    }

    private static Result error(int status, String error) {
        return new Result(status, errorBody(error));
    }
}
