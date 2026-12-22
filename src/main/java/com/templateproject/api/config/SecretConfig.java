package com.templateproject.api.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * Secrets are read from environment variables only.
 * No secrets file is loaded from the classpath.
 */
@Configuration
public class SecretConfig {
    @Value("${DB_USERNAME:}")
    private String dbUsername;

    @Value("${DB_PASSWORD:}")
    private String dbPassword;

    @Value("${MAIL_USERNAME:}")
    private String emailUsername;

    @Value("${MAIL_PASSWORD:}")
    private String emailPassword;

    @Value("${JWT_SECRET:}")
    private String jwtSecret;
}
