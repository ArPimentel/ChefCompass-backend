package com.templateproject.api.repository;

import com.templateproject.api.entity.Role;
import com.templateproject.api.entity.Users;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.HashSet;
import java.util.Set;

/**
 * Seed generator kept for reference only: intentionally NOT registered as a
 * Spring bean, so it never runs at startup and never in production.
 * No Faker: fixed example.local accounts, password from SEED_USER_PASSWORD.
 */
public class UserGeneratorRepository implements CommandLineRunner {
    private final UsersRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RoleRepository roleRepository;

    public UserGeneratorRepository(UsersRepository usersRepository, RoleRepository roleRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = usersRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(String... args) {
        String seedPassword = System.getenv("SEED_USER_PASSWORD");
        if (seedPassword == null || seedPassword.isBlank() || userRepository.count() > 0) return;
        Set<Role> roles = new HashSet<>(roleRepository.findAll());
        for (int i = 1; i <= 10; i++) {
            Users user = new Users();
            user.setEmail("dev" + i + "@example.local");
            user.setPassword(passwordEncoder.encode(seedPassword));
            user.setRoles(roles);
            userRepository.save(user);
        }
    }
}
