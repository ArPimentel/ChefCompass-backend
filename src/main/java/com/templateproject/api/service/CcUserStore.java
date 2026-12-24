package com.templateproject.api.service;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// Accès aux comptes dans cc_users (JSONB), même format que Node.
// Le stockage réel est partagé avec le reste du lot 3 dans CcDataStore :
// une seule mémoire locale, un seul état base joignable ou non.
@Service
public class CcUserStore {

    private final CcDataStore data;

    @Autowired
    public CcUserStore(CcDataStore data) {
        this.data = data;
    }

    // Constructeur de test historique : null = mémoire seulement.
    public CcUserStore(JdbcTemplate jdbc) {
        this.data = new CcDataStore(jdbc);
    }

    public CcDataStore dataStore() {
        return data;
    }

    public boolean isDatabaseOk() {
        return data.isDatabaseOk();
    }

    public Map<String, Object> findByEmail(String email) {
        for (Map<String, Object> user : allUsers()) {
            if (email != null && email.equals(user.get("email"))) {
                return user;
            }
        }
        return null;
    }

    public Map<String, Object> findById(String id) {
        if (id == null) {
            return null;
        }
        for (Map<String, Object> user : allUsers()) {
            if (id.equals(String.valueOf(user.get("id")))) {
                return user;
            }
        }
        return null;
    }

    public List<Map<String, Object>> allUsers() {
        return data.rows("cc_users");
    }

    // Lecture publique tolérante pendant une panne base.
    public List<Map<String, Object>> allUsersOrEmpty() {
        return data.rowsOrEmpty("cc_users");
    }

    // Retourne false si la base était joignable et l'écriture échoue :
    // l'appelant ne doit pas annoncer un enregistrement qui n'existe pas.
    public boolean save(Map<String, Object> user) {
        return data.save("cc_users", user);
    }

    public boolean delete(String userId) {
        return data.delete("cc_users", userId);
    }
}
