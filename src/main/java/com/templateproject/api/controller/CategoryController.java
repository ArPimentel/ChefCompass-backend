package com.templateproject.api.controller;

import com.templateproject.api.service.PublicDataService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Catégories présents dans les recettes publiques (lecture JSONB, lot 1).
@RestController
@RequestMapping("/categories")
public class CategoryController {

    private final PublicDataService publicData;

    public CategoryController(PublicDataService publicData) {
        this.publicData = publicData;
    }

    @GetMapping
    public List<String> getAll() {
        return publicData.referenceValues("recipe_type");
    }
}
