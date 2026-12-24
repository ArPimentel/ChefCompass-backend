package com.templateproject.api.controller;

import com.templateproject.api.service.PublicDataService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// Santé du service, même forme que le /health du backend Node.
@RestController
public class HealthController {

    private final PublicDataService publicData;

    @Value("${spring.datasource.url:}")
    private String databaseUrl;

    public HealthController(PublicDataService publicData) {
        this.publicData = publicData;
    }

    @GetMapping("/health")
    public Map<String, Object> healthCheck() {
        int recipes = publicData.publicRecipes().size();
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("ok", true);
        health.put("status", "ok");
        health.put("service", "chefs-compass-spring");
        health.put("recipes", recipes);
        health.put("persistence", publicData.isDatabaseOk() ? "postgres" : "memory");
        health.put("databaseConfigured", databaseUrl != null && !databaseUrl.isBlank());
        health.put("persistenceError", !publicData.isDatabaseOk());
        return health;
    }
}
