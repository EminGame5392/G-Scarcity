// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import xyz.gortex.gmcplugins.core.data.DatabaseDefinition;
import xyz.gortex.gmcplugins.core.data.DatabaseSession;
import xyz.gortex.gmcplugins.core.data.MigrationScript;
import xyz.gortex.gmcplugins.core.data.SqlDialect;

final class NetworkQuotaStorage {
    static final Duration REQUEST_RETRY = Duration.ofSeconds(30);
    static DatabaseDefinition definition(String profile) {
        Map<SqlDialect, String> scripts = new EnumMap<>(SqlDialect.class);
        scripts.put(SqlDialect.POSTGRESQL, schema(""));
        String innodb = schema(" ENGINE=InnoDB");
        scripts.put(SqlDialect.MYSQL, innodb);
        scripts.put(SqlDialect.MARIADB, innodb);
        return DatabaseDefinition.builder("gscarcity").profile(profile)
                .migration(1, "Резервирование сетевых квот", MigrationScript.perDialect(scripts))
                .build();
    }

    private static String schema(String engine) {
        return "CREATE TABLE gscarcity_quota_policy (quota_key VARCHAR(100) PRIMARY KEY,"
                + " unit_limit INTEGER NOT NULL, quota_window VARCHAR(150) NOT NULL)" + engine + ";"
                + "CREATE TABLE gscarcity_quota_lock (lock_id INTEGER PRIMARY KEY)" + engine + ";"
                + "INSERT INTO gscarcity_quota_lock (lock_id) VALUES (1);"
                + "CREATE TABLE gscarcity_quota_reservation (request_id VARCHAR(36) PRIMARY KEY,"
                + " quota_key VARCHAR(100) NOT NULL, units INTEGER NOT NULL,"
                + " usable_until_ms BIGINT NOT NULL, expires_ms BIGINT NOT NULL)"
                + engine + ";"
                + "CREATE INDEX gscarcity_quota_expiry ON gscarcity_quota_reservation (quota_key, expires_ms)";
    }

    static Grant reserve(DatabaseSession db, UUID request, String key, int limit, int batch, int minimum,
                         NetworkQuotaWindow window, Duration lease) throws SQLException {
        String lock = db.table("quota_lock");
        String policies = db.table("quota_policy");
        String reservations = db.table("quota_reservation");
        try (Statement query = db.connection().createStatement();
             ResultSet row = query.executeQuery("SELECT lock_id FROM " + lock + " WHERE lock_id = 1 FOR UPDATE")) {
            if (!row.next()) {
                throw new SQLException("Отсутствует блокировка реестра квот.");
            }
        }
        verifyPolicy(db, policies, key, limit, window.id());
        long now = databaseTime(db);
        Grant acknowledged = acknowledged(db, reservations, request, key, now);
        if (acknowledged != null) {
            return acknowledged;
        }
        long usable = window.usableMillis(now, lease.toMillis());
        if (usable <= 0) {
            return Grant.EMPTY;
        }
        try (PreparedStatement prune = db.connection().prepareStatement(
                "DELETE FROM " + reservations + " WHERE quota_key = ? AND expires_ms <= ?")) {
            prune.setString(1, key);
            prune.setLong(2, now - REQUEST_RETRY.toMillis());
            prune.executeUpdate();
        }
        long reserved;
        try (PreparedStatement query = db.connection().prepareStatement(
                "SELECT COALESCE(SUM(units), 0) FROM " + reservations + " WHERE quota_key = ? AND expires_ms > ?")) {
            query.setString(1, key);
            query.setLong(2, now);
            try (ResultSet row = query.executeQuery()) {
                row.next();
                reserved = row.getLong(1);
            }
        }
        int units = (int) Math.min(batch, Math.max(0, limit - reserved));
        if (units < minimum) {
            return Grant.EMPTY;
        }
        try (PreparedStatement insert = db.connection().prepareStatement(
                "INSERT INTO " + reservations
                        + " (request_id, quota_key, units, usable_until_ms, expires_ms) VALUES (?, ?, ?, ?, ?)")) {
            insert.setString(1, request.toString());
            insert.setString(2, key);
            insert.setInt(3, units);
            insert.setLong(4, usable == Long.MAX_VALUE ? Long.MAX_VALUE : now + usable);
            insert.setLong(5, window.expiresMillis(now, usable));
            insert.executeUpdate();
        }
        return new Grant(units, usable);
    }

    private static Grant acknowledged(DatabaseSession db, String table, UUID request, String key, long now)
            throws SQLException {
        try (PreparedStatement query = db.connection().prepareStatement(
                "SELECT quota_key, units, usable_until_ms FROM " + table + " WHERE request_id = ?")) {
            query.setString(1, request.toString());
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                if (!key.equals(row.getString(1))) {
                    throw new SQLException("Идентификатор резерва связан с другим правилом.");
                }
                long until = row.getLong(3);
                long remaining = until == Long.MAX_VALUE ? Long.MAX_VALUE : until - now;
                return remaining <= 0 ? Grant.EMPTY : new Grant(row.getInt(2), remaining);
            }
        }
    }

    private static void verifyPolicy(DatabaseSession db, String table, String key, int limit, String window)
            throws SQLException {
        try (PreparedStatement query = db.connection().prepareStatement(
                "SELECT unit_limit, quota_window FROM " + table + " WHERE quota_key = ?")) {
            query.setString(1, key);
            try (ResultSet row = query.executeQuery()) {
                if (row.next()) {
                    if (row.getInt(1) != limit || !row.getString(2).equals(window)) {
                        throw new SQLException("Настройки сетевой квоты расходятся для " + key + ".");
                    }
                    return;
                }
            }
        }
        try (PreparedStatement insert = db.connection().prepareStatement(
                "INSERT INTO " + table + " (quota_key, unit_limit, quota_window) VALUES (?, ?, ?)")) {
            insert.setString(1, key);
            insert.setInt(2, limit);
            insert.setString(3, window);
            insert.executeUpdate();
        }
    }

    private static long databaseTime(DatabaseSession db) throws SQLException {
        String sql = db.dialect() == SqlDialect.POSTGRESQL
                ? "SELECT FLOOR(EXTRACT(EPOCH FROM clock_timestamp()) * 1000)"
                : "SELECT FLOOR(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000)";
        try (Statement query = db.connection().createStatement();
             ResultSet row = query.executeQuery(sql)) {
            row.next();
            return row.getLong(1);
        }
    }

    static final class Grant {
        static final Grant EMPTY = new Grant(0, 0);
        final int units;
        final long usableMillis;

        Grant(int units, long usableMillis) {
            this.units = units;
            this.usableMillis = usableMillis;
        }
    }
}
