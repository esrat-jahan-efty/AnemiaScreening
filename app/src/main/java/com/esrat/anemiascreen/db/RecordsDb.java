package com.esrat.anemiascreen.db;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * The local screening register. Plain SQLite on purpose: no Room, no annotation
 * processor, nothing new for Gradle to resolve — the build stays exactly as it
 * was. The database never leaves the phone.
 */
public final class RecordsDb extends SQLiteOpenHelper {

    private static final String FILE = "com.efty.com.efty.anemiascreen.db";
    private static final int VERSION = 1;
    private static final String T = "scans";

    private static RecordsDb instance;

    public static synchronized RecordsDb get(Context ctx) {
        if (instance == null) instance = new RecordsDb(ctx.getApplicationContext());
        return instance;
    }

    private RecordsDb(Context ctx) {
        super(ctx, FILE, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + T + " ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "name TEXT NOT NULL DEFAULT '',"
                + "age INTEGER NOT NULL DEFAULT 0,"
                + "sex TEXT NOT NULL DEFAULT '',"
                + "taken_at INTEGER NOT NULL,"
                + "anemic INTEGER NOT NULL DEFAULT 0,"
                + "prob REAL NOT NULL DEFAULT 0,"
                + "band TEXT NOT NULL DEFAULT '',"
                + "hb REAL NOT NULL DEFAULT 0,"
                + "thumb BLOB)");
        db.execSQL("CREATE INDEX idx_taken_at ON " + T + " (taken_at DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) {
        // Schema v1 only. Saved screenings are user data, so future versions
        // must migrate rather than drop the table.
    }

    /** Inserts and stamps the record with its new id. */
    public long insert(ScanRecord r) {
        r.id = getWritableDatabase().insert(T, null, values(r));
        return r.id;
    }

    /** Updates the editable fields. The result itself is never rewritten. */
    public void updateDetails(ScanRecord r) {
        ContentValues v = new ContentValues();
        v.put("name", r.name == null ? "" : r.name);
        v.put("age", r.age);
        v.put("sex", r.sex);
        v.put("taken_at", r.takenAt);
        getWritableDatabase().update(T, v, "_id=?", new String[]{String.valueOf(r.id)});
    }

    public void delete(long id) {
        getWritableDatabase().delete(T, "_id=?", new String[]{String.valueOf(id)});
    }

    /** Newest first. */
    public List<ScanRecord> all() {
        List<ScanRecord> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query(
                T, null, null, null, null, null, "taken_at DESC, _id DESC")) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    private static ContentValues values(ScanRecord r) {
        ContentValues v = new ContentValues();
        v.put("name", r.name == null ? "" : r.name);
        v.put("age", r.age);
        v.put("sex", r.sex);
        v.put("taken_at", r.takenAt);
        v.put("anemic", r.anemic ? 1 : 0);
        v.put("prob", r.probability);
        v.put("band", r.band);
        v.put("hb", r.hb);
        v.put("thumb", r.thumb);
        return v;
    }

    private static ScanRecord read(Cursor c) {
        ScanRecord r = new ScanRecord();
        r.id = c.getLong(c.getColumnIndexOrThrow("_id"));
        r.name = c.getString(c.getColumnIndexOrThrow("name"));
        r.age = c.getInt(c.getColumnIndexOrThrow("age"));
        r.sex = c.getString(c.getColumnIndexOrThrow("sex"));
        r.takenAt = c.getLong(c.getColumnIndexOrThrow("taken_at"));
        r.anemic = c.getInt(c.getColumnIndexOrThrow("anemic")) != 0;
        r.probability = c.getDouble(c.getColumnIndexOrThrow("prob"));
        r.band = c.getString(c.getColumnIndexOrThrow("band"));
        r.hb = c.getDouble(c.getColumnIndexOrThrow("hb"));
        r.thumb = c.getBlob(c.getColumnIndexOrThrow("thumb"));
        return r;
    }
}
