// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import xyz.gortex.gmcplugins.core.data.DatabaseSession;
import xyz.gortex.gmcplugins.core.data.SqlDialect;

class NetworkQuotaStorageTest {
    private static final String KEY = "quotas:IRON_ORE";
    private static final Duration LEASE = Duration.ofSeconds(5);

    @Test
    void locksBeforeReadingAndIssuesOnlyConfirmedRemainingUnits() throws Exception {
        Fixture db = new Fixture(SqlDialect.POSTGRESQL);
        NetworkQuotaWindow window = window("permanent", "day");
        assertGrant(db, window, 8, 8);
        assertGrant(db, window, 8, 2);
        assertGrant(db, window, 1, 0);
        assertEquals(10, db.reserved);
        assertEquals(Long.MAX_VALUE, db.expiry);
        assertThrows(SQLException.class, () -> NetworkQuotaStorage.reserve(
                db, UUID.randomUUID(), KEY, 20, 1, 1, window, LEASE));
        db.lockRow = false;
        assertThrows(SQLException.class, () -> assertGrant(db, window, 1, 0));
    }

    @Test
    void retriesAnAcknowledgedRequestWithoutAllocatingAgain() throws Exception {
        Fixture db = new Fixture(SqlDialect.POSTGRESQL);
        NetworkQuotaWindow window = window("rolling", "day");
        UUID request = UUID.randomUUID();
        NetworkQuotaStorage.Grant first = NetworkQuotaStorage.reserve(db, request, KEY, 10, 4, 1, window, LEASE);
        db.now += 1_000;
        NetworkQuotaStorage.Grant retry = NetworkQuotaStorage.reserve(db, request, KEY, 10, 4, 1, window, LEASE);
        assertEquals(first.units, retry.units);
        assertEquals(4_000, retry.usableMillis);
        assertEquals(4, db.reserved);
        db.now += 4_000;
        assertEquals(0, NetworkQuotaStorage.reserve(db, request, KEY, 10, 4, 1, window, LEASE).units);
        assertEquals(4, db.reserved);
    }

    @Test
    void checksEngineAndCalendarAndRollingBoundaries() throws Exception {
        assertMigration(SqlDialect.MYSQL);
        assertMigration(SqlDialect.MARIADB);
        assertMigration(SqlDialect.POSTGRESQL);
        assertFalse(NetworkQuotaStorage.definition("default").migrations().get(0)
                .script().sqlFor(SqlDialect.SQLITE).isPresent());
        Fixture db = new Fixture(SqlDialect.MARIADB);
        NetworkQuotaWindow rolling = window("rolling", "day");
        assertGrant(db, rolling, 1, 1);
        assertEquals(db.now + 5_000 + 60_000 + 1_000, db.expiry);
        NetworkQuotaWindow day = window("calendar", "day");
        NetworkQuotaWindow week = window("calendar", "week");
        NetworkQuotaWindow month = window("calendar", "month");
        assertEquals("calendar:month:UTC", month.id());
        assertEquals(Instant.parse("2026-12-02T00:00:00Z").toEpochMilli(), day.expiresMillis(db.now, 0));
        assertEquals(Instant.parse("2026-12-07T00:00:00Z").toEpochMilli(), week.expiresMillis(db.now, 0));
        assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), month.expiresMillis(db.now, 0));
        Fixture boundary = new Fixture(SqlDialect.MYSQL);
        boundary.now = day.expiresMillis(db.now, 0) - 500;
        assertGrant(boundary, day, 1, 0);
    }

    private static void assertGrant(Fixture db, NetworkQuotaWindow window, int batch, int expected) throws SQLException {
        db.calls.clear();
        NetworkQuotaStorage.Grant grant = NetworkQuotaStorage.reserve(
                db, UUID.randomUUID(), KEY, 10, batch, 1, window, LEASE);
        assertEquals(expected, grant.units);
        assertTrue(db.calls.get(0).endsWith("FOR UPDATE"));
    }

    private static void assertMigration(SqlDialect dialect) {
        String sql = NetworkQuotaStorage.definition("default").migrations().get(0).script().sqlFor(dialect).get();
        assertEquals(dialect == SqlDialect.POSTGRESQL, !sql.contains("ENGINE=InnoDB"));
        assertTrue(sql.contains("VALUES (1);"));
    }

    private static NetworkQuotaWindow window(String mode, String period) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("window.mode", mode);
        yaml.set("window.calendar-period", period);
        yaml.set("window.rolling-seconds", 60);
        return NetworkQuotaWindow.read(yaml);
    }

    private static final class Fixture implements DatabaseSession {
        final SqlDialect dialect;
        final List<String> calls = new ArrayList<>();
        long now = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli();
        long expiry;
        int reserved;
        int limit;
        String window;
        boolean lockRow = true;
        final Map<String, Map<Integer, Object>> reservations = new HashMap<>();

        Fixture(SqlDialect dialect) {
            this.dialect = dialect;
        }

        @Override public SqlDialect dialect() { return dialect; }
        @Override public String table(String name) { return "gscarcity_" + name; }

        @Override
        public Connection connection() {
            return proxy(Connection.class, (unused, method, args) -> {
                if (method.getName().equals("createStatement")) {
                    return proxy(Statement.class, (statement, operation, parameters) -> {
                        if ("close".equals(operation.getName())) {
                            return null;
                        }
                        String sql = (String) parameters[0];
                        calls.add(sql);
                        return sql.endsWith("FOR UPDATE") ? row(lockRow, 1, null) : row(true, now, null);
                    });
                }
                return prepared((String) args[0]);
            });
        }

        private PreparedStatement prepared(String sql) {
            calls.add(sql);
            Map<Integer, Object> values = new HashMap<>();
            return proxy(PreparedStatement.class, (unused, method, args) -> {
                switch (method.getName()) {
                    case "setString":
                    case "setLong":
                    case "setInt":
                        values.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        if (sql.contains("SUM(")) {
                            return row(true, reserved, null);
                        }
                        if (sql.contains("usable_until_ms")) {
                            Map<Integer, Object> match = reservations.get(values.get(1));
                            return proxy(ResultSet.class, (unusedRow, operation, parameters) -> {
                                switch (operation.getName()) {
                                    case "next": return match != null;
                                    case "getString": return match.get(2);
                                    case "getInt": return match.get(3);
                                    case "getLong": return match.get(4);
                                    case "close": return null;
                                    default: throw new AssertionError(operation);
                                }
                            });
                        }
                        return row(window != null, limit, window);
                    case "executeUpdate":
                        if (sql.startsWith("INSERT") && sql.contains("_policy")) {
                            limit = (Integer) values.get(2);
                            window = (String) values.get(3);
                        } else if (sql.startsWith("INSERT")) {
                            reserved += (Integer) values.get(3);
                            expiry = (Long) values.get(5);
                            reservations.put((String) values.get(1), new HashMap<>(values));
                        }
                        return 1;
                    case "close": return null;
                    default: throw new AssertionError(method);
                }
            });
        }
    }

    private static ResultSet row(boolean present, long number, String text) {
        return proxy(ResultSet.class, (unused, method, args) -> {
            switch (method.getName()) {
                case "next": return present;
                case "getLong": return number;
                case "getInt": return (int) number;
                case "getString": return text;
                case "close": return null;
                default: throw new AssertionError(method);
            }
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}
