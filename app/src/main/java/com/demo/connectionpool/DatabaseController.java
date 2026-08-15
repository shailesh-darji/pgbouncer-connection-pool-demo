package com.demo.connectionpool;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class DatabaseController {

    private final JdbcTemplate jdbcTemplate;

    public DatabaseController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);

        return Map.of(
                "status", "UP",
                "database", result != null && result == 1 ? "UP" : "DOWN"
        );
    }

    @GetMapping("/api/db-test")
    public Map<String, Object> databaseTest() {

        long start = System.currentTimeMillis();

        // Intentionally hold a DB connection for ~5 seconds.
        jdbcTemplate.execute("SELECT pg_sleep(5)");

        long duration = System.currentTimeMillis() - start;

        return Map.of(
                "status", "success",
                "durationMs", duration,
                "message", "Database connection was held for approximately 5 seconds"
        );
    }
}
