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
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class S3MarkdownPreviewTest extends DBeaverUnitTest {
    @Test
    void recognizesMarkdownBeforeJsonOrXmlAndPreservesSource() throws Exception {
        for (String source : List.of("[link](https://example.org)\r\n", "<div>text</div>\n", "{\"example\":true}\n")) {
            for (String name : List.of("README.MD", "document.markdown")) {
                var content = S3TextPreview.decode(source.getBytes(StandardCharsets.UTF_8), name);
                assertEquals(S3TextPreview.Kind.MARKDOWN, content.kind());
                assertEquals(source, content.text());
                assertFalse(content.invalidSyntax());
                assertFalse(content.binary());
            }
        }
    }

    @Test
    void rendersMarkdownStructureAndHighlightsCodeWithoutScripts() throws Exception {
        var rendered = render("""
            # Heading

            - first
            - **second**

            > quotation

            | column | value |
            | --- | --- |
            | a | 1 |

            ```sql
            SELECT 'hello', 123 -- comment
            ```
            """);
        String html = rendered.html();
        for (String element : List.of("<h1>Heading</h1>", "<ul>", "<strong>second</strong>", "<blockquote>", "<table>",
            "class=\"keyword\">SELECT</span>", "class=\"string\">'hello'</span>",
            "class=\"number\">123</span>", "class=\"comment\">-- comment</span>")) {
            assertTrue(html.contains(element), element);
        }
        assertFalse(html.contains("<script"));
        assertTrue(rendered.links().isEmpty());
    }

    @Test
    void rawHtmlAndImagesCannotIntroduceActiveContentOrResourceRequests() throws Exception {
        var rendered = render("""
            <script src="https://example.org/script.js">alert(1)</script>

            <img src="https://example.org/pixel" onerror="alert(1)">
            <iframe src="file:///not-to-be-read"></iframe>
            <meta http-equiv="refresh" content="0;url=https://example.org">
            <style>@import url(https://example.org/style.css);</style>

            ![remote image](https://example.org/image.svg)
            ![local image](file:///not-to-be-read)
            ![data image](data:image/svg+xml;base64,PHN2Zz4=)
            """);
        String html = rendered.html();
        String body = html.substring(html.indexOf("<body>"));
        for (String tag : List.of("<script", "<img", "<iframe", "<meta", "<style", "<object", "<svg")) {
            assertFalse(body.contains(tag), tag);
        }
        assertTrue(body.contains("&lt;script"));
        assertTrue(body.contains("[remote image]"));
        assertTrue(html.contains("default-src 'none'"));
        assertTrue(html.contains("img-src 'none'"));
        assertTrue(rendered.links().isEmpty());
    }

    @Test
    void onlyWebLinksAreMappedToInterceptedNavigation() throws Exception {
        var rendered = render("""
            [web](https://example.org/path?q=1&b=2)
            [http](http://example.org/plain)
            [script](javascript:alert%281%29)
            [encoded script](javascript&#x3a;alert%281%29)
            [local](file:///not-to-be-read)
            [data](data:text/html;base64,WA==)
            [unc](//example.org/file)
            [credentials](https://user:password@example.org/)
            """);
        assertEquals(Set.of("https://example.org/path?q=1&b=2", "http://example.org/plain"),
            Set.copyOf(rendered.links().values()));
        for (String id : rendered.links().keySet()) {
            assertTrue(rendered.html().contains("href=\"" + id + "\""));
        }
        assertEquals(2, rendered.html().split("<a ", -1).length - 1);
        assertFalse(rendered.html().contains("href=\"https://example.org"));
        assertFalse(rendered.html().contains("href=\"javascript:"));
    }

    @Test
    void boundsComplexityAndRenderedExpansionAndHonorsCancellation() {
        assertDoesNotThrow(() -> render("> ".repeat(10_000) + "nested"));
        assertThrows(DBException.class, () -> render("- item\n".repeat(34_000)));
        assertThrows(DBException.class, () -> render("&".repeat((int) S3Client.MAX_TEXT_BYTES)));
        assertThrows(DBException.class, () -> render("x".repeat((int) S3Client.MAX_TEXT_BYTES + 1)));
        VoidProgressMonitor cancelled = new VoidProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return true;
            }
        };
        assertThrows(OperationCanceledException.class, () -> S3MarkdownPreview.render(cancelled, "# Heading"));
    }

    private static S3MarkdownPreview.Rendered render(String source) throws DBException {
        return S3MarkdownPreview.render(new VoidProgressMonitor(), source);
    }
}
