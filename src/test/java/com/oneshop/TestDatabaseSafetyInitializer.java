package com.oneshop;

import com.mysql.cj.conf.ConnectionUrl;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;

import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Loaded for every SpringApplication in the test JVM, before any beans, DDL or scheduler can run. */
public final class TestDatabaseSafetyInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Environment environment = context.getEnvironment();
        requireTestUrl(environment.getProperty("spring.datasource.url"));
        String hikariUrl = environment.getProperty("spring.datasource.hikari.jdbc-url");
        if (hikariUrl != null) requireTestUrl(hikariUrl);
        if (environment.containsProperty("spring.datasource.jndi-name")) {
            throw new IllegalStateException("Tests must use an explicit isolated MySQL datasource, not JNDI.");
        }
        String ddl = environment.getProperty("spring.jpa.hibernate.ddl-auto", "none").toLowerCase(Locale.ROOT);
        if (!ddl.equals("none") && !ddl.equals("validate")) {
            throw new IllegalStateException("Test Hibernate may only validate the SQL-owned schema (or use none for mocks).");
        }
        // A developer .env may carry real SMTP credentials; tests must never send mail (status notifications are
        // published by many database tests). Individual tests that exercise SMTP mock JavaMailSender instead.
        if (environment instanceof ConfigurableEnvironment configurable) {
            configurable.getPropertySources().addFirst(new MapPropertySource("testMailSafety",
                    Map.of("spring.mail.host", "", "oneshop.mail.from", "")));
        }
    }

    static void requireTestUrl(String url) {
        try {
            if (url == null || !url.startsWith("jdbc:mysql://")) throw refused();
            String database = ConnectionUrl.getConnectionUrlInstance(url, new Properties()).getDatabase();
            if (database != null && database.toLowerCase(Locale.ROOT).matches("oneshop[a-z0-9_]*_test")) return;
        } catch (RuntimeException ex) {
            // Never echo a JDBC URL: it can contain passwords.
            throw refused();
        }
        throw refused();
    }

    private static IllegalStateException refused() {
        return new IllegalStateException("Refusing test startup: select an explicit oneshop*_test database; operational databases are forbidden.");
    }
}
