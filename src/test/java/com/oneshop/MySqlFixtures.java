package com.oneshop;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

final class MySqlFixtures {
    private MySqlFixtures() { }

    // Connector/J reports ER_CHECK_CONSTRAINT_VIOLATED as HY000, outside SQLState class 23.
    static boolean isCheckViolation(Throwable failure) {
        return org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure)
                instanceof java.sql.SQLException sql && sql.getErrorCode() == 3819;
    }

    static long insert(JdbcTemplate jdbc, String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    static Map<String, Long> checksums(JdbcTemplate jdbc) {
        var tables = jdbc.queryForList("""
                select table_name from information_schema.tables
                where table_schema=database() and table_type='BASE TABLE' order by table_name
                """, String.class);
        String names = tables.stream().map(t -> "`" + t.replace("`", "``") + "`").collect(Collectors.joining(","));
        Map<String, Long> result = new LinkedHashMap<>();
        jdbc.query("checksum table " + names, rs -> {
            long checksum = rs.getLong(2);
            if (rs.wasNull()) throw new IllegalStateException("Checksum unavailable for " + rs.getString(1));
            result.put(rs.getString(1), checksum);
        });
        return result;
    }
}
