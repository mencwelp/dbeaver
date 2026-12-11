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

import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlNodeRendererContext;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.HtmlWriter;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.impl.sql.BasicSQLDialect;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class S3MarkdownPreview {
    private static final int MAX_HTML_CHARS = 16 * 1024 * 1024;
    private static final int MAX_NODES = 100_000;
    private static final int MAX_DEPTH = 128;
    private static final String LINK_PREFIX = "https://s3-markdown.invalid/link/";
    private static final Set<String> CODE_KEYWORDS = Set.of(
        "true", "false", "null", "class", "def", "return", "if", "else", "for", "while", "function",
        "const", "let", "var", "public", "private", "static", "new", "import", "from", "as", "try", "catch", "throw"
    );
    private static final String HEADER = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'none';
        style-src 'unsafe-inline'; img-src 'none'; connect-src 'none'; base-uri 'none'; form-action 'none'">
        <style>
        body{font:15px/1.6 system-ui,sans-serif;max-width:1100px;margin:24px auto;padding:0 24px;color:#24292f;background:#fff}
        h1,h2{border-bottom:1px solid #d0d7de;padding-bottom:.3em}
        blockquote{margin-left:0;padding:0 1em;color:#57606a;border-left:4px solid #d0d7de}
        table{border-collapse:collapse;display:block;overflow:auto}td,th{border:1px solid #d0d7de;padding:6px 12px}
        tr:nth-child(even),pre,code{background:#f6f8fa}pre{padding:16px;overflow:auto;border-radius:6px}
        code{font-family:Consolas,monospace}a{color:#0969da}.image{color:#57606a}
        .string{color:#0a6736}.number{color:#953800}.keyword{color:#8250df;font-weight:bold}.comment{color:#6e7781}
        @media(prefers-color-scheme:dark){body{color:#e6edf3;background:#0d1117}
        tr:nth-child(even),pre,code{background:#161b22}td,th,h1,h2{border-color:#30363d}
        a{color:#58a6ff}.string{color:#a5d6ff}.number{color:#ffa657}.keyword{color:#d2a8ff}.comment,.image{color:#8b949e}}
        </style></head><body>
        """;

    public record Rendered(@NotNull String html, @NotNull Map<String, String> links) {
        public Rendered {
            links = Map.copyOf(links);
        }
    }

    private S3MarkdownPreview() {
    }

    @NotNull
    public static Rendered render(@NotNull DBRProgressMonitor monitor, @NotNull String source) throws DBException {
        if (source.length() > S3Client.MAX_TEXT_BYTES) {
            throw new DBException("Markdown preview exceeds the 4 MiB limit");
        }
        checkCanceled(monitor);
        var extensions = List.of(TablesExtension.create());
        Node document = Parser.builder().extensions(extensions)
            .maxOpenBlockParsers(MAX_DEPTH / 2).maxInlineNesting(MAX_DEPTH / 2).build().parse(source);
        checkTree(monitor, document);
        Map<String, String> links = new HashMap<>();
        BoundedHtml output = new BoundedHtml(monitor);
        try {
            output.append(HEADER);
            HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true)
                .nodeRendererFactory(context -> new SafeNodes(context, links)).build().render(document, output);
            output.append("</body></html>");
        } catch (LimitException e) {
            throw new DBException("Rendered Markdown exceeds the 16 MiB limit", e);
        }
        return new Rendered(output.text.toString(), links);
    }

    private static void checkTree(@NotNull DBRProgressMonitor monitor, @NotNull Node root) throws DBException {
        int depth = 0;
        int count = 0;
        for (Node node = root; node != null;) {
            checkCanceled(monitor);
            if (++count > MAX_NODES || depth > MAX_DEPTH) {
                throw new DBException("Markdown preview exceeds the nesting or node limit");
            }
            if (node.getFirstChild() != null) {
                node = node.getFirstChild();
                depth++;
            } else {
                while (node != null && node.getNext() == null) {
                    node = node.getParent();
                    depth--;
                }
                if (node != null) {
                    node = node.getNext();
                }
            }
        }
    }

    @Nullable
    private static String externalLink(@NotNull String destination) {
        try {
            URI uri = URI.create(destination);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost() != null && uri.getRawUserInfo() == null ? uri.toASCIIString() : null;
        } catch (IllegalArgumentException e) {
            // Invalid or non-web destinations remain readable but are not navigable.
            return null;
        }
    }

    private static void checkCanceled(@NotNull DBRProgressMonitor monitor) {
        if (monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
    }

    private static final class SafeNodes implements NodeRenderer {
        private final HtmlNodeRendererContext context;
        private final HtmlWriter html;
        private final Map<String, String> links;

        private SafeNodes(@NotNull HtmlNodeRendererContext context, @NotNull Map<String, String> links) {
            this.context = context;
            this.html = context.getWriter();
            this.links = links;
        }

        @Override
        @NotNull
        public Set<Class<? extends Node>> getNodeTypes() {
            return Set.of(Image.class, Link.class, FencedCodeBlock.class, IndentedCodeBlock.class);
        }

        @Override
        public void render(@NotNull Node node) {
            switch (node) {
                case Link link -> {
                    String target = externalLink(link.getDestination());
                    if (target != null) {
                        String id = LINK_PREFIX + links.size();
                        links.put(id, target);
                        html.tag("a", Map.of("href", id));
                    }
                    children(node);
                    if (target != null) {
                        html.tag("/a");
                    }
                }
                case Image ignored -> {
                    html.tag("span", Map.of("class", "image"));
                    html.text("[");
                    children(node);
                    html.text("]");
                    html.tag("/span");
                }
                case FencedCodeBlock code -> code(code.getLiteral());
                case IndentedCodeBlock code -> code(code.getLiteral());
                default -> throw new IllegalArgumentException("Unsupported Markdown node");
            }
        }

        private void children(@NotNull Node node) {
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                context.render(child);
            }
        }

        private void code(@NotNull String text) {
            html.tag("pre");
            html.tag("code");
            int plainStart = 0;
            for (int start = 0; start < text.length();) {
                char c = text.charAt(start);
                int end = start + 1;
                String style = null;
                if (c == '"' || c == '\'') {
                    while (end < text.length()) {
                        char next = text.charAt(end++);
                        if (next == '\\' && end < text.length()) {
                            end++;
                        } else if (next == c) {
                            break;
                        }
                    }
                    style = "string";
                } else if (text.startsWith("--", start) || text.startsWith("//", start) || c == '#') {
                    while (end < text.length() && text.charAt(end) != '\n') {
                        end++;
                    }
                    style = "comment";
                } else if (Character.isDigit(c)) {
                    while (end < text.length() && (Character.isDigit(text.charAt(end)) || text.charAt(end) == '.')) {
                        end++;
                    }
                    style = "number";
                } else if (Character.isJavaIdentifierStart(c)) {
                    while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) {
                        end++;
                    }
                    String word = text.substring(start, end);
                    if (CODE_KEYWORDS.contains(word.toLowerCase(Locale.ROOT))
                        || BasicSQLDialect.INSTANCE.getReservedWords().contains(word.toUpperCase(Locale.ROOT))) {
                        style = "keyword";
                    }
                }
                if (style != null) {
                    html.text(text.substring(plainStart, start));
                    html.tag("span", Map.of("class", style));
                    html.text(text.substring(start, end));
                    html.tag("/span");
                    plainStart = end;
                }
                start = end;
            }
            html.text(text.substring(plainStart));
            html.tag("/code");
            html.tag("/pre");
        }
    }

    private static final class BoundedHtml implements Appendable {
        private final StringBuilder text = new StringBuilder();
        private final DBRProgressMonitor monitor;

        private BoundedHtml(@NotNull DBRProgressMonitor monitor) {
            this.monitor = monitor;
        }

        @Override
        @NotNull
        public Appendable append(@NotNull CharSequence value) {
            return append(value, 0, value.length());
        }

        @Override
        @NotNull
        public Appendable append(@NotNull CharSequence value, int start, int end) {
            checkLimit(end - start);
            text.append(value, start, end);
            return this;
        }

        @Override
        @NotNull
        public Appendable append(char value) {
            checkLimit(1);
            text.append(value);
            return this;
        }

        private void checkLimit(int length) {
            checkCanceled(monitor);
            if (length > MAX_HTML_CHARS - text.length()) {
                throw new LimitException();
            }
        }
    }

    private static final class LimitException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
