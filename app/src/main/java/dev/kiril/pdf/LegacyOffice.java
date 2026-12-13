package dev.kiril.pdf;

import org.apache.poi.hslf.record.Document;
import org.apache.poi.hslf.record.EscherTextboxWrapper;
import org.apache.poi.hslf.record.PersistPtrHolder;
import org.apache.poi.hslf.record.PositionDependentRecord;
import org.apache.poi.hslf.record.Record;
import org.apache.poi.hslf.record.Slide;
import org.apache.poi.hslf.record.SlideListWithText;
import org.apache.poi.hslf.record.TextBytesAtom;
import org.apache.poi.hslf.record.TextCharsAtom;
import org.apache.poi.hslf.record.UserEditAtom;
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.usermodel.Range;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LegacyOffice {
    private LegacyOffice() {}

    static void read(File file, DocumentType type, DocumentPreview output) throws IOException {
        try (POIFSFileSystem compound = new POIFSFileSystem(file, true)) {
            switch (type) {
                case DOC:
                    try (HWPFDocument word = new HWPFDocument(compound)) {
                        Range main = word.getRange();
                        for (int i = 0; i < main.numParagraphs() && !output.full(); i++) {
                            output.paragraph(main.getParagraph(i).text().replace('\u0007', ' ').trim());
                        }
                    }
                    break;
                case XLS:
                    try (HSSFWorkbook book = new HSSFWorkbook(compound)) {
                        sheets(book, output);
                    }
                    break;
                case PPT:
                    try (HSLFSlideShowImpl slides = new HSLFSlideShowImpl(compound)) {
                        slides(slides, output);
                    }
                    break;
                default:
                    throw new IOException("Unsupported legacy format");
            }
        }
        if (output.full()) output.limited = true;
    }

    private static void slides(HSLFSlideShowImpl slideshow, DocumentPreview output) throws IOException {
        // The PowerPoint user model initializes AWT drawing classes. Read the text records directly.
        Map<Integer, Record> records = new HashMap<>();
        Map<Integer, Integer> offsets = new HashMap<>();
        UserEditAtom latest = null;
        for (Record record : slideshow.getRecords()) {
            if (record instanceof PositionDependentRecord) {
                records.put(((PositionDependentRecord) record).getLastOnDiskOffset(), record);
            }
            if (record instanceof PersistPtrHolder) {
                offsets.putAll(((PersistPtrHolder) record).getSlideLocationsLookup());
            }
            if (record instanceof UserEditAtom && (latest == null
                    || ((UserEditAtom) record).getLastOnDiskOffset() > latest.getLastOnDiskOffset())) {
                latest = (UserEditAtom) record;
            }
        }
        Record document = latest == null ? null : records.get(offsets.get(latest.getDocPersistRef()));
        if (!(document instanceof Document)) throw new IOException("Missing PowerPoint document");
        SlideListWithText list = ((Document) document).getSlideSlideListWithText();
        if (list == null) return;
        int number = 0;
        for (SlideListWithText.SlideAtomsSet entry : list.getSlideAtomsSets()) {
            if (output.full()) break;
            output.beginSection("Слайд " + ++number);
            Set<String> text = new LinkedHashSet<>();
            collectText(entry.getSlideRecords(), text);
            Record slide = records.get(offsets.get(entry.getSlidePersistAtom().getRefID()));
            if (slide instanceof Slide && ((Slide) slide).getPPDrawing() != null) {
                for (EscherTextboxWrapper box : ((Slide) slide).getPPDrawing().getTextboxWrappers()) {
                    collectText(box.getChildRecords(), text);
                }
            }
            for (String paragraph : text) output.paragraph(paragraph);
        }
    }

    private static void collectText(Record[] records, Set<String> text) {
        for (Record record : records) {
            if (record instanceof TextCharsAtom) text.add(((TextCharsAtom) record).getText().replace('\r', '\n'));
            if (record instanceof TextBytesAtom) text.add(((TextBytesAtom) record).getText().replace('\r', '\n'));
        }
    }

    private static void sheets(HSSFWorkbook book, DocumentPreview output) {
        DataFormatter formatter = new DataFormatter();
        formatter.setUseCachedValuesForFormulaCells(true);
        for (Sheet sheet : book) {
            if (output.full()) break;
            output.beginSection(sheet.getSheetName());
            int expected = sheet.getFirstRowNum();
            int rows = 0;
            for (Row row : sheet) {
                if (output.full() || rows++ == DocumentPreview.MAX_ROWS) {
                    output.limited = true;
                    break;
                }
                List<String> cells = new ArrayList<>();
                if (row.getRowNum() > expected) output.row(java.util.Collections.singletonList("…"));
                expected = row.getRowNum() + 1;
                int columns = Math.min(row.getLastCellNum(), DocumentPreview.MAX_COLUMNS);
                if (columns < row.getLastCellNum()) output.limited = true;
                for (int column = 0; column < columns; column++) {
                    Cell cell = row.getCell(column);
                    cells.add(cell == null ? "" : formatter.formatCellValue(cell));
                }
                output.row(cells);
            }
        }
    }
}
