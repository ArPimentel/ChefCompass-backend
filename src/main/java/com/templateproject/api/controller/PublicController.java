package com.templateproject.api.controller;

import com.templateproject.api.service.PublicDataService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// Endpoints publics compatibles avec le backend Node (lot 1).
// Le front Angular ne change que l'URL de base à la bascule.
@RestController
public class PublicController {

    private final PublicDataService publicData;

    public PublicController(PublicDataService publicData) {
        this.publicData = publicData;
    }

    @GetMapping("/site-content")
    public Map<String, Object> siteContent() {
        return publicData.siteContent();
    }

}
