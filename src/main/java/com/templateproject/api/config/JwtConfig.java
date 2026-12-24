package com.templateproject.api.config;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
@Configuration
public class JwtConfig {
private final SecretKey key;
public JwtConfig(@Value("${JWT_SECRET:}") String secret) {
byte[] bytes;
if (secret==null || secret.isBlank()) { bytes=new byte[32]; new SecureRandom().nextBytes(bytes); } else { bytes=secret.getBytes(StandardCharsets.UTF_8); }
this.key=new SecretKeySpec(bytes,"HmacSHA256");
}
@Bean public JwtEncoder jwtEncoder(){ return new NimbusJwtEncoder(new ImmutableSecret<>(key)); }
@Bean public JwtDecoder jwtDecoder(){ return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build(); }
}
