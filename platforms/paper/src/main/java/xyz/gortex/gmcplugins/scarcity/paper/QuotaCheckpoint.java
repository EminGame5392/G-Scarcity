// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.scarcity.paper;

import java.io.IOException;
import java.io.BufferedWriter;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import xyz.gortex.gmcplugins.scarcity.common.QuotaLedger;

final class QuotaCheckpoint {
    private static final long MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ROWS = 65_536;

    static <K> List<QuotaLedger.Entry<K>> read(Path file, String window, Function<String, K> resolve)
            throws IOException {
        List<QuotaLedger.Entry<K>> result = new ArrayList<>();
        if (Files.notExists(file)) {
            return result;
        }
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES) {
            throw new IOException("Некорректный файл квот.");
        }
        try (java.io.BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            if (!header(window).equals(reader.readLine())) {
                throw new IOException("Контрольная точка использует другое окно квоты.");
            }
            int rows = 0;
            for (String line; (line = reader.readLine()) != null;) {
                String[] fields = line.split("\t", -1);
                if (++rows > MAX_ROWS || fields.length < 3 || fields.length > 194) {
                    throw new IOException("Некорректная запись квоты.");
                }
                UUID player = UUID.fromString(fields[0]);
                Instant expiry = fields[1].equals("-") ? null : Instant.ofEpochMilli(Long.parseLong(fields[1]));
                Map<K, Integer> amounts = new HashMap<>();
                for (int i = 2; i < fields.length; i++) {
                    String field = fields[i];
                    int separator = field.lastIndexOf('=');
                    if (separator <= 0) {
                        throw new IOException("Некорректный ресурс квоты.");
                    }
                    K key = resolve.apply(field.substring(0, separator));
                    int amount = Integer.parseInt(field.substring(separator + 1));
                    if (amount < 1 || (key != null && amounts.putIfAbsent(key, amount) != null)) {
                        throw new IOException("Некорректное количество квоты.");
                    }
                }
                if (!amounts.isEmpty()) {
                    result.add(new QuotaLedger.Entry<>(player, amounts, expiry));
                }
            }
        } catch (IllegalArgumentException failure) {
            throw new IOException("Повреждена контрольная точка квоты.", failure);
        }
        return result;
    }

    static <K> void write(Path file, String window, List<QuotaLedger.Entry<K>> snapshot, Function<K, String> key)
            throws IOException {
        if (snapshot.size() > MAX_ROWS) {
            throw new IOException("Слишком много записей контрольной точки.");
        }
        Path temp = Files.createTempFile(file.getParent(), "quotas-", ".tmp");
        try {
            try (FileChannel output = FileChannel.open(temp, StandardOpenOption.WRITE);
                 BufferedWriter writer = new BufferedWriter(
                         Channels.newWriter(output, StandardCharsets.UTF_8.newEncoder(), -1))) {
                writer.write(header(window));
                writer.newLine();
                for (QuotaLedger.Entry<K> entry : snapshot) {
                    writer.write(entry.player.toString());
                    writer.write('\t');
                    writer.write(entry.expiresAt == null ? "-" : Long.toString(entry.expiresAt.toEpochMilli()));
                    for (Map.Entry<K, Integer> item : entry.amounts.entrySet()) {
                        writer.write('\t');
                        writer.write(key.apply(item.getKey()));
                        writer.write('=');
                        writer.write(Integer.toString(item.getValue()));
                    }
                    writer.newLine();
                }
                writer.flush();
                output.force(true);
            }
            if (Files.size(temp) > MAX_BYTES) {
                throw new IOException("Контрольная точка превышает 16 МиБ.");
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String header(String window) {
        return "gscarcity-quota-v1\t" + window;
    }
}
