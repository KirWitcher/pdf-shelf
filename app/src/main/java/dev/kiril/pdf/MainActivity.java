package dev.kiril.pdf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PAPER = 0xfff6f4ef, INK = 0xff172e26, GREEN = 0xff275b4b, MUTED = 0xff52635b;
    private static final int IMPORT = 1, EXPORT = 2;
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService preview = Executors.newFixedThreadPool(2);
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final ArrayList<File> visibleFiles = new ArrayList<>();
    private File folder, opened, exportFile;
    private LinearLayout root;
    private TextView libraryCount, empty, pageLabel, status;
    private Button previous, next;
    private BaseAdapter adapter;
    private PageView pageView;
    private WebView documentView;
    private DocumentPreview document;
    private String filter = "";
    private int page, pageCount, screen;
    private volatile int request;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        folder = PdfProvider.library(this);
        folder.mkdirs();
        showLibrary();
        if (state != null) {
            String exporting = state.getString("export");
            if (exporting != null) exportFile = new File(folder, exporting);
            String name = state.getString("open");
            if (name != null) {
                File file = new File(folder, name);
                if (file.isFile()) open(file);
            }
        } else {
            handleIntent(getIntent());
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            importFiles(java.util.Collections.singletonList(intent.getData()), true, intent.getType());
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (opened != null) state.putString("open", opened.getName());
        if (exportFile != null) state.putString("export", exportFile.getName());
    }

    @Override protected void onDestroy() {
        ++request;
        preview.shutdownNow();
        reader.shutdownNow();
        files.shutdown();
        closeDocumentView();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (opened != null) showLibrary();
        else super.onBackPressed();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private Button button(String value, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(value);
        button.setTextColor(primary ? Color.WHITE : GREEN);
        button.setBackground(shape(primary ? GREEN : 0xffe4ebe3, 14));
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void startScreen() {
        ++screen;
        closeDocumentView();
        root = column();
        root.setBackgroundColor(PAPER);
        setContentView(root);
    }

    private void closeDocumentView() {
        document = null;
        if (documentView != null) {
            ((ViewGroup) documentView.getParent()).removeView(documentView);
            documentView.destroy();
            documentView = null;
        }
    }

    private void showLibrary() {
        opened = null;
        ++request;
        pageView = null;
        startScreen();
        root.setPadding(dp(18), dp(14), dp(18), dp(8));

        LinearLayout header = row();
        LinearLayout headings = column();
        TextView title = label("Документы", 30, INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        headings.addView(title);
        libraryCount = label("", 14, MUTED);
        headings.addView(libraryCount);
        header.addView(headings, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button("+ Добавить", true, this::pickDocuments));
        root.addView(header);

        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(16);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setHint("Поиск по имени");
        search.setText(filter);
        search.setPadding(dp(14), 0, dp(14), 0);
        search.setBackground(shape(0xffe9ebe3, 14));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(-1, dp(50));
        searchParams.setMargins(0, dp(18), 0, dp(10));
        root.addView(search, searchParams);

        FrameLayout area = new FrameLayout(this);
        root.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
        ListView list = new ListView(this);
        list.setDivider(null);
        area.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = label("", 17, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(18), 0, dp(18), 0);
        area.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        adapter = new BaseAdapter() {
            @Override public int getCount() { return visibleFiles.size(); }
            @Override public File getItem(int position) { return visibleFiles.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                FileRow item = recycled instanceof FileRow ? (FileRow) recycled : new FileRow();
                item.bind(getItem(position));
                return item;
            }
        };
        list.setAdapter(adapter);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                filter = s.toString();
                refreshLibrary();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        refreshLibrary();
    }

    private void refreshLibrary() {
        if (opened != null) return;
        visibleFiles.clear();
        File[] all = folder.listFiles(file -> file.isFile() && DocumentType.forName(file.getName()) != null);
        if (all != null) {
            Arrays.sort(all, Comparator.comparingLong(File::lastModified).reversed());
            String needle = filter.trim().toLowerCase(Locale.ROOT);
            for (File file : all) {
                if (file.getName().toLowerCase(Locale.ROOT).contains(needle)) visibleFiles.add(file);
            }
        }
        libraryCount.setText("Файлов: " + (all == null ? 0 : all.length));
        empty.setText(filter.trim().isEmpty() ? "Добавьте PDF, документы, таблицы или презентации." : "Файлы не найдены");
        empty.setVisibility(visibleFiles.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private final class FileRow extends LinearLayout {
        private final ImageView cover;
        private final TextView name, detail;
        private File file;

        FileRow() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(0, dp(4), 0, dp(4));
            LinearLayout card = row();
            card.setPadding(dp(10), dp(8), dp(8), dp(8));
            card.setBackground(shape(Color.WHITE, 16));
            addView(card, new LayoutParams(-1, -2));
            cover = new ImageView(MainActivity.this);
            cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cover.setBackground(shape(0xffedf0ea, 8));
            card.addView(cover, new LayoutParams(dp(56), dp(70)));
            LinearLayout text = column();
            text.setPadding(dp(12), 0, dp(6), 0);
            name = label("", 16, INK);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            detail = label("", 13, MUTED);
            detail.setPadding(0, dp(4), 0, 0);
            text.addView(name);
            text.addView(detail);
            card.addView(text, new LayoutParams(0, -2, 1));
            Button more = button("⋯", false, () -> options(file));
            more.setContentDescription("Действия с файлом");
            card.addView(more, new LayoutParams(dp(48), dp(48)));
            card.setOnClickListener(view -> open(file));
            card.setOnLongClickListener(view -> { options(file); return true; });
        }

        void bind(File item) {
            file = item;
            DocumentType type = DocumentType.forName(item.getName());
            name.setText(item.getName());
            detail.setText(android.text.format.Formatter.formatShortFileSize(MainActivity.this, item.length())
                    + "  ·  " + DateFormat.getDateInstance(DateFormat.SHORT).format(item.lastModified()));
            String key = item.getName() + "/" + item.lastModified() + "/" + item.length();
            if (key.equals(cover.getTag())) return;
            cover.setTag(key);
            Bitmap cached = thumbnails.get(key);
            if (cached != null) {
                cover.setImageBitmap(cached);
                return;
            }
            cover.setImageResource(dev.kiril.pdf.R.drawable.app_icon);
            int currentScreen = screen;
            preview.execute(() -> {
                try {
                    Bitmap bitmap = type == DocumentType.PDF
                            ? render(item, 0, 180).bitmap : documentThumbnail(item, type);
                    thumbnails.put(key, bitmap);
                    ui(() -> {
                        if (screen == currentScreen && key.equals(cover.getTag())) cover.setImageBitmap(bitmap);
                    });
                } catch (Exception | LinkageError ignored) {
                    // Keep the file icon if its contents cannot be previewed.
                }
            });
        }
    }

    private Bitmap documentThumbnail(File file, DocumentType type) {
        String text = "";
        try {
            text = DocumentPreview.read(file, type, true).excerpt();
        } catch (Exception | LinkageError ignored) {
            // The type label still identifies locked and unrecognized documents.
        }
        Bitmap bitmap = Bitmap.createBitmap(112, 140, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(0xffedf0ea);
        TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        title.setColor(GREEN);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        canvas.drawText(type.name(), 10, 28, title);
        TextPaint excerpt = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        excerpt.setColor(MUTED);
        excerpt.setTextSize(12);
        canvas.translate(10, 37);
        StaticLayout.Builder.obtain(text, 0, text.length(), excerpt, 92)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(6)
                .setEllipsize(android.text.TextUtils.TruncateAt.END).build().draw(canvas);
        return bitmap;
    }

    private void open(File file) {
        DocumentType type = DocumentType.forName(file.getName());
        if (!file.isFile() || type == null) return;
        opened = file;
        pageCount = 0;
        startScreen();

        LinearLayout header = row();
        header.setPadding(dp(8), dp(6), dp(8), dp(6));
        Button back = button("‹", false, this::showLibrary);
        back.setContentDescription("К списку файлов");
        header.addView(back);
        TextView title = label(file.getName(), 17, INK);
        title.setPadding(dp(10), 0, dp(10), 0);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button more = button("⋯", false, () -> options(opened));
        more.setContentDescription("Действия с файлом");
        header.addView(more);
        root.addView(header);

        FrameLayout area = new FrameLayout(this);
        root.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
        if (type == DocumentType.PDF) {
            pageView = new PageView(this, () -> move(-1), () -> move(1));
            pageView.setContentDescription("Страница PDF");
            area.addView(pageView, new FrameLayout.LayoutParams(-1, -1));
        } else {
            pageView = null;
            documentView = new WebView(this);
            documentView.getSettings().setAllowFileAccess(false);
            documentView.getSettings().setAllowContentAccess(false);
            documentView.getSettings().setBlockNetworkLoads(true);
            documentView.getSettings().setBuiltInZoomControls(true);
            documentView.getSettings().setDisplayZoomControls(false);
            documentView.setVisibility(View.INVISIBLE);
            area.addView(documentView, new FrameLayout.LayoutParams(-1, -1));
        }
        status = label("", 16, INK);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(26), 0, dp(26), 0);
        area.addView(status, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout footer = row();
        footer.setPadding(dp(8), dp(6), dp(8), dp(6));
        previous = button("‹", false, () -> move(-1));
        previous.setContentDescription("Предыдущая страница");
        next = button("›", false, () -> move(1));
        next.setContentDescription("Следующая страница");
        pageLabel = label("", 16, GREEN);
        pageLabel.setGravity(Gravity.CENTER);
        pageLabel.setMinHeight(dp(48));
        pageLabel.setOnClickListener(view -> jump());
        footer.addView(previous);
        footer.addView(pageLabel, new LinearLayout.LayoutParams(0, -2, 1));
        footer.addView(next);
        root.addView(footer);
        int saved = getPreferences(MODE_PRIVATE).getInt(file.getName(), 0);
        if (type == DocumentType.PDF) loadPage(saved);
        else loadDocument(file, type, saved);
    }

    private void loadDocument(File file, DocumentType type, int saved) {
        int token = ++request;
        updateControls();
        status.setText("Загрузка предпросмотра…");
        reader.execute(() -> {
            if (request != token) return;
            try {
                DocumentPreview result = DocumentPreview.read(file, type, false);
                ui(() -> {
                    if (token != request) return;
                    document = result;
                    pageCount = result.sections.size();
                    showSection(Math.max(0, Math.min(saved, pageCount - 1)));
                });
            } catch (Exception | LinkageError error) {
                android.util.Log.w("PdfShelf", "Document preview failed for " + type, error);
                ui(() -> {
                    if (token == request) status.setText("Не удалось создать предпросмотр.\nОткройте файл в другом приложении через меню ⋯.");
                });
            }
        });
    }

    private void showSection(int index) {
        page = index;
        String html = document.sections.get(index).html(document.limited);
        documentView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        documentView.setVisibility(View.VISIBLE);
        status.setVisibility(View.GONE);
        updateControls();
        getPreferences(MODE_PRIVATE).edit().putInt(opened.getName(), page).apply();
    }

    private void move(int offset) {
        if (pageCount > 0 && page + offset >= 0 && page + offset < pageCount) navigate(page + offset);
    }

    private void navigate(int index) {
        if (document == null) loadPage(index);
        else showSection(index);
    }

    private void jump() {
        if (pageCount == 0) return;
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1–" + pageCount);
        new AlertDialog.Builder(this).setTitle(document == null ? "Перейти к странице" : "Перейти к разделу").setView(input)
                .setNegativeButton("Отмена", null).setPositiveButton("Перейти", (dialog, which) -> {
                    try {
                        int index = Integer.parseInt(input.getText().toString()) - 1;
                        if (index < 0 || index >= pageCount) throw new NumberFormatException();
                        navigate(index);
                    } catch (NumberFormatException error) {
                        message("Введите число от 1 до " + pageCount);
                    }
                }).show();
    }

    private void loadPage(int index) {
        File file = opened;
        int token = ++request;
        page = index;
        updateControls();
        status.setText("Загрузка страницы…");
        status.setVisibility(View.VISIBLE);
        reader.execute(() -> {
            if (request != token) return;
            try {
                Rendered result = render(file, index, 2400);
                ui(() -> {
                    if (token != request) return;
                    pageCount = result.count;
                    page = result.index;
                    pageView.show(result.bitmap);
                    status.setVisibility(View.GONE);
                    updateControls();
                    getPreferences(MODE_PRIVATE).edit().putInt(file.getName(), page).apply();
                });
            } catch (IOException | RuntimeException error) {
                ui(() -> {
                    if (token != request) return;
                    pageView.show(null);
                    status.setText(error instanceof SecurityException
                            ? "Этот PDF защищён паролем."
                            : "Не удалось открыть страницу. Проверьте PDF-файл.");
                });
            }
        });
    }

    private void updateControls() {
        setEnabled(previous, pageCount > 0 && page > 0);
        setEnabled(next, pageCount > 0 && page + 1 < pageCount);
        pageLabel.setText(pageCount == 0 ? "—" : (page + 1) + " / " + pageCount);
    }

    private void setEnabled(Button button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .42f);
    }

    private static final class Rendered {
        final Bitmap bitmap;
        final int index, count;
        Rendered(Bitmap bitmap, int index, int count) {
            this.bitmap = bitmap;
            this.index = index;
            this.count = count;
        }
    }

    private Rendered render(File file, int index, int longestEdge) throws IOException {
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer;
        try {
            renderer = new PdfRenderer(descriptor);
        } catch (IOException | RuntimeException error) {
            descriptor.close();
            throw error;
        }
        try (PdfRenderer document = renderer) {
            int count = document.getPageCount();
            if (count == 0) throw new IOException("Empty PDF");
            int actualIndex = Math.max(0, Math.min(index, count - 1));
            try (PdfRenderer.Page source = document.openPage(actualIndex)) {
                float scale = (float) longestEdge / Math.max(source.getWidth(), source.getHeight());
                Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(source.getWidth() * scale)),
                        Math.max(1, Math.round(source.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return new Rendered(bitmap, actualIndex, count);
            }
        }
    }

    private void pickDocuments() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, DocumentType.mimeTypes());
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, IMPORT);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == EXPORT) {
            File source = exportFile;
            exportFile = null;
            if (result == RESULT_OK && source != null && data != null && data.getData() != null) {
                saveCopy(source, data.getData());
            }
        } else if (code == IMPORT && result == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip == null) {
                if (data.getData() != null) importFiles(java.util.Collections.singletonList(data.getData()), false, null);
            } else {
                ArrayList<Uri> selected = new ArrayList<>();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) selected.add(uri);
                }
                importFiles(selected, false, null);
            }
        }
    }

    private void importFiles(java.util.List<Uri> sources, boolean openWhenDone, String intentMime) {
        if (busy || sources.isEmpty()) return;
        busy = true;
        message("Добавление документов…");
        files.execute(() -> {
            File first = null;
            int failed = 0;
            for (Uri uri : sources) {
                try {
                    if (!"content".equals(uri.getScheme())) throw new IOException("Unsupported URI scheme");
                    String name = displayName(uri);
                    DocumentType type = DocumentType.forName(name);
                    if (type == null) type = DocumentType.forMime(getContentResolver().getType(uri));
                    if (type == null) type = DocumentType.forMime(intentMime);
                    if (type == null) throw new IOException("Unsupported document type");
                    File destination = uniqueFile(name, type);
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException("Missing stream");
                        addFile(input, destination);
                    }
                    if (first == null) first = destination;
                } catch (IOException | RuntimeException error) {
                    failed++;
                }
            }
            File added = first;
            int errors = failed;
            ui(() -> {
                busy = false;
                refreshLibrary();
                if (errors > 0) message("Не удалось добавить файлов: " + errors);
                else if (!openWhenDone) message("Добавлено файлов: " + sources.size());
                if (openWhenDone && added != null) open(added);
            });
        });
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                return cursor.getString(0);
            }
        } catch (RuntimeException ignored) {
            // Some providers support streaming without exposing metadata.
        }
        String path = uri.getLastPathSegment();
        return path != null && DocumentType.forName(path) != null ? path : "Документ";
    }

    private String safeStem(String value, DocumentType type) {
        String name = value.replace('/', '_').replace('\\', '_').replaceAll("[\\p{Cntrl}]", "").trim();
        name = type.stem(name).trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "Документ";
        int count = name.codePointCount(0, name.length());
        if (count > 55) name = name.substring(0, name.offsetByCodePoints(0, 55));
        return name;
    }

    private File uniqueFile(String value, DocumentType type) {
        String stem = safeStem(value, type);
        File candidate = new File(folder, stem + type.extension);
        for (int number = 2; candidate.exists(); number++) {
            candidate = new File(folder, stem + " (" + number + ")" + type.extension);
        }
        return candidate;
    }

    private void addFile(InputStream input, File destination) throws IOException {
        File temp = File.createTempFile("import-", ".tmp", folder);
        try {
            try (OutputStream output = new FileOutputStream(temp)) {
                transfer(input, output);
            }
            if (temp.length() == 0 || !temp.renameTo(destination)) throw new IOException("Import failed");
        } finally {
            temp.delete();
        }
    }

    private void transfer(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[65536];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
    }

    private void options(File file) {
        if (file == null || busy || !file.isFile()) return;
        String[] actions = DocumentType.forName(file.getName()) == DocumentType.PDF
                ? new String[]{"Сохранить как…", "Переименовать", "Отправить…", "Копировать в библиотеке", "Удалить"}
                : new String[]{"Сохранить как…", "Переименовать", "Отправить…", "Копировать в библиотеке", "Удалить", "Открыть в другом приложении…"};
        new AlertDialog.Builder(this).setTitle(file.getName()).setItems(actions, (dialog, choice) -> {
            switch (choice) {
                case 0: export(file); break;
                case 1: rename(file); break;
                case 2: share(file); break;
                case 3: duplicate(file); break;
                case 4: delete(file); break;
                case 5: openExternally(file); break;
            }
        }).show();
    }

    private void export(File file) {
        exportFile = file;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(DocumentType.forName(file.getName()).mime)
                .putExtra(Intent.EXTRA_TITLE, file.getName());
        startActivityForResult(intent, EXPORT);
    }

    private void saveCopy(File file, Uri destination) {
        busy = true;
        files.execute(() -> {
            boolean success = false;
            try (InputStream input = new FileInputStream(file)) {
                try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException("Missing destination");
                    transfer(input, output);
                }
                success = true;
            } catch (IOException | RuntimeException ignored) {
                // The provider may be unavailable or out of storage.
            }
            boolean saved = success;
            ui(() -> {
                busy = false;
                message(saved ? "Копия сохранена" : "Не удалось сохранить копию");
            });
        });
    }

    private void rename(File file) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        String oldName = file.getName();
        DocumentType type = DocumentType.forName(oldName);
        String stem = type.stem(oldName);
        input.setText(stem);
        input.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Переименовать файл")
                .setView(input).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) {
                input.setError("Введите имя");
                return;
            }
            File target = new File(folder, safeStem(value, type) + type.extension);
            if (target.equals(file)) {
                dialog.dismiss();
                return;
            }

            if (target.exists()) {
                input.setError("Файл с таким именем уже есть");
                return;
            }
            if (!file.renameTo(target)) {
                input.setError("Не удалось переименовать файл");
                return;
            }
            revokeUriPermission(PdfProvider.uri(file), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            int lastPage = getPreferences(MODE_PRIVATE).getInt(oldName, 0);
            getPreferences(MODE_PRIVATE).edit().remove(oldName).putInt(target.getName(), lastPage).apply();
            dialog.dismiss();
            if (file.equals(opened)) open(target);
            else refreshLibrary();
        });
    }

    private void share(File file) {
        Uri uri = PdfProvider.uri(file);
        Intent intent = new Intent(Intent.ACTION_SEND).setType(DocumentType.forName(file.getName()).mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newUri(getContentResolver(), file.getName(), uri));
        startActivity(Intent.createChooser(intent, "Отправить файл"));
    }

    private void openExternally(File file) {
        Uri uri = PdfProvider.uri(file);
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, DocumentType.forName(file.getName()).mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(view, "Открыть файл");
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                new ComponentName[]{new ComponentName(this, MainActivity.class)});
        try {
            startActivity(chooser);
        } catch (ActivityNotFoundException error) {
            message("Нет приложения для открытия файла");
        }
    }

    private void duplicate(File file) {
        busy = true;
        files.execute(() -> {
            boolean success = false;
            try (InputStream input = new FileInputStream(file)) {
                addFile(input, uniqueFile(file.getName(), DocumentType.forName(file.getName())));
                success = true;
            } catch (IOException | RuntimeException ignored) {
                // Report the failure on the main thread.
            }
            boolean copied = success;
            ui(() -> {
                busy = false;
                refreshLibrary();
                message(copied ? "Копия добавлена в библиотеку" : "Не удалось скопировать файл");
            });
        });
    }

    private void delete(File file) {
        new AlertDialog.Builder(this).setTitle("Удалить из библиотеки?")
                .setMessage(file.getName())
                .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, choice) -> {
                    if (file.delete()) {
                        revokeUriPermission(PdfProvider.uri(file), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        getPreferences(MODE_PRIVATE).edit().remove(file.getName()).apply();
                        if (file.equals(opened)) showLibrary();
                        else refreshLibrary();
                    } else {
                        message("Не удалось удалить файл");
                    }
                }).show();
    }

    private void ui(Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) action.run();
        });
    }

    private void message(String value) {
        Toast.makeText(this, value, Toast.LENGTH_SHORT).show();
    }
}
