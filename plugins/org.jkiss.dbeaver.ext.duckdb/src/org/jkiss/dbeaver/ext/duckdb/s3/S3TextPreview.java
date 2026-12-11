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

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.utils.xml.XMLException;
import org.jkiss.utils.xml.XMLUtils;
import org.w3c.dom.Document;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class S3TextPreview {
    public enum Kind { TEXT, JSON, JSONL, XML, SQL, MARKDOWN }

    public record Content(@NotNull String text, @NotNull Kind kind, boolean binary, boolean invalidSyntax) {
    }

    private S3TextPreview() {
    }

    @NotNull
    public static Content decode(@NotNull byte[] bytes, @NotNull String key) throws DBException {
        if (bytes.length > S3Client.MAX_TEXT_BYTES) {
            throw new DBException("Text preview exceeds the 4 MiB limit");
        }
        Charset charset = StandardCharsets.UTF_8;
        int offset = 0;
        if (bytes.length >= 2 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe) {
            charset = StandardCharsets.UTF_16LE;
            offset = 2;
        } else if (bytes.length >= 2 && bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff) {
            charset = StandardCharsets.UTF_16BE;
            offset = 2;
        } else if (bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf) {
            offset = 3;
        }
        String text;
        try {
            text = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException e) {
            return new Content("", Kind.TEXT, true, false);
        }
        if (text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t' && c != '\f')) {
            return new Content("", Kind.TEXT, true, false);
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            return new Content(text, Kind.MARKDOWN, false, false);
        }
        String stripped = text.stripLeading();
        boolean json = lower.endsWith(".json");
        boolean xml = lower.endsWith(".xml");
        Kind kind = lower.endsWith(".sql") ? Kind.SQL
            : S3Preview.Format.JSONL.accepts(key) ? Kind.JSONL : Kind.TEXT;
        try {
            if (json || stripped.startsWith("{") || stripped.startsWith("[")) {
                checkJsonDepth(text);
                BoundedWriter output = new BoundedWriter();
                new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
                    .toJson(JsonParser.parseString(text), output);
                return new Content(output.toString(), Kind.JSON, false, false);
            }
            if (xml || stripped.startsWith("<")) {
                Document document = parseXml(text);
                TransformerFactory factory;
                try {
                    factory = XMLUtils.newSecureTransformerFactory();
                } catch (XMLException e) {
                    throw new DBException("Cannot configure the safe XML formatter", e);
                }
                var transformer = factory.newTransformer();
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
                BoundedWriter output = new BoundedWriter();
                transformer.transform(new DOMSource(document), new StreamResult(output));
                return new Content(output.toString(), Kind.XML, false, false);
            }

        } catch (JsonParseException | SAXException | IOException | TransformerException e) {
            return new Content(text, json ? Kind.JSON : xml ? Kind.XML : kind, false, json || xml);
        }
        return new Content(text, kind, false, false);
    }

    private static final class BoundedWriter extends Writer {
        private final StringBuilder output = new StringBuilder();

        @Override
        public void write(char[] buffer, int offset, int length) throws IOException {
            if (length > 2 * S3Client.MAX_TEXT_BYTES - output.length()) {
                throw new IOException("Formatted preview exceeds 8 MiB");
            }
            output.append(buffer, offset, length);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        @Override
        @NotNull
        public String toString() {
            return output.toString();
        }
    }

    @NotNull
    static Document parseXml(@NotNull String text) throws DBException, SAXException, IOException {
        return parseXml(new InputSource(new StringReader(text)));
    }

    @NotNull
    static Document parseXml(@NotNull byte[] bytes) throws DBException, SAXException, IOException {
        return parseXml(new InputSource(new ByteArrayInputStream(bytes)));
    }

    @NotNull
    private static Document parseXml(@NotNull InputSource source) throws DBException, SAXException, IOException {
        try {
            DocumentBuilderFactory factory = XMLUtils.newSecureDocumentBuilderFactory();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", 128);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) throws SAXException {
                    throw e;
                }
                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }
                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return builder.parse(source);
        } catch (ParserConfigurationException | IllegalArgumentException | XMLException e) {
            throw new DBException("Cannot configure the safe XML parser", e);
        }
    }

    private static void checkJsonDepth(@NotNull String text) throws DBException {
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (char c : text.toCharArray()) {
            if (quoted) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if ((c == '{' || c == '[') && ++depth > 128) {
                throw new DBException("JSON nesting exceeds the preview limit (128)");
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
    }
}
