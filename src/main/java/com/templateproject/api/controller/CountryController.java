package com.templateproject.api.controller;

import com.templateproject.api.service.PublicDataService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Pays présents dans les recettes publiques (lecture JSONB, lot 1).
@RestController
@RequestMapping("/countries")
public class CountryController {

    private final PublicDataService publicData;

    public CountryController(PublicDataService publicData) {
        this.publicData = publicData;
    }

    @GetMapping
    public List<String> getAll() {
        return publicData.referenceValues("country_of_origin");
    }
}
