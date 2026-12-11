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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class S3Downloads {
    private static final int MAX_FILES = 100000;

    private S3Downloads() {
    }

    @NotNull
    public static Path destination(@NotNull Path root, @NotNull String prefix, @NotNull String key) throws DBException {
        if (!key.startsWith(prefix) || !prefix.isEmpty() && !prefix.endsWith("/")) {
            throw new DBException("Object is outside the selected S3 folder");
        }
        Path result = root.toAbsolutePath().normalize();
        for (String part : key.substring(prefix.length()).split("/", -1)) {
            String stem = part.split("\\.", 2)[0].stripTrailing().toUpperCase(Locale.ROOT);
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.endsWith(".") || part.endsWith(" ")
                || part.chars().anyMatch(c -> c < 32 || "<>:\"\\|?*".indexOf(c) >= 0)
                || stem.matches("CON|PRN|AUX|NUL|COM[1-9\\u00b9\\u00b2\\u00b3]|LPT[1-9\\u00b9\\u00b2\\u00b3]")
            ) {
                throw new DBException("An S3 object name cannot be safely represented as a local file");
            }
            result = result.resolve(part);
        }
        if (!result.normalize().startsWith(root.toAbsolutePath().normalize())) {
            throw new DBException("Invalid S3 download destination");
        }
        return result;
    }

    @NotNull
    public static Path folder(
        @NotNull DBRProgressMonitor monitor, @NotNull S3Client client, @NotNull String bucket,
        @NotNull String prefix, @NotNull Path parent, @NotNull String name
    ) throws DBException {
        Path target = destination(parent, "", name);
        if (Files.exists(target)) {
            throw new DBException("The destination folder already exists. Choose a different destination.");
        }
        List<S3Client.Entry> entries = new ArrayList<>();
        Set<String> tokens = new HashSet<>();
        String token = "";
        do {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            S3Client.Page page = client.listRecursive(monitor, bucket, prefix, token);
            for (S3Client.Entry entry : page.entries()) {
                entries.add(entry);
                if (entries.size() > MAX_FILES) {
                    throw new DBException("Folder has more than 100000 entries. Select a smaller folder.");
                }
            }
            token = page.continuationToken();
            if (!token.isEmpty() && !tokens.add(token)) {
                throw new DBException("S3 repeated a continuation token");
            }
        } while (!token.isEmpty());
        Set<String> files = new HashSet<>();
        Set<String> directories = new HashSet<>();
        Map<String, String> spellings = new HashMap<>();
        for (S3Client.Entry entry : entries) {
            Path file = destination(target, prefix, localKey(entry));
            String lower = file.toString().toLowerCase(Locale.ROOT);
            if (entry.directory()) {
                directories.add(lower);
            } else if (!files.add(lower)) {
                throw new DBException("S3 contains duplicate local filenames");
            }
            for (Path path = file; path != null && path.startsWith(target); path = path.getParent()) {
                String normalized = path.toString().toLowerCase(Locale.ROOT);
                String previous = spellings.putIfAbsent(normalized, path.toString());
                if (previous != null && !previous.equals(path.toString())) {
                    throw new DBException("S3 contains object names that collide on the local filesystem");
                }
                if (!path.equals(file)) {
                    directories.add(normalized);
                }
            }
        }
        if (files.stream().anyMatch(directories::contains)) {
            throw new DBException("S3 contains conflicting file and directory names");
        }
        Path stage;
        try {
            stage = Files.createTempDirectory(parent, ".dbeaver-s3-download-");
        } catch (IOException e) {
            throw new DBException("Cannot create the download folder", e);
        }
        monitor.beginTask("Download S3 folder", entries.size());
        try {
            for (S3Client.Entry entry : entries) {
                if (monitor.isCanceled()) {
                    throw new OperationCanceledException();
                }
                Path path = destination(stage, prefix, localKey(entry));
                if (entry.directory()) {
                    Files.createDirectories(path);
                } else {
                    Files.createDirectories(path.getParent());
                    client.downloadTo(monitor, bucket, entry.key(), path, false);
                }
                monitor.worked(1);
            }
            Files.move(stage, target);
            return target;
        } catch (IOException | DBException | OperationCanceledException e) {
            throw new DBException("Folder download did not complete. Partial files remain in: " + stage, e);
        } finally {
            monitor.done();
        }
    }

    @NotNull
    private static String localKey(@NotNull S3Client.Entry entry) {
        return entry.directory() && entry.key().endsWith("/")
            ? entry.key().substring(0, entry.key().length() - 1) : entry.key();
    }
}
