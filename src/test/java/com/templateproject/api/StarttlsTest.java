package com.templateproject.api;

import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.Properties;

/**
 * Manual SMTP check. Skipped unless MAIL_USERNAME and MAIL_PASSWORD are
 * provided through the environment; no credential is hard-coded here.
 */
public class StarttlsTest {

    @Test
    public void testSendEmail() throws MessagingException {
        String host = System.getenv().getOrDefault("MAIL_HOST", "smtp.example.com");
        int port = Integer.parseInt(System.getenv().getOrDefault("MAIL_PORT", "587"));
        String username = System.getenv("MAIL_USERNAME");
        String password = System.getenv("MAIL_PASSWORD");
        Assumptions.assumeTrue(username != null && !username.isBlank()
                && password != null && !password.isBlank(),
                "MAIL_USERNAME / MAIL_PASSWORD not set: SMTP test skipped");

        Properties props = new Properties();
        props.put("mail.smtp.host", host);
        props.put("mail.smtp.port", port);
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");

        Session session = Session.getInstance(props, new Authenticator() {
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(username, password);
            }
        });

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(username));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(username));
        message.setSubject("Test STARTTLS");
        message.setText("Ceci est un test STARTTLS.");
        Transport.send(message);
    }
}
