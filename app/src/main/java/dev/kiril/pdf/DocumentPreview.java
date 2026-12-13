package dev.kiril.pdf;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

final class DocumentPreview {
    static final int MAX_ROWS = 1000;
    static final int MAX_COLUMNS = 64;
    static final int MAX_SECTIONS = 200;
    static final int MAX_CELL_TEXT = 4000;

    static final class Section {
        final String title;
        final String body;
        Section(String title, String body) {
            this.title = title;
            this.body = body;
        }

        String html(boolean limited) {
            return "<!doctype html><meta charset=utf-8>"
                    + "<meta name=viewport content='width=device-width, initial-scale=1'>"
                    + "<meta http-equiv=Content-Security-Policy content=\"default-src 'none'; "
                    + "style-src 'unsafe-inline'; img-src data:\">"
                    + "<style>body{margin:18px;color:#172e26;background:#fff;font:16px/1.5 sans-serif}"
                    + "h1{font-size:19px}p{white-space:pre-wrap;overflow-wrap:anywhere;margin:0 0 .75em}"
                    + "table{border-collapse:collapse;font-size:14px}td{min-width:5em;max-width:22em;"
                    + "vertical-align:top;white-space:pre-wrap;overflow-wrap:anywhere;padding:7px;"
                    + "border:1px solid #d5ded8}tr:nth-child(even){background:#f5f7f4}"
                    + "img{display:block;max-width:100%;height:auto;margin:.5em 0}"
                    + ".notice{color:#52635b;font-size:13px}</style>"
                    + (title.isEmpty() ? "" : "<h1>" + escape(title) + "</h1>")
                    + (limited ? "<p class=notice>Предпросмотр ограничен размером документа.</p>" : "")
                    + (body.isEmpty() ? "<p>Нет текста для предпросмотра.</p>" : body);
        }
    }

    final List<Section> sections = new ArrayList<>();
    final boolean thumbnail;
    private static final int MAX_HTML = 8_000_000;
    private static final int MAX_SECTION_HTML = 2_500_000;
    private final StringBuilder content = new StringBuilder();
    private final StringBuilder excerpt = new StringBuilder();
    private String title = "";
    private int paragraphs, htmlSize;
    private boolean table;
    boolean limited;

    private DocumentPreview(boolean thumbnail) {
        this.thumbnail = thumbnail;
    }

    static DocumentPreview read(File file, DocumentType type, boolean thumbnail) throws Exception {
        if (file.length() > 48L * 1024 * 1024) throw new IOException("Document exceeds preview limit");
        DocumentPreview preview = new DocumentPreview(thumbnail);
        switch (type) {
            case DOC: case XLS: case PPT:
                LegacyOffice.read(file, type, preview);
                break;
            case DOCX: case XLSX: case PPTX: case ODT: case ODS: case ODP:
                OfficePackage.read(file, type, preview);
                break;
            case TXT: case CSV: case TSV:
                preview.readText(file, type);
                break;
            default:
                throw new IOException("Unsupported preview");
        }
        preview.finishSection();
        if (preview.sections.isEmpty()) preview.sections.add(new Section("", ""));
        return preview;
    }

    boolean full() {
        return sections.size() >= (thumbnail ? 1 : MAX_SECTIONS)
                || htmlSize >= MAX_HTML || (thumbnail && excerpt.length() >= 180);
    }

    void beginSection(String newTitle) {
        finishSection();
        title = newTitle;
    }

    void paragraph(String text) {
        if (text.trim().isEmpty() || full()) return;
        endTable();
        if (title.isEmpty() && paragraphs >= 65) finishSection();
        if (full()) return;
        add("<p>" + escape(shorten(text)) + "</p>");
        collect(text);
        paragraphs++;
    }

    void image(String mime, byte[] bytes) {
        if (thumbnail || full()) return;
        endTable();
        add("<img alt=\"Изображение\" src=\"data:" + mime + ";base64,"
                + java.util.Base64.getEncoder().encodeToString(bytes) + "\">");
    }

    void row(List<String> cells) {
        if (cells.isEmpty() || full()) return;
        StringBuilder row = new StringBuilder("<tr>");
        for (String cell : cells) {
            row.append("<td>").append(escape(shorten(cell))).append("</td>");
            collect(cell);
        }
        row.append("</tr>");
        if (!table) {
            add("<table>");
            table = true;
        }
        add(row.toString());
    }

    void endTable() {
        if (table) {
            content.append("</table>");
            table = false;
        }
    }

    private String shorten(String text) {
        if (text.length() <= MAX_CELL_TEXT) return text;
        limited = true;
        return text.substring(0, MAX_CELL_TEXT) + "…";
    }

    private void add(String html) {
        if (htmlSize + content.length() + html.length() > MAX_HTML
                || content.length() + html.length() > MAX_SECTION_HTML) {
            limited = true;
            return;
        }
        content.append(html);
    }

    private void finishSection() {
        endTable();
        if (content.length() == 0 && title.isEmpty()) return;
        if (sections.size() < (thumbnail ? 1 : MAX_SECTIONS)) {
            sections.add(new Section(title, content.toString()));
            htmlSize += content.length();
        }
        title = "";
        paragraphs = 0;
        content.setLength(0);
    }

    private void collect(String text) {
        if (excerpt.length() >= 180 || text.trim().isEmpty()) return;
        if (excerpt.length() > 0) excerpt.append(' ');
        excerpt.append(text, 0, Math.min(180 - excerpt.length(), text.length()));
    }

    String excerpt() {
        return excerpt.toString().replaceAll("\\s+", " ").trim();
    }

    private void readText(File file, DocumentType type) throws IOException {
        try (BufferedReader input = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            input.mark(1);
            if (input.read() != '\ufeff') input.reset();
            if (type == DocumentType.TXT) {
                StringBuilder line = new StringBuilder();
                int c;
                while (!full() && (c = input.read()) != -1) {
                    if (c == '\n' || line.length() == MAX_CELL_TEXT) {
                        paragraph(line.toString());
                        line.setLength(0);
                    }
                    if (c != '\n' && c != '\r') line.append((char) c);
                }
                paragraph(line.toString());
            } else {
                readDelimited(input, type == DocumentType.TSV ? '\t' : delimiter(input));
            }
        }
        if (full()) limited = true;
    }

    private static char delimiter(BufferedReader input) throws IOException {
        input.mark(4097);
        boolean quoted = false;
        int commas = 0, semicolons = 0;
        for (int i = 0; i < 4096; i++) {
            int c = input.read();
            if (c == -1 || c == '\n' && !quoted) break;
            if (c == '"') quoted = !quoted;
            if (!quoted && c == ',') commas++;
            if (!quoted && c == ';') semicolons++;
        }
        input.reset();
        return semicolons > commas ? ';' : ',';
    }

    private void readDelimited(Reader input, char delimiter) throws IOException {
        PushbackReader reader = new PushbackReader(input);
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int rows = 0, column = 0, c;
        while (!full() && rows < MAX_ROWS && (c = reader.read()) != -1) {
            if (c == '"' && (quoted || cell.length() == 0)) {
                if (!quoted) { quoted = true; continue; }
                int next = reader.read();
                if (next != '"') {
                    quoted = false;
                    if (next != -1) reader.unread(next);
                    continue;
                }
            } else if (!quoted && (c == delimiter || c == '\n' || c == '\r')) {
                if (column++ < MAX_COLUMNS) cells.add(cell.toString());
                else limited = true;
                cell.setLength(0);
                if (c != delimiter) {
                    if (c == '\r') {
                        int next = reader.read();
                        if (next != -1 && next != '\n') reader.unread(next);
                    }
                    row(cells);
                    cells.clear();
                    column = 0;
                    rows++;
                }
                continue;
            }
            if (quoted && c == '\r') {
                int next = reader.read();
                if (next != -1 && next != '\n') reader.unread(next);
                c = '\n';
            }
            if (cell.length() < MAX_CELL_TEXT) cell.append((char) c);
            else limited = true;
        }
        if (rows >= MAX_ROWS) limited = true;
        else if (!cells.isEmpty() || cell.length() > 0) {
            if (column < MAX_COLUMNS) cells.add(cell.toString());
            row(cells);
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
