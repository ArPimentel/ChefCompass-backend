package com.templateproject.api.service;

import java.util.Map;

// Envoi des e-mails d'authentification. Implémentation réelle : Resend.
// Les tests utilisent un faux mailer, aucun e-mail réel n'est envoyé.
public interface AuthMailer {

    boolean isConfigured();

    boolean sendVerification(Map<String, Object> user, String rawToken);

    boolean sendPasswordReset(Map<String, Object> user, String rawToken);

    boolean sendWelcome(Map<String, Object> user);

    boolean sendPasswordChanged(Map<String, Object> user);

    // Lot 3 : confirmation après suppression du compte par la personne.
    default boolean sendAccountDeleted(String email, String lang) {
        return false;
    }

    // Lot 3 : sanction langage grossier (warning / muted / banned).
    default boolean sendCommentSanction(Map<String, Object> user, String sanction, String untilIso) {
        return false;
    }

    // Lot 6 : alerte connexion depuis un appareil inhabituel.
    // details : appareil/navigateur/lieu déjà décrits, jamais d'IP.
    default boolean sendNewDevice(Map<String, Object> user, Map<String, Object> details) {
        return false;
    }

    // Lot 6 : retour après fin de suspension (modèle unbanned).
    default boolean sendBanReturn(Map<String, Object> user) {
        return false;
    }

    // Lot 5 : modèle éditable Admin (annonce, ban, profil, e-mail type...),
    // rendu dans le design complet FR/EN/ES depuis le lot 6.
    default boolean sendTemplate(Map<String, Object> user, String kind,
                                 Map<String, Object> template, Map<String, Object> vars) {
        return false;
    }
}
