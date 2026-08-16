package com.esrat.anemiascreen.db;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** One saved screening: who was scanned, when, and what the model said. */
public class ScanRecord {

    public static final String SEX_MALE = "Male";
    public static final String SEX_FEMALE = "Female";

    public long id = -1;            // -1 until inserted
    public String name = "";
    public int age;                 // 0 = not given
    public String sex = SEX_FEMALE;
    public long takenAt = System.currentTimeMillis();

    public boolean anemic;
    public double probability;      // P(anemic), 0..1
    public String band = "";        // Severe / Moderate / Mild / Normal
    public double hb;               // kept for the record only; never shown
    public byte[] thumb;            // JPEG of the analysed ROI crop

    public String displayName() {
        return name == null || name.trim().isEmpty() ? "Unnamed" : name.trim();
    }

    /** "Female · 24" — the age half is dropped when it was left blank. */
    public String subtitle() {
        return age > 0 ? sex + " · " + age : sex;
    }

    public String dateText() {
        return new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(takenAt));
    }

    public String probText() {
        return String.format(Locale.US, "%.1f%%", probability * 100.0);
    }
}
