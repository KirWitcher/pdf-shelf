package dev.kiril.pdf;

import java.util.Arrays;
import java.util.Locale;

enum DocumentType {
    PDF("application/pdf"),
    DOC("application/msword"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    XLS("application/vnd.ms-excel"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    PPT("application/vnd.ms-powerpoint"),
    PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    ODT("application/vnd.oasis.opendocument.text"),
    ODS("application/vnd.oasis.opendocument.spreadsheet"),
    ODP("application/vnd.oasis.opendocument.presentation"),
    TXT("text/plain"),
    CSV("text/csv"),
    TSV("text/tab-separated-values");

    final String mime;
    final String extension;

    DocumentType(String mime) {
        this.mime = mime;
        extension = "." + name().toLowerCase(Locale.ROOT);
    }

    static DocumentType forName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (DocumentType type : values()) {
            if (lower.endsWith(type.extension)) return type;
        }
        return null;
    }

    static DocumentType forMime(String mime) {
        for (DocumentType type : values()) {
            if (type.mime.equalsIgnoreCase(mime)) return type;
        }
        return null;
    }

    static String[] mimeTypes() {
        return Arrays.stream(values()).map(type -> type.mime).toArray(String[]::new);
    }

    String stem(String name) {
        return forName(name) == this ? name.substring(0, name.length() - extension.length()) : name;
    }
}
