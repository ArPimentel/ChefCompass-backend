package com.templateproject.api.controller;

import com.templateproject.api.entity.Users;
import com.templateproject.api.service.UsersService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Legacy desactive (mappings dupliques avec Member/Auth): @RestController
public class UsersController {

    private final UsersService usersService;

    public UsersController(UsersService usersService, UsersService usersService1) {
        this.usersService = usersService1;
    }

    @GetMapping("/users")
    public List<Users> getUsers() {
        return usersService.getUsers();
    }

    @GetMapping("/users/{id}")
    public ResponseEntity<Users> getUsersById(@PathVariable Long id) {
        Users users = usersService.getUser(id);
        if (users != null) {
            return ResponseEntity.ok(users);
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    @PostMapping("/users/create")
    public ResponseEntity<String> registerUser(@RequestBody Users users) {
        // Vérifier si l'email existe déjà dans la base de données
        Users existingUser = usersService.findByEmail(users.getEmail());
        if (existingUser != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Email already exists");
        }

        // Use the firstname in the registration process
        Users newUser = usersService.register(users.getEmail(), users.getPassword(), users.getFirstname());
        return ResponseEntity.ok("User registered successfully");
    }

    @PostMapping("/auth/forgot-password")
    public ResponseEntity<String> sendPasswordResetEmail(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        Users user = usersService.findByEmail(email);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("User with this email does not exist");
        }
        // Générer un jeton de réinitialisation de mot de passe
        usersService.sendPasswordResetEmail(email);

        // Call the sendPasswordResetEmail method from the UsersService with email and resetToken
        return ResponseEntity.ok("Password reset email sent successfully!");

    }

    @PostMapping("/auth/check-email")
    public ResponseEntity<Boolean> checkEmailExists(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        boolean emailExists = usersService.checkIfEmailExists(email);
        return ResponseEntity.ok(emailExists);
    }

    @PutMapping("/auth/reset-password")
    public ResponseEntity<String> validateResetPassword(@RequestParam String email, @RequestParam String resetToken, @RequestParam String password) {
        usersService.resetPassword(email, resetToken, password); // Utilisez le paramètre 'password' ici
        return ResponseEntity.ok("Password reset successful!");
    }

    @PostMapping("/auth/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String password = request.get("password");

        // Vérifier si l'utilisateur existe dans la base de données
        Users user = usersService.findByEmail(email);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid email or password");
        }

        // Vérifier le mot de passe en utilisant le service userService
        String authToken = usersService.login(email, password);
        if (authToken == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid email or password");
        }

        // Authentification réussie, renvoyer le jeton d'authentification et le prénom de l'utilisateur
        Map<String, Object> response = new HashMap<>();
        response.put("authToken", authToken);
        response.put("firstname", user.getFirstname());

        return ResponseEntity.ok(response);
    }

}
