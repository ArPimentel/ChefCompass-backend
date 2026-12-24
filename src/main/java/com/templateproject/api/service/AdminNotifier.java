package com.templateproject.api.service;

import java.util.Map;

// Notification admin externe (modération, suppression niveau 2).
// Implémentation réelle : webhook et/ou e-mail Resend si configurés.
// Les tests utilisent un faux notifier, aucun envoi réel.
public interface AdminNotifier {

    record Result(boolean sent, String channel) {
    }

    Result notifyAdmin(Map<String, Object> event);
}
