/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ext.duckdb.s3;

import org.eclipse.core.runtime.OperationCanceledException;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.stream.Collectors;

public final class S3Preview {
    public static final int MAX_FILES = 10000;
    public static final int MAX_ROWS = 100000;
    private static final long MAX_CHARACTERS = 32 * 1024 * 1024;

    public enum Format {
        CSV, PARQUET, JSON, JSONL;

        public boolean accepts(@NotNull String key) {
            String lower = key.toLowerCase(Locale.ROOT);
            if (this != PARQUET && lower.endsWith(".gz")) {
                lower = lower.substring(0, lower.length() - 3);
            }
            return lower.endsWith("." + name().toLowerCase(Locale.ROOT)) || this == JSONL && lower.endsWith(".ndjson");
        }
    }

    public record Data(@NotNull List<String> columns, @NotNull List<String[]> rows, boolean hasMore) {
    }

    private S3Preview() {
    }

    @NotNull
    public static List<String> files(
        @NotNull DBRProgressMonitor monitor,
        @NotNull S3Client client,
        @NotNull String bucket,
        @NotNull String key,
        boolean directory,
        @NotNull Format format
    ) throws DBException {
        if (!directory) {
            if (!format.accepts(key)) {
                throw new DBException("Unsupported preview file type");
            }
            return List.of(key);
        }
        List<String> keys = new ArrayList<>();
        String token = "";
        do {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            S3Client.Page page = client.listObjects(monitor, bucket, key, token);
            for (S3Client.Entry entry : page.entries()) {
                // Delimiter-based listing deliberately excludes all subdirectories.
                if (!entry.directory() && entry.key().startsWith(key)
                    && entry.key().indexOf('/', key.length()) < 0 && format.accepts(entry.key())
                ) {
                    keys.add(entry.key());
                    if (keys.size() > MAX_FILES) {
                        throw new DBException("Too many files for a preview (maximum " + MAX_FILES + "). Select a smaller folder.");
                    }
                }
            }
            if (!page.continuationToken().isEmpty() && page.continuationToken().equals(token)) {
                throw new DBException("S3 repeated a continuation token");
            }
            token = page.continuationToken();
        } while (!token.isEmpty());
        if (keys.isEmpty()) {
            throw new DBException("No " + format + " files directly in this folder");
        }
        return List.copyOf(keys);
    }

    @NotNull
    public static String selectSQL(
        @NotNull String bucket,
        @NotNull List<String> keys,
        @NotNull Format format,
        int limit
    ) {
        if (keys.isEmpty() || keys.size() > MAX_FILES || limit < 1 || limit > MAX_ROWS) {
            throw new IllegalArgumentException("Invalid preview size");
        }
        String paths = keys.stream().map(key -> literal("s3://" + bucket + "/" + escapeGlob(key)))
            .collect(Collectors.joining(","));
        String function = switch (format) {
            case PARQUET -> "read_parquet";
            case CSV -> "read_csv";
            case JSON, JSONL -> "read_json";
        };
        return "SELECT * FROM " + function + "([" + paths + "], union_by_name=true, filename=true) LIMIT " + (limit + 1);
    }

    @NotNull
    public static Data read(
        @NotNull DBRProgressMonitor monitor,
        @NotNull Driver driver,
        @NotNull S3Connection settings,
        @NotNull S3Credentials credentials,
        @NotNull String bucket,
        @NotNull List<String> keys,
        @NotNull Format format,
        int limit
    ) throws DBException {
        if (monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
        try (Connection connection = driver.connect("jdbc:duckdb:", new Properties())) {
            if (connection == null) {
                throw new DBException("DuckDB driver did not create a connection");
            }
            try (Statement statement = connection.createStatement()) {
                monitor.startBlock((cancelMonitor, thread) -> {
                    try {
                        statement.cancel();
                    } catch (SQLException e) {
                        throw new DBException("Cannot cancel S3 preview");
                    }
                }, "Read-only S3 preview");
                try {
                    loadHttpfs(statement);
                    if (monitor.isCanceled()) {
                        throw new OperationCanceledException();
                    }
                    // Raw JDBC intentionally keeps credentials out of DBeaver SQL history and query logging.
                    String secret = "CREATE SECRET s3_preview (TYPE s3, KEY_ID " + literal(credentials.accessKey())
                        + ", SECRET " + literal(credentials.secretKey()) + ", REGION " + literal(settings.region())
                        + (credentials.sessionToken().isEmpty() ? "" : ", SESSION_TOKEN " + literal(credentials.sessionToken()))
                        + ", SCOPE " + literal("s3://" + bucket + "/") + ")";
                    try {
                        statement.execute(secret);
                    } catch (SQLException e) {
                        // Parser diagnostics may include the complete CREATE SECRET statement.
                        throw new DBException("Cannot configure temporary S3 credentials in DuckDB");
                    }
                    if (monitor.isCanceled()) {
                        throw new OperationCanceledException();
                    }
                    try (ResultSet result = statement.executeQuery(selectSQL(bucket, keys, format, limit))) {
                        return readRows(monitor, result, limit);
                    }
                } finally {
                    monitor.endBlock();
                }
            }
        } catch (SQLException e) {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            throw new DBException(credentials.redact("Cannot read S3 preview: " + e.getMessage()));
        }
    }

    @NotNull
    static Data readRows(@NotNull DBRProgressMonitor monitor, @NotNull ResultSet result, int limit)
        throws SQLException, DBException {
        if (limit < 1 || limit > MAX_ROWS) {
            throw new DBException("Invalid preview row limit");
        }
        ResultSetMetaData metadata = result.getMetaData();
        if (metadata.getColumnCount() > 1024) {
            throw new DBException("Preview has too many columns (maximum 1024)");
        }
        List<String> columns = new ArrayList<>();
        for (int i = 1; i <= metadata.getColumnCount(); i++) {
            columns.add(metadata.getColumnLabel(i));
        }
        List<String[]> rows = new ArrayList<>();
        long characters = 0;
        while (result.next()) {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            if (rows.size() == limit) {
                return new Data(List.copyOf(columns), List.copyOf(rows), true);
            }
            String[] row = new String[columns.size()];
            for (int i = 0; i < row.length; i++) {
                row[i] = result.getString(i + 1);
                characters += row[i] == null ? 0 : row[i].length();
            }
            if (characters > MAX_CHARACTERS) {
                throw new DBException("Preview data is too large. Reduce the row limit.");
            }
            rows.add(row);
        }
        return new Data(List.copyOf(columns), List.copyOf(rows), false);
    }

    @NotNull
    static String literal(@NotNull String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static void loadHttpfs(@NotNull Statement statement) throws SQLException {
        loadExtension(statement, "httpfs");
    }

    static void loadExtension(@NotNull Statement statement, @NotNull String extension) throws SQLException {
        if (!extension.equals("httpfs") && !extension.equals("excel")) {
            throw new IllegalArgumentException("Unsupported S3 preview extension");
        }
        Connection connection = statement.getConnection();
        try (Statement loader = connection.createStatement()) {
            loader.execute("LOAD " + extension);
        } catch (SQLException e) {
            String message = e.getMessage();
            if (message == null || !message.contains("Extension \"") || !message.contains(extension) || !message.contains("not found.")) {
                throw e;
            }
            // Reinstalling a loaded native extension can fail on Windows while another preview is open.
            // DuckDB closes a statement after a failed execution, so retries need fresh statements.
            try (Statement installer = connection.createStatement()) {
                installer.execute("INSTALL " + extension + " FROM 'https://extensions.duckdb.org'");
            }
            try (Statement loader = connection.createStatement()) {
                loader.execute("LOAD " + extension);
            }
        }
    }

    @NotNull
    private static String escapeGlob(@NotNull String key) {
        StringBuilder result = new StringBuilder();
        for (char c : key.toCharArray()) {
            result.append(switch (c) {
                case '*' -> "[*]";
                case '?' -> "[?]";
                case '[' -> "[[]";
                case ']' -> "[]]";
                default -> String.valueOf(c);
            });
        }
        return result.toString();
    }
}
