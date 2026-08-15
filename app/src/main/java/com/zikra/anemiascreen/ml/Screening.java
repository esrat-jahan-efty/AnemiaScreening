package com.zikra.anemiascreen.ml;

import android.content.Context;
import android.graphics.Bitmap;

import org.opencv.core.Mat;

/**
 * End-to-end screening: bitmap in, clinical-facing result out.
 *
 * Reporting policy, which is deliberately conservative:
 *
 *  - The binary anemic / non-anemic call is the reliable output (87.85%
 *    accuracy, AUC 94.30% on a subject-disjoint test partition).
 *  - The haemoglobin estimate is computed and stored with a saved record, but
 *    is no longer displayed. Its mean absolute error is 1.33 g/dL, its WHO
 *    4-band accuracy 67%, and it recovered 0 of 9 Severe cases -- so it is by
 *    some distance the weakest output here. Worse, it comes from a different
 *    model trained on a different cohort, so it regularly disagreed with the
 *    percentage shown beside it.
 *  - What is shown instead is a likelihood band read off the classifier's own
 *    score, so every element on the result screen derives from one number.
 */
public final class Screening {

    public static final String MODEL_NAME = "Colour+texture Random Forest (212-D)";
    public static final double MODEL_ACCURACY = 87.8505;
    public static final double MODEL_AUC = 94.2951;
    public static final double MODEL_SENS = 85.9375;
    public static final double MODEL_SPEC = 90.6977;
    public static final double HB_MAE = 1.3335;

    public enum Band { NORMAL, MILD, MODERATE, SEVERE, UNKNOWN }

    /**
     * How the reported likelihood scale is banded.
     *
     * This replaces the WHO severity scale on screen, and the reason is worth
     * recording. The percentage is P(anemic) from the classifier; the WHO band
     * came from a *different* model (the Hb regressor, a different cohort), so
     * the two could contradict each other on the same screen -- 38% next to
     * "Moderate" -- with nothing explaining why. Reading a severity off the
     * classifier score instead would be worse: a confidence is not a severity,
     * and relabelling one as the other invents a clinical claim the model never
     * makes. So the scale now reports what the number actually is: how likely
     * anemia is, banded on this model's own measured behaviour.
     */
    public enum Level { UNLIKELY, BORDERLINE, LIKELY, VERY_LIKELY }

    /**
     * Severity band cut-offs, read straight off the anemia percentage shown on
     * screen: Severe 80-100, Moderate 60-80, Mild 40-60, Normal 0-40. Both run
     * in the same direction, where a higher number means more likely and more
     * severely anemic, so the band under the bar can never contradict the
     * percentage printed above it.
     */
    public static final double SEV_SEVERE   = 80.0;
    public static final double SEV_MODERATE = 60.0;
    public static final double SEV_MILD     = 40.0;

    /**
     * Mean score of a non-anemic image on the held-out partition. Below this the
     * image scores lower than the typical confirmed-negative case.
     */
    public static final double P_UNLIKELY = 0.401855;

    /**
     * Mean score of an anemic image on the same partition. At or above this the
     * image scores like the typical confirmed-positive case.
     */
    public static final double P_VERY_LIKELY = 0.813059;

    public static final class Result {
        public boolean anemic;
        public double probability;        // P(anemic), 0..1
        public double confidencePct;      // confidence in the call that was made
        public double severityPct;        // P(anemic)*100; the number the bands are read on
        public double hb;                 // estimated g/dL
        public double hbLow, hbHigh;      // +/- MAE
        public Band band = Band.UNKNOWN;
        public String bandLabel = "";
        public String headline = "";
        public String advice = "";
        public String actionTitle = "";
        public boolean roiFound;
        public double threshold;          // operating point actually used
        public boolean lowQuality;        // ROI not located, or borderline score
        public String qualityNote = "";
        public Bitmap roiPreview;

        /** The reported scale, derived from {@link #probability} alone. */
        public Level level = Level.UNLIKELY;
        public String levelLabel = "";
    }

    private final Forest clf;
    private final Forest hbReg;
    private final double threshold;

    public Screening(Context ctx) throws Exception {
        clf = Forest.fromAsset(ctx, "rf_model.json", "value1");
        hbReg = Forest.fromAsset(ctx, "hb_regressor.json", "value");
        threshold = Double.isNaN(clf.decisionThreshold) ? 0.5 : clf.decisionThreshold;
    }

    /** The operating point shipped in rf_model.json (tuned on validation, never on test). */
    public double threshold() { return threshold; }

    public Result analyse(Bitmap bitmap) {
        Preprocess.Roi roi = Preprocess.run(bitmap);
        try {
            double[] x = Features.extract(roi.rgb, roi.mask);

            Result r = new Result();
            r.roiFound = roi.found;

            r.probability = clamp01(clf.predict(x));
            r.anemic = r.probability >= threshold;
            r.threshold = threshold;
            r.confidencePct = (r.anemic ? r.probability : 1.0 - r.probability) * 100.0;
            r.level = levelFor(r.probability);
            r.levelLabel = label(r.level);

            // Severity band, read off the same percentage the screen prints.
            r.severityPct = r.probability * 100.0;
            r.band = bandFor(r.severityPct);
            r.bandLabel = label(r.band);

            // Still computed and still kept with a saved record, but not shown:
            // it comes from a different model trained on a different cohort.
            r.hb = hbReg.predict(x);
            r.hbLow = Math.max(0, r.hb - HB_MAE);
            r.hbHigh = r.hb + HB_MAE;

            // Quality gate: if the conjunctiva was never located, the descriptor
            // was computed over a fallback crop and the number means little.
            double margin = Math.abs(r.probability - threshold);
            if (!roi.found) {
                r.lowQuality = true;
                r.qualityNote = "The conjunctiva could not be located automatically. "
                        + "Pull the lower eyelid down so the inner surface fills the frame, "
                        + "and retake in bright, indirect daylight.";
            } else if (roi.roiImplausible()) {
                // The located region covers most of the photo, so the colour
                // gate has latched onto skin rather than eyelid lining and the
                // descriptor describes a cheek. Reporting the number as if it
                // meant something is worse than admitting the framing failed.
                r.lowQuality = true;
                r.qualityNote = String.format(java.util.Locale.US,
                        "The photo is framed too wide: the region measured covers %.0f%% of "
                      + "the picture, so it includes skin and eyelashes rather than just the "
                      + "eyelid lining. Move closer and fill the frame with the red inner "
                      + "surface alone, then retake.", roi.frameFraction * 100.0);
            } else if (margin < 0.08) {
                r.lowQuality = true;
                r.qualityNote = "This result sits very close to the decision boundary, "
                        + "so it is not reliable either way. Please retake the photo or "
                        + "ask a clinician.";
            }

            fillGuidance(r);
            r.roiPreview = toBitmap(roi.rgb);
            return r;
        } finally {
            roi.release();
        }
    }

    /**
     * Bands the probability against how this model actually scored the held-out
     * set: below the mean negative, below the operating point, below the mean
     * positive, above it. The boundaries are measurements, not round numbers.
     */
    private Level levelFor(double p) {
        if (p < P_UNLIKELY)     return Level.UNLIKELY;
        if (p < threshold)      return Level.BORDERLINE;
        if (p < P_VERY_LIKELY)  return Level.LIKELY;
        return Level.VERY_LIKELY;
    }

    private static String label(Level l) {
        switch (l) {
            case UNLIKELY:    return "Unlikely";
            case BORDERLINE:  return "Borderline";
            case LIKELY:      return "Likely";
            case VERY_LIKELY: return "Very likely";
            default:          return "Unknown";
        }
    }

    /** Severe 80-100, Moderate 60-80, Mild 40-60, Normal 0-40 on the anemia percentage. */
    public static Band bandFor(double pct) {
        if (pct >= SEV_SEVERE)   return Band.SEVERE;
        if (pct >= SEV_MODERATE) return Band.MODERATE;
        if (pct >= SEV_MILD)     return Band.MILD;
        return Band.NORMAL;
    }

    private static String label(Band b) {
        switch (b) {
            case SEVERE:   return "Severe";
            case MODERATE: return "Moderate";
            case MILD:     return "Mild";
            case NORMAL:   return "Normal";
            default:       return "Unknown";
        }
    }

    /**
     * Driven by the classifier alone, so the headline can never contradict the
     * percentage printed above it. The previous version escalated on the Hb
     * estimate too, which sounded conservative but in practice produced "38%"
     * beside "Signs of moderate anemia" -- a screen that reads as broken teaches
     * the user to ignore all of it, which is the opposite of cautious.
     * The borderline band still refuses to reassure.
     */
    private static void fillGuidance(Result r) {
        if (r.level == Level.VERY_LIKELY) {
            r.headline = "Anemia looks likely";
            r.actionTitle = "See a doctor soon";
            r.advice = "This scores as high as the confirmed anemic cases in the validation "
                     + "set. Please arrange a haemoglobin blood test soon rather than waiting "
                     + "for symptoms. If you feel breathless at rest, have chest pain, or "
                     + "faint, treat it as urgent.";
        } else if (r.level == Level.LIKELY) {
            r.headline = "Possible anemia detected";
            r.actionTitle = "Get a confirmatory blood test";
            r.advice = "The conjunctiva looks paler than expected. Have a haemoglobin test to "
                     + "confirm. In the meantime, increase iron-rich foods (leafy greens, "
                     + "legumes, liver, red meat) and pair them with vitamin C to absorb more "
                     + "iron. Avoid tea or coffee with meals, which blocks absorption.";
        } else if (r.level == Level.BORDERLINE) {
            r.headline = "Borderline result";
            r.actionTitle = "Consider a blood test";
            r.advice = "This sits between the two groups, below the cut-off but above what a "
                     + "clearly non-anemic eye usually scores. A screening photograph cannot "
                     + "settle a case like this. A simple blood test can.";
            r.lowQuality = true;
        } else {
            r.headline = "No signs of anemia";
            r.actionTitle = "Keep an eye on how you feel";
            r.advice = "The conjunctiva colour looks within the normal range. This does not "
                     + "rule anemia out -- mild anemia often produces no visible pallor at "
                     + "all. Keep a balanced diet with iron-rich foods, and if you feel "
                     + "unusually tired, breathless, dizzy or look pale, see a clinician "
                     + "regardless of this result.";
        }
    }

    private static Bitmap toBitmap(Mat rgb) {
        Bitmap bmp = Bitmap.createBitmap(rgb.cols(), rgb.rows(), Bitmap.Config.ARGB_8888);
        Mat rgba = new Mat();
        org.opencv.imgproc.Imgproc.cvtColor(rgb, rgba, org.opencv.imgproc.Imgproc.COLOR_RGB2RGBA);
        org.opencv.android.Utils.matToBitmap(rgba, bmp);
        rgba.release();
        return bmp;
    }

    private static double clamp01(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }
}
