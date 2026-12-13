package dev.kiril.pdf;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class OfficePackage {
    private static final int XML_BYTES = 16 * 1024 * 1024;
    private static final int IMAGE_BYTES = 1024 * 1024;
    private static final String REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_REL_NS = "http://purl.oclc.org/ooxml/officeDocument/relationships";
    private final ZipFile zip;
    private final DocumentPreview output;

    private OfficePackage(ZipFile zip, DocumentPreview output) {
        this.zip = zip;
        this.output = output;
    }

    static void read(File file, DocumentType type, DocumentPreview output) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            OfficePackage archive = new OfficePackage(zip, output);
            switch (type) {
                case DOCX: archive.word(); break;
                case XLSX: archive.workbook(); break;
                case PPTX: archive.presentation(); break;
                case ODT: case ODS: case ODP: archive.openDocument(type); break;
                default: throw new IOException("Unsupported package format");
            }
        }
        if (output.full()) output.limited = true;
    }

    private interface XmlReader {
        void read(XmlPullParser xml) throws Exception;
    }

    private boolean readXml(String path, XmlReader reader) throws Exception {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) return false;
        if (entry.getSize() < 0 || entry.getSize() > XML_BYTES) throw new IOException("Office part too large");
        try (InputStream input = zip.getInputStream(entry)) {
            XmlPullParser xml = XmlPullParserFactory.newInstance().newPullParser();
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            // Pull parsers leave document declaration processing disabled by default.
            xml.setInput(input, null);
            reader.read(xml);
        }
        return true;
    }

    private void requireXml(String path, XmlReader reader) throws Exception {
        if (!readXml(path, reader)) throw new IOException("Missing Office part: " + path);
    }

    private Map<String, String> relationships(String part) throws Exception {
        int slash = part.lastIndexOf('/') + 1;
        String directory = part.substring(0, slash);
        Map<String, String> links = new HashMap<>();
        readXml(directory + "_rels/" + part.substring(slash) + ".rels", xml -> {
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (!start(xml, "Relationship") || "External".equalsIgnoreCase(attr(xml, "TargetMode"))) continue;
                String id = attr(xml, "Id"), target = attr(xml, "Target");
                if (id == null || target == null) continue;
                try {
                    java.net.URI path = new java.net.URI("/" + directory).resolve(target).normalize();
                    String name = path.getPath();
                    if (path.getScheme() == null && path.getAuthority() == null && name != null
                            && name.startsWith("/") && !name.startsWith("/../")) {
                        links.put(id, name.substring(1));
                    }
                } catch (IllegalArgumentException | java.net.URISyntaxException ignored) {
                    // Ignore malformed and external relationship targets.
                }
            }
        });
        return links;
    }

    private void word() throws Exception {
        String part = "word/document.xml";
        Map<String, String> links = output.thumbnail ? Collections.emptyMap() : relationships(part);
        requireXml(part, xml -> {
            while (!output.full() && xml.next() != XmlPullParser.END_DOCUMENT) {
                if (start(xml, "p")) output.paragraph(officeText(xml, links, "p"));
                else if (start(xml, "tr")) output.row(tableRow(xml, "tc", false));
                else if (end(xml, "tbl")) output.endTable();
            }
        });
    }

    private void workbook() throws Exception {
        String part = "xl/workbook.xml";
        Map<String, String> links = relationships(part);
        List<String> strings = new ArrayList<>();
        readXml("xl/sharedStrings.xml", xml -> {
            int length = 0;
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (!start(xml, "si")) continue;
                String value = officeText(xml, Collections.emptyMap(), "si");
                length += value.length();
                if (strings.size() == 250_000 || length > 4_000_000) {
                    output.limited = true;
                    break;
                }
                strings.add(value);
            }
        });
        requireXml(part, xml -> {
            while (!output.full() && xml.next() != XmlPullParser.END_DOCUMENT) {
                if (!start(xml, "sheet")) continue;
                String path = links.get(relationship(xml, "id"));
                if (path == null) continue;
                String name = attr(xml, "name");
                output.beginSection(name == null ? "Лист" : name);
                if (!output.full()) requireXml(path, sheet -> sheet(sheet, strings));
            }
        });
    }

    private void sheet(XmlPullParser xml, List<String> strings) throws Exception {
        int rows = 0;
        while (!output.full() && xml.next() != XmlPullParser.END_DOCUMENT) {
            if (!start(xml, "row")) continue;
            if (++rows > (output.thumbnail ? 12 : DocumentPreview.MAX_ROWS)) {
                output.limited = true;
                break;
            }
            List<String> cells = new ArrayList<>();
            while (xml.next() != XmlPullParser.END_DOCUMENT && !end(xml, "row")) {
                if (!start(xml, "c")) continue;
                int column = column(attr(xml, "r"), cells.size());
                String type = attr(xml, "t");
                String value = sheetCell(xml);
                if (column >= DocumentPreview.MAX_COLUMNS) {
                    output.limited = true;
                    continue;
                }
                while (cells.size() <= column) cells.add("");
                if ("s".equals(type)) {
                    int index = number(value, -1);
                    value = index >= 0 && index < strings.size() ? strings.get(index) : "";
                } else if ("b".equals(type)) {
                    value = "1".equals(value) ? "TRUE" : "FALSE";
                }
                cells.set(column, value);
            }
            output.row(cells);
        }
    }

    private static String sheetCell(XmlPullParser xml) throws Exception {
        String value = "";
        while (xml.next() != XmlPullParser.END_DOCUMENT && !end(xml, "c")) {
            if (start(xml, "v")) value = elementText(xml);
            else if (start(xml, "is")) value = takeText(xml, false);
        }
        return value;
    }

    private void presentation() throws Exception {
        String part = "ppt/presentation.xml";
        Map<String, String> links = relationships(part);
        requireXml(part, xml -> {
            int slide = 0;
            while (!output.full() && xml.next() != XmlPullParser.END_DOCUMENT) {
                if (!start(xml, "sldId")) continue;
                String path = links.get(relationship(xml, "id"));
                if (path == null) continue;
                output.beginSection("Слайд " + ++slide);
                if (output.full()) break;
                Map<String, String> media = output.thumbnail ? Collections.emptyMap() : relationships(path);
                requireXml(path, content -> {
                    while (!output.full() && content.next() != XmlPullParser.END_DOCUMENT) {
                        if (start(content, "p")) output.paragraph(officeText(content, media, "p"));
                        else if (start(content, "blip")) image(media.get(relationship(content, "embed")));
                    }
                });
            }
        });
    }

    private void openDocument(DocumentType type) throws Exception {
        requireXml("content.xml", xml -> {
            int sheetRows = 0, slides = 0;
            boolean body = false;
            while (!output.full() && xml.next() != XmlPullParser.END_DOCUMENT) {
                if (start(xml, "body")) body = true;
                if (!body) continue;
                if (type == DocumentType.ODS && start(xml, "table")) {
                    String name = attr(xml, "name");
                    output.beginSection(name == null ? "Лист" : name);
                    sheetRows = 0;
                } else if (type == DocumentType.ODP && start(xml, "page")) {
                    output.beginSection("Слайд " + ++slides);
                } else if (start(xml, "table-row")) {
                    int count = repeat(xml, "number-rows-repeated");
                    List<String> values = tableRow(xml, "table-cell", true);
                    if (values.stream().allMatch(String::isEmpty)) continue;
                    for (int i = 0; i < count && !output.full(); i++) {
                        if (sheetRows++ >= DocumentPreview.MAX_ROWS) {
                            output.limited = true;
                            break;
                        }
                        output.row(values);
                    }
                } else if (start(xml, "p") || start(xml, "h")) {
                    output.paragraph(takeText(xml, true));
                } else if (start(xml, "image")) {
                    image(attr(xml, "href"));
                }
            }
        });
    }

    private List<String> tableRow(XmlPullParser xml, String cellName, boolean odf) throws Exception {
        int depth = xml.getDepth();
        List<String> cells = new ArrayList<>();
        while (nextInside(xml, depth)) {
            boolean covered = odf && start(xml, "covered-table-cell");
            if (!start(xml, cellName) && !covered) continue;
            int copies = odf ? repeat(xml, "number-columns-repeated") : 1;
            String fallback = odf ? odfValue(xml) : "";
            String value = takeText(xml, true);
            if (value.isEmpty()) value = fallback;
            int available = DocumentPreview.MAX_COLUMNS - cells.size();
            if (copies > available && !value.isEmpty()) output.limited = true;
            for (int i = 0; i < Math.min(copies, available); i++) cells.add(value);
        }
        while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) cells.remove(cells.size() - 1);
        return cells;
    }

    private static String odfValue(XmlPullParser xml) {
        for (String name : new String[]{"string-value", "value", "date-value", "time-value", "boolean-value"}) {
            String value = attr(xml, name);
            if (value != null) return value;
        }
        return "";
    }

    private String officeText(XmlPullParser xml, Map<String, String> links, String element) throws Exception {
        int depth = xml.getDepth();
        StringBuilder text = new StringBuilder();
        while (nextInside(xml, depth)) {
            if (start(xml, "t")) append(text, elementText(xml));
            else if (start(xml, "tab")) append(text, "\t");
            else if (start(xml, "br")) append(text, "\n");
            else if (start(xml, "blip")) {
                if (!text.toString().trim().isEmpty()) output.paragraph(text.toString());
                text.setLength(0);
                image(links.get(relationship(xml, "embed")));
            } else if (element.equals("si") && start(xml, "rPh")) {
                takeText(xml, false); // Phonetic annotations are separate from the cell text.
            }
        }
        return text.toString();
    }

    private void image(String path) throws IOException {
        if (output.thumbnail || path == null) return;
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        String mime;
        if (lower.endsWith(".png")) mime = "image/png";
        else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) mime = "image/jpeg";
        else return;
        ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.getSize() <= 0 || entry.getSize() > IMAGE_BYTES) return;
        try (InputStream input = zip.getInputStream(entry); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (data.size() + count > IMAGE_BYTES) return;
                data.write(buffer, 0, count);
            }
            byte[] bytes = data.toByteArray();
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth > 0 && options.outHeight > 0
                    && (long) options.outWidth * options.outHeight <= 8_000_000L
                    && mime.equals(options.outMimeType)) output.image(mime, bytes);
        }
    }

    private static String takeText(XmlPullParser xml, boolean spacing) throws Exception {
        int depth = xml.getDepth();
        StringBuilder text = new StringBuilder();
        while (nextInside(xml, depth)) {
            if (xml.getEventType() == XmlPullParser.TEXT) append(text, xml.getText());
            else if (spacing && (start(xml, "tab") || start(xml, "line-break"))) append(text, "\n");
            else if (spacing && start(xml, "s")) {
                for (int i = 0; i < Math.min(256, repeat(xml, "c")); i++) append(text, " ");
            } else if (spacing && end(xml, "p")) append(text, "\n");
        }
        return text.toString().trim();
    }

    private static String elementText(XmlPullParser xml) throws Exception {
        int depth = xml.getDepth();
        StringBuilder text = new StringBuilder();
        while (nextInside(xml, depth)) {
            if (xml.getEventType() == XmlPullParser.TEXT) append(text, xml.getText());
        }
        return text.toString();
    }

    private static void append(StringBuilder text, String value) {
        int available = DocumentPreview.MAX_CELL_TEXT + 1 - text.length();
        if (available > 0) text.append(value, 0, Math.min(available, value.length()));
    }

    private static int column(String reference, int fallback) {
        if (reference == null || reference.isEmpty()) return fallback;
        int result = 0;
        for (int i = 0; i < reference.length(); i++) {
            char c = reference.charAt(i);
            if (c < 'A' || c > 'Z') break;
            result = result * 26 + c - 'A' + 1;
            if (result > DocumentPreview.MAX_COLUMNS) return result;
        }
        return result == 0 ? fallback : result - 1;
    }

    private static int repeat(XmlPullParser xml, String name) {
        return Math.max(1, number(attr(xml, name), 1));
    }

    private static int number(String value, int fallback) {
        try { return Integer.parseInt(value); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static String relationship(XmlPullParser xml, String name) {
        String value = xml.getAttributeValue(REL_NS, name);
        return value == null ? xml.getAttributeValue(STRICT_REL_NS, name) : value;
    }

    private static String attr(XmlPullParser xml, String name) {
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            if (name.equals(xml.getAttributeName(i))) return xml.getAttributeValue(i);
        }
        return null;
    }

    private static boolean nextInside(XmlPullParser xml, int depth) throws Exception {
        int event = xml.next();
        return event != XmlPullParser.END_DOCUMENT && !(event == XmlPullParser.END_TAG && xml.getDepth() == depth);
    }

    private static boolean start(XmlPullParser xml, String name) throws Exception {
        return xml.getEventType() == XmlPullParser.START_TAG && name.equals(xml.getName());
    }

    private static boolean end(XmlPullParser xml, String name) throws Exception {
        return xml.getEventType() == XmlPullParser.END_TAG && name.equals(xml.getName());
    }
}
