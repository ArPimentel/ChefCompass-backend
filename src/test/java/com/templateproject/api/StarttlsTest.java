package com.templateproject.api;

import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import java.util.Properties;

/** Manual SMTP check, skipped unless MAIL_TEST_ENABLED=true and credentials are set. */
public class StarttlsTest {
    @Test public void testSendEmail() throws MessagingException {
        Assumptions.assumeTrue("true".equals(System.getenv("MAIL_TEST_ENABLED")), "MAIL_TEST_ENABLED not true: SMTP test skipped");
        String host = System.getenv().getOrDefault("MAIL_HOST", "smtp.example.com");
        int port = Integer.parseInt(System.getenv().getOrDefault("MAIL_PORT", "587"));
        String username = System.getenv("MAIL_USERNAME");
        String password = System.getenv("MAIL_PASSWORD");
        Assumptions.assumeTrue(username != null && !username.isBlank() && password != null && !password.isBlank());
        Properties props = new Properties();
        props.put("mail.smtp.host", host); props.put("mail.smtp.port", port);
        props.put("mail.smtp.auth", "true"); props.put("mail.smtp.starttls.enable", "true");
        Session session = Session.getInstance(props, new Authenticator() {
            protected PasswordAuthentication getPasswordAuthentication() { return new PasswordAuthentication(username, password); }
        });
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(username));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(username));
        message.setSubject("ChefCompass SMTP test"); message.setText("Test");
        Transport.send(message);
    }
}
