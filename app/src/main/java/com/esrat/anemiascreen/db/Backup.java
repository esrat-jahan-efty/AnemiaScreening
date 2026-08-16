package com.esrat.anemiascreen.db;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Export and restore of the screening register.
 *
 * The database itself lives in app-private storage, which Android erases on
 * uninstall. These records are meant to outlive the install, so every change
 * also rewrites a mirror copy into shared Documents/AnemiaScreen, and the user
 * can write a copy anywhere else through the system file picker.
 *
 * The archive is a plain ZIP:
 *
 *   records.csv     one row per screening, openable in Excel
 *   photos/0001.jpg the analysed conjunctiva crop for that row
 *
 * Nothing here is compressed cleverly or encrypted — the point is that the file
 * is still readable in five years by something other than this app.
 */
public final class Backup {

    public static final String FOLDER = "AnemiaScreen";
    /** The always-current mirror. Overwritten in place, never accumulates. */
    public static final String MIRROR_NAME = "com.efty.com.efty.anemiascreen-records.zip";

    private static final String PREFS = "com.efty.com.efty.anemiascreen";
    private static final String KEY_MIRROR = "mirror_path";

    private static final String CSV = "records.csv";
    private static final String PHOTOS = "photos/";
    private static final String[] HEADER = {
            "name", "age", "sex", "date", "timestamp",
            "verdict", "probability", "band", "hb", "photo"
    };

    private Backup() { }

    /** Outcome of an import, for reporting back to the user. */
    public static final class Imported {
        public int added;
        public int duplicates;
        public String error;
    }

    /** Suggested name for a manual export, e.g. com.efty.com.efty.anemiascreen-records-2026-08-05.zip. */
    public static String exportName() {
        return "com.efty.com.efty.anemiascreen-records-"
                + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ".zip";
    }

    // ------------------------------------------------------------- writing

    public static void write(Context ctx, OutputStream raw) throws IOException {
        List<ScanRecord> rows = RecordsDb.get(ctx).all();
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

        try (ZipOutputStream zip = new ZipOutputStream(raw)) {
            // String.join is API 26; minSdk here is 24.
            StringBuilder csv = new StringBuilder();
            for (int h = 0; h < HEADER.length; h++) {
                if (h > 0) csv.append(',');
                csv.append(HEADER[h]);
            }
            csv.append('\n');

            int i = 0;
            for (ScanRecord r : rows) {
                i++;
                String photo = r.thumb == null ? ""
                        : PHOTOS + String.format(Locale.US, "%04d.jpg", i);

                csv.append(quote(r.displayName())).append(',')
                   .append(r.age > 0 ? String.valueOf(r.age) : "").append(',')
                   .append(quote(r.sex)).append(',')
                   .append(day.format(new Date(r.takenAt))).append(',')
                   .append(r.takenAt).append(',')
                   .append(r.anemic ? "Anemic" : "Not anemic").append(',')
                   .append(String.format(Locale.US, "%.4f", r.probability)).append(',')
                   .append(quote(r.band)).append(',')
                   .append(String.format(Locale.US, "%.2f", r.hb)).append(',')
                   .append(photo).append('\n');

                if (r.thumb != null) {
                    zip.putNextEntry(new ZipEntry(photo));
                    zip.write(r.thumb);
                    zip.closeEntry();
                }
            }

            zip.putNextEntry(new ZipEntry(CSV));
            zip.write(csv.toString().getBytes("UTF-8"));
            zip.closeEntry();
        }
    }

    // ------------------------------------------------------------- reading

    /**
     * Adds every row in the archive that is not already present. A record is
     * considered the same if its timestamp and probability match, so importing
     * the same file twice is harmless.
     */
    public static Imported read(Context ctx, InputStream raw) {
        Imported out = new Imported();
        byte[] csvBytes = null;
        Map<String, byte[]> photos = new HashMap<>();

        try (ZipInputStream zip = new ZipInputStream(raw)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                byte[] data = drain(zip);
                if (CSV.equalsIgnoreCase(e.getName())) csvBytes = data;
                else if (e.getName().startsWith(PHOTOS)) photos.put(e.getName(), data);
            }
        } catch (Exception ex) {
            out.error = "That file could not be read as an AnemiaScreen backup.";
            return out;
        }

        if (csvBytes == null) {
            out.error = "No records.csv inside that ZIP.";
            return out;
        }

        RecordsDb db = RecordsDb.get(ctx);
        Set<String> existing = new HashSet<>();
        for (ScanRecord r : db.all()) existing.add(key(r.takenAt, r.probability));

        try {
            List<String> lines = splitLines(new String(csvBytes, "UTF-8"));
            if (lines.isEmpty()) { out.error = "records.csv is empty."; return out; }

            List<String> head = parseRow(lines.get(0));
            Map<String, Integer> col = new HashMap<>();
            for (int i = 0; i < head.size(); i++) {
                col.put(head.get(i).trim().toLowerCase(Locale.US), i);
            }
            if (!col.containsKey("name")) {
                out.error = "records.csv has no 'name' column.";
                return out;
            }

            for (int i = 1; i < lines.size(); i++) {
                List<String> f = parseRow(lines.get(i));
                if (f.isEmpty()) continue;

                ScanRecord r = new ScanRecord();
                r.name = get(f, col, "name");
                r.age = intOf(get(f, col, "age"));
                String sex = get(f, col, "sex");
                r.sex = ScanRecord.SEX_MALE.equalsIgnoreCase(sex)
                        ? ScanRecord.SEX_MALE : ScanRecord.SEX_FEMALE;
                r.takenAt = timeOf(get(f, col, "timestamp"), get(f, col, "date"));
                r.anemic = "Anemic".equalsIgnoreCase(get(f, col, "verdict"));
                r.probability = doubleOf(get(f, col, "probability"));
                r.band = get(f, col, "band");
                r.hb = doubleOf(get(f, col, "hb"));

                String photo = get(f, col, "photo");
                if (!photo.isEmpty()) r.thumb = photos.get(photo);

                if (existing.contains(key(r.takenAt, r.probability))) {
                    out.duplicates++;
                } else {
                    db.insert(r);
                    existing.add(key(r.takenAt, r.probability));
                    out.added++;
                }
            }
        } catch (Exception ex) {
            out.error = "records.csv could not be parsed.";
        }
        return out;
    }

    // ------------------------------------------------------------- mirror

    /**
     * True when the mirror needs the legacy storage permission first. Android 10
     * and newer write through MediaStore and need nothing.
     */
    public static boolean needsLegacyPermission(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(ctx,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE)
                   != PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Rewrites Documents/AnemiaScreen/com.efty.com.efty.anemiascreen-records.zip. Call it after
     * every change; failure is not fatal, the register is still in the database.
     *
     * @return the path shown to the user, or null if it could not be written.
     */
    public static String mirror(Context ctx) {
        try {
            String path;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                path = mirrorViaMediaStore(ctx);
            } else {
                if (needsLegacyPermission(ctx)) return null;
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOCUMENTS), FOLDER);
                if (!dir.exists() && !dir.mkdirs()) return null;
                try (OutputStream os = new FileOutputStream(new File(dir, MIRROR_NAME))) {
                    write(ctx, os);
                }
                path = path();
            }
            if (path != null) {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                   .edit().putString(KEY_MIRROR, path).apply();
            }
            return path;
        } catch (Exception e) {
            return null;
        }
    }

    /** Where the last successful mirror went, or null if there has not been one. */
    public static String lastMirror(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                  .getString(KEY_MIRROR, null);
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static String mirrorViaMediaStore(Context ctx) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        Uri collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String rel = Environment.DIRECTORY_DOCUMENTS + File.separator + FOLDER;

        Uri target = null;
        try (Cursor c = cr.query(collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND "
                        + MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
                new String[]{rel + "%", MIRROR_NAME}, null)) {
            if (c != null && c.moveToFirst()) {
                target = ContentUris.withAppendedId(collection, c.getLong(0));
            }
        }

        // "wt" truncates. Without it a shorter archive would leave stale bytes
        // trailing the new one. Not every provider implements it, so if it is
        // refused the old entry is dropped and rewritten from scratch.
        if (target != null) {
            try (OutputStream os = cr.openOutputStream(target, "wt")) {
                if (os != null) {
                    write(ctx, os);
                    return path();
                }
            } catch (Exception ignored) { }
            cr.delete(target, null, null);
            target = null;
        }

        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, MIRROR_NAME);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        target = cr.insert(collection, v);
        if (target == null) return null;

        try (OutputStream os = cr.openOutputStream(target, "w")) {
            if (os == null) return null;
            write(ctx, os);
        }
        return path();
    }

    private static String path() {
        return "Documents/" + FOLDER + "/" + MIRROR_NAME;
    }

    // -------------------------------------------------------------- helpers

    private static String key(long takenAt, double prob) {
        return takenAt + "|" + String.format(Locale.US, "%.4f", prob);
    }

    private static byte[] drain(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String quote(String s) {
        if (s == null) s = "";
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String get(List<String> row, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        return i == null || i >= row.size() ? "" : row.get(i).trim();
    }

    private static int intOf(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static double doubleOf(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return 0; }
    }

    /** Prefers the exact millisecond stamp; falls back to the readable date. */
    private static long timeOf(String stamp, String date) {
        try {
            long v = Long.parseLong(stamp.trim());
            if (v > 0) return v;
        } catch (Exception ignored) { }
        try {
            return new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date.trim()).getTime();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    /** Splits on newlines that are not inside a quoted field. */
    private static List<String> splitLines(String csv) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            if (!inQuotes && (c == '\n' || c == '\r')) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /** Minimal RFC-4180 row parser: quoted fields, "" for a literal quote. */
    private static List<String> parseRow(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else inQuotes = false;
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }
}
