package com.templateproject.api;

import com.templateproject.api.config.SecurityConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScans;
import org.springframework.context.annotation.Import;

@ComponentScans({
		@ComponentScan("com.templateproject.api.config"),
		@ComponentScan("com.templateproject.api.controller"),
		@ComponentScan("com.templateproject.api.service"),
		@ComponentScan("com.templateproject.api.repository")
})
@SpringBootApplication(scanBasePackages = "com.templateproject.api")
@Import(SecurityConfiguration.class)
public class ApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(ApiApplication.class, args);
	}
}
