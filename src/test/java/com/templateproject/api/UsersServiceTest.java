package com.templateproject.api;
import com.templateproject.api.service.TokenService;
import com.templateproject.api.service.UsersService;
import jakarta.mail.internet.MimeMessage;
import org.mockito.Mock;
import org.mockito.InjectMocks;
import org.mockito.MockitoAnnotations;
import static org.junit.jupiter.api.Assertions.*;
import java.util.HashSet;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import com.templateproject.api.entity.Users;
import com.templateproject.api.repository.RoleRepository;
import com.templateproject.api.repository.UsersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;


public class UsersServiceTest {

    @Mock
    private UsersRepository mockUsersRepository;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AuthenticationManager authManager;

    @Mock
    private TokenService tokenService;
    @Mock
    private JavaMailSender mockEmailSender;

    @InjectMocks
    private UsersService usersService;


    @BeforeEach
    public void setUp() {
        MockitoAnnotations.openMocks(this); when(mockEmailSender.createMimeMessage()).thenReturn(mock(MimeMessage.class));

        // Configure the behavior of your mock objects
        when(mockUsersRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(mockUsersRepository.save(any(Users.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    public void testRegisterNewUser() {
        String email = generateRandomEmail();
        String password = generateRandomPassword();
        String firstname = "TestUser";

        // Utilisez mockUsersRepository au lieu de usersRepository
        when(mockUsersRepository.findByEmail(email)).thenReturn(Optional.empty());

        Users newUser = new Users(password, email, firstname, new HashSet<>());
        // Utilisez mockUsersRepository au lieu de usersRepository
        when(mockUsersRepository.save(any(Users.class))).thenReturn(newUser);

        Users registeredUser = usersService.register(email, password, firstname);

        assertNotNull(registeredUser);
        assertEquals(email, registeredUser.getEmail());

        // Utilisez mockUsersRepository au lieu de usersRepository
        verify(mockUsersRepository, times(1)).findByEmail(email);
        // Utilisez mockUsersRepository au lieu de usersRepository
        verify(mockUsersRepository, times(1)).save(any(Users.class));
    }

    @Test
    public void testSendPasswordResetEmail() {
        // Prepare the test data
        String userEmail = UUID.randomUUID().toString() + "@example.com"; // Génère un e-mail aléatoire
        Users user = new Users();
        user.setEmail(userEmail);

        when(mockUsersRepository.findByEmail(userEmail)).thenReturn(Optional.of(user));
        usersService.sendPasswordResetEmail(userEmail);
        verify(mockEmailSender, times(1)).send(any(MimeMessage.class));
    }

    @Test
    public void testResetPassword() {
        String email = "jane.smith@example.com";
        String resetToken = UUID.randomUUID().toString();
        String newPassword = generateRandomPassword();

        Users user = new Users();
        user.setEmail(email);
        user.setResetToken(resetToken);

        when(mockUsersRepository.findByEmail(email)).thenReturn(Optional.of(user));
        usersService.resetPassword(email, resetToken, newPassword);
        verify(mockUsersRepository, times(1)).save(user);
    }

    private String generateRandomEmail() {
        return UUID.randomUUID().toString() + "@example.com";

    }

    private String generateRandomPassword() {
        return UUID.randomUUID().toString();
    }

}
