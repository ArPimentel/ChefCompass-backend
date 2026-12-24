package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.templateproject.api.service.PublicDataService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

// Tests simples du lot 1, sans base : le seed doit suffire, comme Node en mémoire.
class PublicDataServiceTest {

    private PublicDataService serviceWithoutDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class)))
                .thenThrow(new RuntimeException("base absente"));
        return new PublicDataService(jdbc);
    }

    @Test
    void recettesPubliquesViennentDuSeed() {
        List<Map<String, Object>> recipes = serviceWithoutDatabase().publicRecipes();
        assertEquals(50, recipes.size());
        assertEquals("approved", recipes.get(0).get("moderationStatus"));
        assertEquals(true, recipes.get(0).get("reference"));
    }

    @Test
    void profilsVidesSansBase() {
        assertTrue(serviceWithoutDatabase().visibleProfiles().isEmpty());
    }

    @Test
    void contenuSiteParDefaut() {
        Map<String, Object> response = serviceWithoutDatabase().siteContent();
        assertEquals(false, response.get("customized"));
        Map<?, ?> content = (Map<?, ?>) response.get("content");
        assertEquals("#f96b11", content.get("primaryColor"));
    }

    @Test
    void profilVisibleExigeBioEtSpecialite() {
        PublicDataService service = serviceWithoutDatabase();
        Map<String, Object> user = Map.of(
                "role", "user",
                "moderationStatus", "approved",
                "verified", true,
                "bio", "Une bio assez longue pour être visible dans la communauté.",
                "specialties", List.of("Pâtisserie"));
        assertTrue(service.isProfileVisible(user));

        Map<String, Object> bioCourte = Map.of(
                "role", "user",
                "moderationStatus", "approved",
                "verified", true,
                "bio", "Trop courte",
                "specialties", List.of("Pâtisserie"));
        assertFalse(service.isProfileVisible(bioCourte));
    }

    @Test
    void referentielsDepuisLesRecettes() {
        List<String> countries = serviceWithoutDatabase().referenceValues("country_of_origin");
        assertTrue(countries.contains("France"));
    }
}
