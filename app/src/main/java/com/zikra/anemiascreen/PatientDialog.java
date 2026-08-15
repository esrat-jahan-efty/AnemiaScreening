package com.zikra.anemiascreen;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.text.TextUtils;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.zikra.anemiascreen.databinding.DialogPatientBinding;
import com.zikra.anemiascreen.db.ScanRecord;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * The name / age / sex / date form. One implementation, used both when a result
 * is first saved and when an existing record is edited, so the two can never
 * drift apart.
 */
public final class PatientDialog {

    public interface OnConfirm {
        void confirm(ScanRecord r);
    }

    private PatientDialog() { }

    /**
     * Edits {@code r} in place and hands it back only if the user confirms.
     * Cancelling leaves the record untouched.
     */
    public static void show(Activity a, int titleRes, int confirmRes,
                            ScanRecord r, OnConfirm cb) {

        DialogPatientBinding b = DialogPatientBinding.inflate(a.getLayoutInflater());

        b.fldName.setText(r.name);
        if (r.age > 0) b.fldAge.setText(String.valueOf(r.age));
        b.sexGroup.check(ScanRecord.SEX_MALE.equals(r.sex) ? R.id.btnMale : R.id.btnFemale);

        final Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(r.takenAt);
        b.btnDate.setText(pretty(cal.getTime()));
        b.btnDate.setOnClickListener(v -> new DatePickerDialog(a,
                (picker, y, m, d) -> {
                    cal.set(Calendar.YEAR, y);
                    cal.set(Calendar.MONTH, m);
                    cal.set(Calendar.DAY_OF_MONTH, d);
                    b.btnDate.setText(pretty(cal.getTime()));
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)).show());

        new MaterialAlertDialogBuilder(a)
                .setTitle(titleRes)
                .setView(b.getRoot())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(confirmRes, (d, w) -> {
                    r.name = text(b.fldName.getText());
                    r.age = number(text(b.fldAge.getText()));
                    r.sex = b.sexGroup.getCheckedButtonId() == R.id.btnMale
                            ? ScanRecord.SEX_MALE : ScanRecord.SEX_FEMALE;
                    r.takenAt = cal.getTimeInMillis();
                    cb.confirm(r);
                })
                .show();
    }

    private static String pretty(Date d) {
        return new SimpleDateFormat("d MMMM yyyy", Locale.US).format(d);
    }

    private static String text(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    /** Blank or nonsense age is stored as 0, which the list renders as "no age". */
    private static int number(String s) {
        if (TextUtils.isEmpty(s)) return 0;
        try {
            int v = Integer.parseInt(s);
            return v > 0 && v < 130 ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
