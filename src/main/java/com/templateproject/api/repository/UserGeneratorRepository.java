package com.templateproject.api.repository;

import java.util.HashSet;
import java.util.Set;
import com.github.javafaker.Faker;
import com.templateproject.api.entity.Role;
import com.templateproject.api.entity.Users;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;



/**
 * Seed generator kept for reference only: intentionally NOT registered as a
 * Spring bean (no stereotype annotation), so it never runs at startup.
 * Do not enable it in production; if ever enabled locally, provide
 * SEED_USER_PASSWORD via the environment.
 */
public class UserGeneratorRepository implements CommandLineRunner {
    private final UsersRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RoleRepository roleRepository;
    private final Faker faker = new Faker();
    public UserGeneratorRepository(UsersRepository usersRepository, RoleRepository roleRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = usersRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(String... args) throws Exception {
        String seedPassword = System.getenv("SEED_USER_PASSWORD");
        if (seedPassword == null || seedPassword.isBlank() || userRepository.count() > 0) {
            return;
        }

        Role userRole = new Role("ROLE_USER");
        Role adminRole = new Role("ROLE_ADMIN");
        userRole = roleRepository.save(userRole);
        adminRole = roleRepository.save(adminRole);


        Set<Role> userRoles = new HashSet<>();
        userRoles.add(userRole);

        Set<Role> adminRoles = new HashSet<>();
        adminRoles.add(userRole);
        adminRoles.add(adminRole);

        Users user = new Users(
                passwordEncoder.encode(seedPassword),
                faker.internet().emailAddress(),
                "user_first_name", // Replace this with an actual first name or leave it as is
                userRoles
        );
        Users admin = new Users(
                passwordEncoder.encode(seedPassword),
                faker.internet().emailAddress(),
                "admin_first_name",
                adminRoles
        );
        userRepository.save(user);
        userRepository.save(admin);
    }

}