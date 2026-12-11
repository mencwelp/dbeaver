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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class S3DocumentPreview {
    public static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final int MAX_XML_BYTES = 4 * 1024 * 1024;
    private static final int MAX_OUTPUT = 8 * 1024 * 1024;
    private static final int MAX_PAGES = 1000;
    private static final int MAX_SIDE = 2048;
    private static final long MAX_PIXELS = 40_000_000L;
    private static final Set<String> IMAGE_FORMATS = Set.of("jpeg", "jpg", "png", "tiff", "tif");

    public enum Kind {
        PDF, IMAGE, DOCX;

        @Nullable
        public static Kind detect(@NotNull String key) {
            String name = key.toLowerCase(Locale.ROOT);
            if (name.endsWith(".pdf")) return PDF;
            if (name.endsWith(".docx")) return DOCX;
            if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || name.endsWith(".tif") || name.endsWith(".tiff")) return IMAGE;
            return null;
        }
    }

    public record Page(@NotNull BufferedImage image, int count) {}
    public record Document(@NotNull String html, @NotNull String text) {}

    private S3DocumentPreview() {}

    @NotNull
    public static Page page(@NotNull byte[] bytes, @NotNull Kind kind, int page) throws DBException {
        if (bytes.length > MAX_BYTES || page < 0 || kind == Kind.DOCX) {
            throw new DBException("Invalid document preview request or file exceeds 32 MiB");
        }
        try {
            return kind == Kind.PDF ? pdf(bytes, page) : image(bytes, page);
        } catch (IOException | RuntimeException e) {
            throw new DBException("Cannot render the document page", e);
        }
    }

    private static Page pdf(byte[] bytes, int page) throws IOException, DBException {
        var cache = MemoryUsageSetting.setupMixed(16L * 1024 * 1024, 128L * 1024 * 1024).streamCache;
        try (PDDocument document = Loader.loadPDF(bytes, "", null, null, cache)) {
            int count = document.getNumberOfPages();
            checkPage(page, count);
            var box = document.getPage(page).getCropBox();
            float width = box.getWidth();
            float height = box.getHeight();
            if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0 || height <= 0
                || width > 100_000 || height > 100_000) {
                throw new DBException("PDF page dimensions exceed the preview limits");
            }
            float scale = Math.min(2f, MAX_SIDE / Math.max(width, height));
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            return new Page(renderer.renderImage(page, scale), count);
        }
    }

    private static Page image(byte[] bytes, int page) throws IOException, DBException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) throw new DBException("Cannot read the image");
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new DBException("Unsupported or damaged image");
            ImageReader reader = readers.next();
            try {
                if (!IMAGE_FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                    throw new DBException("Unsupported image format");
                }
                reader.setInput(input);
                int count = reader.getNumImages(true);
                checkPage(page, count);
                int width = reader.getWidth(page);
                int height = reader.getHeight(page);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new DBException("Image dimensions exceed the 40 megapixel preview limit");
                }
                int sample = Math.max(1, (Math.max(width, height) + MAX_SIDE - 1) / MAX_SIDE);
                var options = reader.getDefaultReadParam();
                options.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage result = reader.read(page, options);
                if (result == null) throw new DBException("Cannot decode the image");
                return new Page(result, count);
            } finally {
                reader.dispose();
            }
        }
    }

    private static void checkPage(int page, int count) throws DBException {
        if (count < 1 || count > MAX_PAGES || page >= count) {
            throw new DBException("Invalid page or document exceeds the 1000 page preview limit");
        }
    }

    @NotNull
    public static Document docx(@NotNull Path file) throws DBException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            var entries = zip.entries();
            ZipEntry document = null;
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > 10_000) throw new DBException("DOCX archive has too many entries");
                if ("word/document.xml".equals(entry.getName())) {
                    if (document != null) throw new DBException("DOCX has duplicate document entries");
                    document = entry;
                }
            }
            if (document == null || document.getSize() > MAX_XML_BYTES) {
                throw new DBException("DOCX document is missing or exceeds the 4 MiB XML limit");
            }
            byte[] xml;
            try (InputStream input = zip.getInputStream(document)) {
                xml = input.readNBytes(MAX_XML_BYTES + 1);
            }
            if (xml.length > MAX_XML_BYTES) throw new DBException("DOCX XML exceeds the 4 MiB limit");
            Element root = S3TextPreview.parseXml(xml).getDocumentElement();
            if (!"document".equals(root.getLocalName()) || !word(root)) {
                throw new DBException("Invalid DOCX document");
            }
            StringBuilder html = new StringBuilder("<!doctype html><meta charset=\"utf-8\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">"
                + "<style>body{font:14px sans-serif;padding:1em}p{white-space:pre-wrap}"
                + "table{border-collapse:collapse}td{border:1px solid #999;padding:4px}</style>");
            StringBuilder text = new StringBuilder();
            append(root, html, text);
            return new Document(html.toString(), text.toString());
        } catch (IOException | SAXException e) {
            throw new DBException("Cannot read the DOCX document", e);
        }
    }

    private static boolean word(Node node) {
        return "http://schemas.openxmlformats.org/wordprocessingml/2006/main".equals(node.getNamespaceURI())
            || "http://purl.oclc.org/ooxml/wordprocessingml/main".equals(node.getNamespaceURI());
    }

    private static void append(Node node, StringBuilder html, StringBuilder text) throws DBException {
        if (!word(node)) return;
        String name = node.getLocalName();
        if ("del".equals(name) || "moveFrom".equals(name)) return;
        String tag = switch (name) {
            case "p" -> "p";
            case "tbl" -> "table";
            case "tr" -> "tr";
            case "tc" -> "td";
            default -> null;
        };
        if (tag != null) html.append('<').append(tag).append('>');
        if ("t".equals(name)) {
            String value = node.getTextContent();
            text.append(value);
            html.append(value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"));
        } else if ("tab".equals(name)) {
            text.append('\t');
            html.append("&#9;");
        } else if ("br".equals(name) || "cr".equals(name)) {
            text.append('\n');
            html.append("<br>");
        } else {
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
                append(child, html, text);
            }
        }
        if (tag != null) {
            html.append("</").append(tag).append('>');
            if ("p".equals(name) || "tr".equals(name)) text.append('\n');
            else if ("tc".equals(name)) text.append('\t');
        }
        if (html.length() > MAX_OUTPUT || text.length() > MAX_OUTPUT) {
            throw new DBException("DOCX preview exceeds the 8 MiB output limit");
        }
    }
}
