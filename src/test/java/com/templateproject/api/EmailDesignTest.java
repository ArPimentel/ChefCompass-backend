package com.templateproject.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.templateproject.api.service.EmailDesign;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

// Lot 6 : design e-mails FR/EN/ES, aucun envoi réel.
class EmailDesignTest {

    @Test
    void verificationFrancaisDesignComplet() {
        EmailDesign.Email email = EmailDesign.build("verify", "fr", "Arturo",
                "https://chef-compass.fr/?lang=fr&verify-email-token=abc",
                "https://chef-compass.fr", null, null, null, null);
        assertEquals("Bienvenue sur Chefs’ Compass — confirme ton e-mail", email.subject());
        assertTrue(email.text().contains("Bonjour Arturo,"));
        assertTrue(email.text().contains("verify-email-token=abc"));
        assertTrue(email.html().contains("Chefs’ <span"));
        assertTrue(email.html().contains("Confirmer mon e-mail"));
        assertTrue(email.html().contains("contact@chef-compass.fr"));
        assertFalse(email.html().contains("<script"));
    }

    @Test
    void languesEtRepliFrancais() {
        assertEquals("en", EmailDesign.build("welcome", "en", "Ana",
                "https://chef-compass.fr", "https://chef-compass.fr",
                null, null, null, null).lang());
        EmailDesign.Email es = EmailDesign.build("reset", "es", "Ana",
                "https://chef-compass.fr/?reset=1", "https://chef-compass.fr",
                null, null, null, null);
        assertTrue(es.subject().contains("restablece tu contraseña"));
        assertTrue(es.text().contains("Hola Ana,"));
        assertEquals("fr", EmailDesign.normalizeLang("de"));
    }

    @Test
    void modeleAdminEchappeLeHtml() {
        Map<String, Object> template = Map.of(
                "subject", "Bonjour {{prenom}}",
                "body", "Bonjour {{prenom}},\n\n<script>alert(1)</script> {{annonce}}\n\nLien : {{lien}}");
        EmailDesign.Email email = EmailDesign.build("announcement", "fr", "<b>Ana</b>",
                "https://chef-compass.fr/community", "https://chef-compass.fr",
                template, Map.of("annonce", "<img src=x>"), null, null);
        assertFalse(email.html().contains("<script>"));
        assertFalse(email.html().contains("<img src=x>"));
        assertTrue(email.html().contains("&lt;script&gt;"));
        // Le lien répété dans le corps est retiré, le bouton le porte.
        assertEquals(1, email.text().split("chef-compass.fr/community").length - 1);
    }

    @Test
    void nouvelAppareilDetailsSansIp() {
        EmailDesign.Email email = EmailDesign.build("newDevice", "fr", "Arturo",
                "https://chef-compass.fr/mon-profil", "https://chef-compass.fr",
                null, null,
                List.<String[]>of(new String[]{"Appareil", "Xiaomi · Android"},
                        new String[]{"Navigateur", "Chrome"}),
                List.<String[]>of(new String[]{"Changer mon mot de passe",
                        "https://chef-compass.fr/?forgot-password=1"}));
        assertTrue(email.subject().contains("nouvelle connexion"));
        assertTrue(email.text().contains("Xiaomi · Android"));
        assertTrue(email.html().contains("Changer mon mot de passe"));
    }

    @Test
    void emailAdminSuppressionMotifEtLien() {
        EmailDesign.Email email = EmailDesign.buildAdmin(Map.of(
                "type", "deletion-confirmation",
                "deletionSummary", "profil de Test Chef",
                "deletionReason", "compte test",
                "link", "https://chef-compass.fr/deletions/confirm?token=xyz",
                "firstName", "Test", "lastName", "Chef",
                "email", "test@example.com"), "https://chef-compass.fr");
        assertTrue(email.subject().contains("confirmation de suppression"));
        assertTrue(email.text().contains("Motif : compte test"));
        assertTrue(email.text().contains("SUPPRIMER"));
        assertTrue(email.html().contains("Confirmer la suppression"));
        assertFalse(email.text().contains("{"));
    }
}
