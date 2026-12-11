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

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

public class S3ExpandedPreviewTest extends DBeaverUnitTest {
    @Test
    void formatsJsonAndXmlAndKeepsInvalidInputVisible() throws Exception {
        var json = text("{\"a\":[1,2],\"b\":\"x\"}", "data.json");
        assertEquals(S3TextPreview.Kind.JSON, json.kind());
        assertTrue(json.text().contains("\n"));
        assertFalse(json.invalidSyntax());
        var xml = text("<root><a>1</a></root>", "data.xml");
        assertEquals(S3TextPreview.Kind.XML, xml.kind());
        assertTrue(xml.text().contains("\n"));
        var invalid = text("{\"unfinished\":", "data.json");
        assertTrue(invalid.invalidSyntax());
        assertEquals("{\"unfinished\":", invalid.text());
        assertEquals(S3TextPreview.Kind.JSONL, text("{\"a\":1}\n{\"a\":2}", "data.ndjson").kind());
    }

    @Test
    void rejectsExternalEntitiesAndDeepJsonWithoutReadingExternalResources() throws Exception {
        var xml = text("<!DOCTYPE root [<!ENTITY x SYSTEM \"file:///not-to-be-read\">]><root>&x;</root>", "data.xml");
        assertTrue(xml.invalidSyntax());
        assertTrue(xml.text().contains("&x;"));
        assertThrows(DBException.class, () -> text("[".repeat(129) + "0" + "]".repeat(129), "data.json"));
    }

    @Test
    void detectsBinaryAndUtf16WithoutReplacingInvalidBytes() throws Exception {
        assertTrue(S3TextPreview.decode(new byte[]{1, 0, 3}, "binary").binary());
        assertTrue(S3TextPreview.decode(new byte[]{(byte) 0xff, 5, 6}, "binary").binary());
        byte[] body = "hello".getBytes(StandardCharsets.UTF_16LE);
        byte[] bom = new byte[body.length + 2];
        bom[0] = (byte) 0xff;
        bom[1] = (byte) 0xfe;
        System.arraycopy(body, 0, bom, 2, body.length);
        assertEquals("hello", S3TextPreview.decode(bom, "file.txt").text());
    }

    @Test
    void readsNamespacedXlsxSheetsWithoutRunningFormulas(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("book.xlsx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write(("<x:workbook xmlns:x=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<x:sheets><x:sheet name=\"A &amp; B\"/></x:sheets></x:workbook>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertEquals(List.of(new S3LocalPreview.Table("", "A & B")),
            S3LocalPreview.tables(new VoidProgressMonitor(), null, file, S3LocalPreview.Kind.EXCEL));
    }

    @Test
    void boundsDownloadsAndUsesExactKeysAndConditionalRanges() throws Exception {
        FakeClient client = new FakeClient(Map.of("a+?%.txt", "hello"));
        Path temporary;
        try (S3Client.Download download = client.download(new VoidProgressMonitor(), "example-bucket", "a+?%.txt", 5)) {
            temporary = download.file();
            assertEquals("hello", Files.readString(temporary));
            assertTrue(client.calls.getLast().containsAll(List.of("--key", "a+?%.txt", "--if-match", "test-etag",
                "--range", "bytes=0-4")));
        }
        assertFalse(Files.exists(temporary));
        client.calls.clear();
        assertThrows(DBException.class, () -> client.download(new VoidProgressMonitor(), "example-bucket", "a+?%.txt", 4));
        assertEquals(1, client.calls.size());
    }

    @Test
    void recursiveDownloadPreservesHierarchyAndNeverOverwrites(@TempDir Path directory) throws Exception {
        FakeClient client = new FakeClient(Map.of("data/a.txt", "a", "data/nested/b.txt", "b", "data/empty/", ""));
        Path folder = S3Downloads.folder(new VoidProgressMonitor(), client, "example-bucket", "data/", directory, "data");
        assertEquals("a", Files.readString(folder.resolve("a.txt")));
        assertEquals("b", Files.readString(folder.resolve("nested").resolve("b.txt")));
        assertTrue(Files.isDirectory(folder.resolve("empty")));
        assertThrows(DBException.class,
            () -> S3Downloads.folder(new VoidProgressMonitor(), client, "example-bucket", "data/", directory, "data"));
        Path existing = directory.resolve("existing.txt");
        Files.writeString(existing, "original");
        assertThrows(DBException.class, () -> client.downloadTo(new VoidProgressMonitor(), "example-bucket", "data/a.txt", existing, false));
        assertEquals("original", Files.readString(existing));
    }

    @Test
    void recursiveDownloadFollowsAllPages(@TempDir Path directory) throws Exception {
        FakeClient client = new FakeClient(Map.of("data/a.txt", "a", "data/nested/b.txt", "b")) {
            @Override
            @NotNull
            public Page listRecursive(@NotNull DBRProgressMonitor monitor, @NotNull String bucket,
                @NotNull String prefix, @NotNull String token) {
                return token.isEmpty() ? new Page(List.of(new Entry("data/a.txt", false, 1)), "next")
                    : new Page(List.of(new Entry("data/nested/b.txt", false, 1)), "");
            }
        };
        Path folder = S3Downloads.folder(new VoidProgressMonitor(), client, "example-bucket", "data/", directory, "data");
        assertEquals("b", Files.readString(folder.resolve("nested").resolve("b.txt")));
    }

    @Test
    void cancellationReportsPartialFolderWithoutClaimingCompletion(@TempDir Path directory) throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        VoidProgressMonitor monitor = new VoidProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return cancelled.get();
            }
        };
        Map<String, String> objects = new LinkedHashMap<>();
        objects.put("data/a.txt", "a");
        objects.put("data/b.txt", "b");
        FakeClient client = new FakeClient(objects) {
            @Override
            public void downloadTo(@NotNull DBRProgressMonitor progress, @NotNull String bucket, @NotNull String key,
                @NotNull Path destination, boolean replace) throws DBException {
                super.downloadTo(progress, bucket, key, destination, replace);
                cancelled.set(true);
            }
        };
        DBException exception = assertThrows(DBException.class,
            () -> S3Downloads.folder(monitor, client, "example-bucket", "data/", directory, "result"));
        assertTrue(exception.getMessage().contains("Partial files remain"));
        assertFalse(Files.exists(directory.resolve("result")));
        try (var files = Files.list(directory)) {
            Path partial = files.findFirst().orElseThrow();
            assertEquals("a", Files.readString(partial.resolve("a.txt")));
            assertFalse(Files.exists(partial.resolve("b.txt")));
        }
    }

    @Test
    void incompleteDownloadNeverReplacesTheExistingFile(@TempDir Path directory) throws Exception {
        Path existing = directory.resolve("existing.txt");
        Files.writeString(existing, "original");
        FakeClient client = new FakeClient(Map.of("file", "hello")) {
            @Override
            @NotNull
            protected String execute(@NotNull DBRProgressMonitor monitor, @NotNull List<String> arguments, @NotNull Duration timeout)
                throws DBException {
                if (arguments.get(1).equals("get-object")) {
                    try {
                        Files.writeString(Path.of(arguments.getLast()), "x");
                        return "{}";
                    } catch (IOException e) {
                        throw new DBException("Cannot create synthetic data", e);
                    }
                }
                return super.execute(monitor, arguments, timeout);
            }
        };
        assertThrows(DBException.class, () -> client.downloadTo(new VoidProgressMonitor(), "example-bucket", "file", existing, true));
        assertEquals("original", Files.readString(existing));
    }

    @Test
    void rejectsTraversalAndWindowsNameCollisionsBeforeDownloading(@TempDir Path directory) throws Exception {
        for (String key : List.of("data/../outside", "data/C:/outside", "data/a\\b", "data/NUL.txt", "data/file.",
            "data//file", "outside/file")) {
            assertThrows(DBException.class, () -> S3Downloads.destination(directory, "data/", key), key);
        }
        FakeClient collision = new FakeClient(Map.of("data/A.txt", "a", "data/a.txt", "b"));
        assertThrows(DBException.class, () -> S3Downloads.folder(new VoidProgressMonitor(), collision,
            "example-bucket", "data/", directory, "result"));
        assertTrue(collision.calls.isEmpty());
    }

    @NotNull
    private static S3TextPreview.Content text(String value, String key) throws DBException {
        return S3TextPreview.decode(value.getBytes(StandardCharsets.UTF_8), key);
    }

    private static class FakeClient extends S3Client {
        private final Map<String, String> objects;
        private final List<List<String>> calls = new ArrayList<>();

        private FakeClient(Map<String, String> objects) {
            super(new S3Connection("test", "Test", "eu-west-1", "test", "", true), null);
            this.objects = objects;
        }

        @Override
        @NotNull
        public Page listRecursive(@NotNull DBRProgressMonitor monitor, @NotNull String bucket,
            @NotNull String prefix, @NotNull String token) {
            return new Page(objects.entrySet().stream()
                .map(item -> new Entry(item.getKey(), item.getKey().endsWith("/"), item.getValue().length())).toList(), "");
        }

        @Override
        @NotNull
        protected String execute(@NotNull DBRProgressMonitor monitor, @NotNull List<String> arguments, @NotNull Duration timeout)
            throws DBException {
            calls.add(List.copyOf(arguments));
            String content = objects.get(arguments.get(arguments.indexOf("--key") + 1));
            if (arguments.get(1).equals("head-object")) {
                return "{\"ContentLength\":" + content.length() + ",\"ETag\":\"test-etag\"}";
            }
            try {
                Files.writeString(Path.of(arguments.getLast()), content);
            } catch (IOException e) {
                throw new DBException("Cannot write synthetic S3 data", e);
            }
            return "{}";
        }
    }
}
