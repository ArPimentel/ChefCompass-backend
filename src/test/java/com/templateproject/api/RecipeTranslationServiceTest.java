package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.templateproject.api.service.CcDataStore;
import com.templateproject.api.service.PublicDataService;
import com.templateproject.api.service.RecipeTranslationService;
import com.templateproject.api.service.TranslationService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

// Traduction recette (lot 7) : mêmes erreurs que Node, sans provider = 501.
class RecipeTranslationServiceTest {

    private RecipeTranslationService service() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class)))
                .thenThrow(new RuntimeException("base absente"));
        CcDataStore data = new CcDataStore(jdbc);
        return new RecipeTranslationService(
                new PublicDataService(jdbc), data, new TranslationService(),
                event -> new com.templateproject.api.service.AdminNotifier.Result(false, null));
    }

    @Test
    void sansProvider501Honnete() {
        RecipeTranslationService.Result result =
                service().translate("1", Map.of("targetLang", "es"), false);
        assertEquals(501, result.status());
        assertEquals("translation-not-configured", result.body().get("error"));
        assertEquals(false, result.body().get("configured"));
    }

    @Test
    void langueInvalideEtRecetteAbsente() {
        assertEquals(400, service().translate("1", Map.of("targetLang", "de"), false).status());
        assertEquals(404, service().translate("99999", Map.of("targetLang", "es"), false).status());
        assertEquals(404, service().translate("1", Map.of("targetLang", "es"), true).status());
    }
}
