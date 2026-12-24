package com.templateproject.api.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

// Validation recette côté API : mêmes bornes réalistes que Node et le
// formulaire Angular. Le navigateur peut être contourné, donc le serveur
// revérifie titre, description, portions, temps, ingrédients et étapes.
@Service
public class RecipeValidation {

    private static final Map<String, Double> UNIT_CAPS = Map.of(
            "g", 10000.0, "kg", 50.0, "ml", 10000.0, "l", 50.0,
            "cup", 50.0, "tablespoon", 100.0, "piece", 100.0, "pinch", 20.0);

    private static final Map<String, String> UNIT_ALIASES = buildAliases();
    private static final Pattern QUANTITY = Pattern.compile(
            "^(\\d+(?:[.,]\\d+)?|\\d+\\s*/\\s*\\d+)\\s+([a-z ]+)$");

    public record Result(boolean ok, List<String> fields) {
    }

    // partial=false (création) : champs obligatoires.
    // partial=true (modification) : seuls les champs présents sont contrôlés.
    public Result validate(Map<String, Object> body, boolean partial) {
        List<String> fields = new ArrayList<>();

        Object title = pick(body, "recipe_name", "recipeName", "title");
        if (!partial || title != null) {
            String value = text(title).trim();
            if (value.length() < 3 || value.length() > 80) {
                fields.add("title");
            }
        }
        if (!partial || body.containsKey("description")) {
            String value = text(body.get("description")).trim();
            if (value.length() < 20 || value.length() > 1000) {
                fields.add("description");
            }
        }
        Object prep = pick(body, "prep_time", "prepTime");
        if (present(prep) && !integerBetween(prep, 0, 480)) {
            fields.add("prepTime");
        }
        Object cook = pick(body, "cook_time", "cookTime");
        if (present(cook) && !integerBetween(cook, 0, 1440)) {
            fields.add("cookTime");
        }
        if (!partial || body.containsKey("servings")) {
            if (!integerBetween(body.get("servings"), 1, 50)) {
                fields.add("servings");
            }
        }

        Object ingredients = pick(body, "ingredients", "ingredientRecipes");
        if (!partial || ingredients != null) {
            if (!ingredientsOk(ingredients)) {
                fields.add("ingredients");
            }
        }
        if (!partial || body.containsKey("steps")) {
            if (!stepsOk(body.get("steps"))) {
                fields.add("steps");
            }
        }
        return new Result(fields.isEmpty(), fields);
    }

    private boolean ingredientsOk(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > 50) {
            return false;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Object item : list) {
            String key = normalize(ingredientParts(item)[0]).replaceAll("[.,;:]+$", "");
            if (!key.isBlank()) {
                counts.merge(key, 1, Integer::sum);
            }
        }
        if (counts.values().stream().anyMatch(count -> count > 2)) {
            return false;
        }
        for (Object item : list) {
            String[] parts = ingredientParts(item);
            String name = parts[0];
            if (name.length() < 2 || name.length() > 60
                    || !ingredientNameOk(name) || !plausibleQuantity(parts[1])) {
                return false;
            }
        }
        return true;
    }

    private boolean stepsOk(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > 50) {
            return false;
        }
        for (Object item : list) {
            String step = stepText(item);
            if (step.length() < 10 || step.length() > 500) {
                return false;
            }
        }
        return true;
    }

    // Nom seul : « Viande 200g », « 200 g viande », « Viande g » refusés.
    boolean ingredientNameOk(String raw) {
        String text = normalize(raw);
        if (text.isBlank() || text.chars().anyMatch(Character::isDigit) || text.contains(":")) {
            return false;
        }
        String padded = " " + text + " ";
        for (String alias : UNIT_ALIASES.keySet()) {
            if (padded.contains(" " + alias + " ")) {
                return false;
            }
        }
        return true;
    }

    // Quantité stricte : nombre > 0 + unité de la liste, plafond plausible.
    boolean plausibleQuantity(String raw) {
        String text = normalize(raw);
        if (text.isBlank() || text.length() > 40) {
            return false;
        }
        Matcher matcher = QUANTITY.matcher(text);
        if (!matcher.matches()) {
            return false;
        }
        String clean = matcher.group(1).replaceAll("\\s+", "");
        double amount;
        try {
            if (clean.contains("/")) {
                String[] parts = clean.split("/");
                amount = Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
            } else {
                amount = Double.parseDouble(clean.replace(',', '.'));
            }
        } catch (NumberFormatException e) {
            return false;
        }
        String unit = UNIT_ALIASES.get(matcher.group(2).trim());
        return amount > 0 && unit != null && amount <= UNIT_CAPS.get(unit);
    }

    private String[] ingredientParts(Object item) {
        if (item instanceof String text) {
            int at = text.lastIndexOf(':');
            return at < 0
                    ? new String[] { text.trim(), "" }
                    : new String[] { text.substring(0, at).trim(), text.substring(at + 1).trim() };
        }
        if (item instanceof Map<?, ?> map) {
            Object amount = first(map, "amount", "quantityAmount");
            Object unit = first(map, "unit", "quantityUnit");
            String name = "";
            if (map.get("ingredient") instanceof Map<?, ?> ingredient) {
                name = text(ingredient.get("ingredientName"));
            }
            if (name.isBlank()) {
                name = text(first(map, "ingredientName", "name"));
            }
            String quantity = amount != null || unit != null
                    ? (text(amount).trim() + " " + text(unit).trim()).trim()
                    : text(map.get("quantity")).trim();
            return new String[] { name.trim(), quantity };
        }
        return new String[] { "", "" };
    }

    private String stepText(Object item) {
        if (item instanceof String text) {
            return text.trim();
        }
        if (item instanceof Map<?, ?> map) {
            return text(first(map, "stepDescription", "description")).trim();
        }
        return "";
    }

    private boolean integerBetween(Object value, int min, int max) {
        Double number = number(value);
        return number != null && number == Math.rint(number) && number >= min && number <= max;
    }

    private Double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private boolean present(Object value) {
        return value != null && !(value instanceof String text && text.isBlank());
    }

    private Object pick(Map<String, Object> body, String... keys) {
        for (String key : keys) {
            if (body.containsKey(key) && body.get(key) != null) {
                return body.get(key);
            }
        }
        return null;
    }

    private Object first(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            if (map.get(key) != null) {
                return map.get(key);
            }
        }
        return null;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase().trim().replaceAll("\\s+", " ");
    }

    private static Map<String, String> buildAliases() {
        Map<String, String> aliases = new LinkedHashMap<>();
        add(aliases, "g", "g", "gramme", "grammes", "gramo", "gramos");
        add(aliases, "kg", "kg", "kilo", "kilos", "kilogramme", "kilogrammes");
        add(aliases, "ml", "ml");
        add(aliases, "l", "l", "litre", "litres", "litro", "litros");
        add(aliases, "cup", "cup", "cups", "tasse", "tasses", "taza", "tazas");
        add(aliases, "tablespoon", "tablespoon", "tablespoons", "cuillere a soupe",
                "cuilleres a soupe", "cucharada", "cucharadas");
        add(aliases, "piece", "piece", "pieces", "pieza", "piezas");
        add(aliases, "pinch", "pinch", "pinches", "pincee", "pincees", "pizca", "pizcas");
        return Map.copyOf(aliases);
    }

    private static void add(Map<String, String> aliases, String unit, String... names) {
        for (String name : names) {
            aliases.put(name, unit);
        }
    }
}
