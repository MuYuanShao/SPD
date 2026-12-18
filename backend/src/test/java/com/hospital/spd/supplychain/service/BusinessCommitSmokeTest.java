package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Commits real API transactions only against the dedicated local snapshot. */
@EnabledIfEnvironmentVariable(named="SPD_COMMIT_CHECK", matches="ispd_commitcheck")
class BusinessCommitSmokeTest extends BusinessWriteScenarios {
    private static final String URL = "jdbc:mysql://127.0.0.1:34317/ispd_commitcheck?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false";
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> URL);
        props.add("spring.datasource.username", () -> System.getenv("SPD_DB_USERNAME"));
        props.add("spring.datasource.password", () -> System.getenv("SPD_DB_PASSWORD"));
    }

    @Override int expectedVersion() { return 133; }

    @Override void checkDatabase() {
        assertEquals("ispd_commitcheck",db.queryForObject("select database()",String.class));
        assertEquals(34317,count("select @@port"));
        assertEquals(1,count("select @@autocommit"));
        // Only the assertion client changes. Each read opens a fresh physical connection.
        db = new JdbcTemplate(new DriverManagerDataSource(URL,
                System.getenv("SPD_DB_USERNAME"),System.getenv("SPD_DB_PASSWORD")));
    }
}
