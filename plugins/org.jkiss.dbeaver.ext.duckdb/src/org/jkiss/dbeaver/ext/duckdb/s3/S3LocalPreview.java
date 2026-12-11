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
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipFile;

public final class S3LocalPreview {
    public enum Kind {
        EXCEL, SQLITE, DUCKDB;

        @Nullable
        public static Kind detect(@NotNull String key) {
            String lower = key.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".xlsx")) {
                return EXCEL;
            }
            if (lower.endsWith(".sqlite") || lower.endsWith(".sqlite3") || lower.endsWith(".db") || lower.endsWith(".db3")) {
                return SQLITE;
            }
            return lower.endsWith(".duckdb") || lower.endsWith(".ddb") ? DUCKDB : null;
        }
    }

    public record Table(@NotNull String schema, @NotNull String name) {
        @Override
        @NotNull
        public String toString() {
            return schema.isEmpty() ? name : schema + "." + name;
        }
    }

    private S3LocalPreview() {
    }

    @NotNull
    public static List<Table> tables(
        @NotNull DBRProgressMonitor monitor, @Nullable Driver driver, @NotNull Path file, @NotNull Kind kind
    ) throws DBException {
        if (monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
        if (kind == Kind.EXCEL) {
            try (ZipFile zip = new ZipFile(file.toFile())) {
                long uncompressed = 0;
                int count = 0;
                var archiveEntries = zip.entries();
                while (archiveEntries.hasMoreElements()) {
                    var item = archiveEntries.nextElement();
                    if (item.getSize() < 0 || item.getSize() > S3Client.MAX_DOWNLOAD_BYTES - uncompressed || ++count > 10000) {
                        throw new DBException("XLSX archive exceeds the safe preview size (128 MiB / 10000 entries)");
                    }
                    uncompressed += item.getSize();
                }
                var entry = zip.getEntry("xl/workbook.xml");
                if (entry == null) {
                    throw new DBException("The file is not an XLSX workbook");
                }
                byte[] bytes;
                try (var input = zip.getInputStream(entry)) {
                    bytes = input.readNBytes((int) S3Client.MAX_TEXT_BYTES + 1);
                }
                if (bytes.length > S3Client.MAX_TEXT_BYTES) {
                    throw new DBException("XLSX workbook metadata is too large");
                }
                var sheets = S3TextPreview.parseXml(new String(bytes, StandardCharsets.UTF_8)).getElementsByTagNameNS("*", "sheet");
                if (sheets.getLength() > 10000) {
                    throw new DBException("Too many workbook sheets");
                }
                List<Table> tables = new ArrayList<>();
                for (int i = 0; i < sheets.getLength(); i++) {
                    if (sheets.item(i).getAttributes().getNamedItem("name") == null) {
                        throw new DBException("XLSX sheet has no name");
                    }
                    tables.add(new Table("", sheets.item(i).getAttributes().getNamedItem("name").getNodeValue()));
                }
                return List.copyOf(tables);
            } catch (IOException | SAXException e) {
                throw new DBException("Cannot read XLSX workbook metadata");
            }
        }
        try (Connection connection = connect(driver, file, kind)) {
            List<Table> tables = new ArrayList<>();
            try (ResultSet result = connection.getMetaData().getTables(null, null, "%", new String[]{"TABLE", "BASE TABLE"})) {
                while (result.next()) {
                    if (monitor.isCanceled()) {
                        throw new OperationCanceledException();
                    }
                    String schema = result.getString("TABLE_SCHEM");
                    String name = result.getString("TABLE_NAME");
                    if (!name.startsWith("sqlite_")) {
                        tables.add(new Table(schema == null ? "" : schema, name));
                    }
                    if (tables.size() > 10000) {
                        throw new DBException("Too many database tables");
                    }
                }
            }
            return List.copyOf(tables);
        } catch (SQLException e) {
            throw new DBException("Cannot list tables. Check that the object is a standalone " + kind + " database.");
        }
    }

    @NotNull
    public static S3Preview.Data read(
        @NotNull DBRProgressMonitor monitor, @NotNull Driver driver, @NotNull Path file,
        @NotNull Kind kind, @NotNull Table table, int limit
    ) throws DBException {
        if (limit < 1 || limit > S3Preview.MAX_ROWS) {
            throw new DBException("Invalid preview row limit");
        }
        if (monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
        try (Connection connection = connect(driver, file, kind); Statement statement = connection.createStatement()) {
            monitor.startBlock((cancelMonitor, thread) -> {
                try {
                    statement.cancel();
                } catch (SQLException e) {
                    throw new DBException("Cannot cancel the file preview", e);
                }
            }, "Read-only file preview");
            try {
                String source;
                if (kind == Kind.EXCEL) {
                    if (!tables(monitor, null, file, kind).contains(table)) {
                        throw new DBException("The selected XLSX sheet no longer exists. Refresh the workbook.");
                    }
                    S3Preview.loadExtension(statement, "excel");
                    source = "read_xlsx(" + S3Preview.literal(file.toString()) + ", sheet="
                        + S3Preview.literal(table.name()) + ", header=true, all_varchar=true)";
                } else {
                    // Never execute stored views or macros from an untrusted database file.
                    if (!tables(monitor, driver, file, kind).contains(table)) {
                        throw new DBException("The selected base table no longer exists. Refresh the database file.");
                    }
                    source = (table.schema().isEmpty() ? "" : identifier(table.schema()) + ".") + identifier(table.name());
                }
                try (ResultSet result = statement.executeQuery("SELECT * FROM " + source + " LIMIT " + (limit + 1))) {
                    return S3Preview.readRows(monitor, result, limit);
                }
            } finally {
                monitor.endBlock();
            }
        } catch (SQLException e) {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            throw new DBException("Cannot read " + kind + " preview. Check the file format and selected table or sheet.");
        }
    }

    @NotNull
    private static Connection connect(@Nullable Driver driver, @NotNull Path file, @NotNull Kind kind)
        throws SQLException, DBException {
        if (driver == null) {
            throw new DBException("The file preview JDBC driver is unavailable");
        }
        Properties properties = new Properties();
        String url;
        if (kind == Kind.SQLITE) {
            properties.setProperty("open_mode", "1");
            properties.setProperty("enable_load_extension", "false");
            url = "jdbc:sqlite:" + file.toAbsolutePath();
        } else {
            properties.setProperty("memory_limit", "256MB");
            properties.setProperty("max_temp_directory_size", "0B");
            properties.setProperty("threads", "2");
            if (kind == Kind.DUCKDB) {
                properties.setProperty("duckdb.read_only", "true");
                properties.setProperty("enable_external_access", "false");
                properties.setProperty("autoinstall_known_extensions", "false");
                properties.setProperty("autoload_known_extensions", "false");
            }
            url = "jdbc:duckdb:" + (kind == Kind.DUCKDB ? file.toAbsolutePath() : "");
        }
        Connection connection = driver.connect(url, properties);
        if (connection == null) {
            throw new DBException("The file preview JDBC driver did not create a connection");
        }
        return connection;
    }

    @NotNull
    private static String identifier(@NotNull String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
