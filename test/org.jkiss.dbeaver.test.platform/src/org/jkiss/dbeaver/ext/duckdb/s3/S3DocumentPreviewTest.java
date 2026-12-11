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

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.jkiss.dbeaver.DBException;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

public class S3DocumentPreviewTest extends DBeaverUnitTest {
    @Test
    void rendersPdfPagesAndRejectsBadInput() throws Exception {
        byte[] bytes;
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            pdf.addPage(new PDPage());
            pdf.save(output);
            bytes = output.toByteArray();
        }
        var first = S3DocumentPreview.page(bytes, S3DocumentPreview.Kind.PDF, 0);
        assertEquals(2, first.count());
        assertTrue(first.image().getWidth() > 0);
        assertEquals(2, S3DocumentPreview.page(bytes, S3DocumentPreview.Kind.PDF, 1).count());
        assertThrows(DBException.class, () -> S3DocumentPreview.page(bytes, S3DocumentPreview.Kind.PDF, 2));
        assertThrows(DBException.class, () -> S3DocumentPreview.page(new byte[]{1, 2}, S3DocumentPreview.Kind.PDF, 0));
    }

    @Test
    void rendersImagesAndMultipageTiffAndRejectsExcessiveDimensions() throws Exception {
        BufferedImage image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        for (String format : new String[]{"png", "jpg"}) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(image, format, output));
            assertEquals(3, S3DocumentPreview.page(output.toByteArray(), S3DocumentPreview.Kind.IMAGE, 0).image().getWidth());
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var stream = new MemoryCacheImageOutputStream(output)) {
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
            writer.writeToSequence(new IIOImage(image, null, null), null);
            writer.writeToSequence(new IIOImage(image, null, null), null);
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        assertEquals(2, S3DocumentPreview.page(output.toByteArray(), S3DocumentPreview.Kind.IMAGE, 1).count());

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        byte[] huge = png.toByteArray();
        java.nio.ByteBuffer.wrap(huge, 16, 8).putInt(100_000).putInt(100_000);
        CRC32 crc = new CRC32();
        crc.update(huge, 12, 17);
        java.nio.ByteBuffer.wrap(huge, 29, 4).putInt((int) crc.getValue());
        assertThrows(DBException.class, () -> S3DocumentPreview.page(huge, S3DocumentPreview.Kind.IMAGE, 0));
        assertThrows(DBException.class, () -> S3DocumentPreview.page(new byte[]{1}, S3DocumentPreview.Kind.IMAGE, 0));
    }

    @Test
    void extractsDocxTextAndTablesWithoutRenderingActiveContent(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("document.docx");
        String xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>&lt;script&gt;Hello&lt;/script&gt;</w:t></w:r></w:p>
              <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
              <w:del><w:r><w:t>Deleted</w:t></w:r></w:del></w:body>
            </w:document>
            """;
        archive(file, xml);
        var document = S3DocumentPreview.docx(file);
        assertTrue(document.html().contains("&lt;script&gt;Hello&lt;/script&gt;"));
        assertTrue(document.html().contains("<table><tr><td>"));
        assertTrue(document.text().contains("Cell"));
        assertFalse(document.text().contains("Deleted"));
        assertFalse(document.html().contains("<script>"));
    }

    @Test
    void rejectsUnsafeAndOversizedDocxXml(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("document.docx");
        archive(file, "<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///not-to-be-read'>]><x>&x;</x>");
        assertThrows(DBException.class, () -> S3DocumentPreview.docx(file));
        archive(file, "x".repeat(4 * 1024 * 1024 + 1));
        assertThrows(DBException.class, () -> S3DocumentPreview.docx(file));
    }

    private static void archive(Path path, String xml) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(xml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }
}
