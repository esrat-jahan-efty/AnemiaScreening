package com.zikra.anemiascreen.ml;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;

/**
 * Verifies that this Java port reproduces the Python training pipeline.
 *
 * The 212-D descriptor is the fragile part of shipping this model: a wrong LBP
 * bin edge, a percentile interpolated differently, or an off-by-one in the GLCM
 * offsets all degrade accuracy silently -- the app keeps returning plausible
 * numbers that are simply wrong.
 *
 * assets/selftest.json holds descriptors and Random Forest probabilities that
 * the notebook computed for a set of deterministic synthetic images. This class
 * regenerates those exact images in Java, runs them through
 * {@link Features}/{@link Forest}, and reports the largest disagreement.
 */
public final class SelfTest {

    public static final class Report {
        public boolean passed;
        public int cases;
        public double maxFeatureDelta;
        public String worstFeature = "";
        public double maxProbDelta;
        public String detail = "";
    }

    private SelfTest() {}

    public static Report run(Context ctx) {
        Report rep = new Report();
        StringBuilder sb = new StringBuilder();
        try {
            JSONObject root = new JSONObject(readAsset(ctx, "selftest.json"));
            double tolF = root.getDouble("tolerance_feature");
            double tolP = root.getDouble("tolerance_probability");
            JSONArray names = root.getJSONArray("feature_names");
            JSONArray cases = root.getJSONArray("cases");

            Forest clf = Forest.fromAsset(ctx, "rf_model.json", "value1");
            rep.cases = cases.length();

            for (int c = 0; c < cases.length(); c++) {
                JSONObject cs = cases.getJSONObject(c);
                int seed = cs.getInt("seed");
                int pallor = cs.getInt("pallor");

                Mat raw = synth(seed, pallor);
                Preprocess.Roi roi = runPipeline(raw);
                double[] got = Features.extract(roi.rgb, roi.mask);
                double prob = clf.predict(got);
                roi.release();
                raw.release();

                JSONArray want = cs.getJSONArray("features");
                for (int i = 0; i < want.length() && i < got.length; i++) {
                    double w = want.getDouble(i);
                    // relative for large-magnitude features, absolute for the
                    // normalised ones that live near zero
                    double scale = Math.max(1.0, Math.abs(w));
                    double d = Math.abs(w - got[i]) / scale;
                    if (d > rep.maxFeatureDelta) {
                        rep.maxFeatureDelta = d;
                        rep.worstFeature = names.getString(i);
                    }
                }
                double pd = Math.abs(cs.getDouble("probability") - prob);
                if (pd > rep.maxProbDelta) rep.maxProbDelta = pd;

                sb.append(String.format(Locale.US, "%s: python %.4f vs java %.4f%n",
                        cs.getString("name"), cs.getDouble("probability"), prob));
            }

            rep.passed = rep.maxFeatureDelta <= tolF && rep.maxProbDelta <= tolP;
            sb.append(String.format(Locale.US,
                    "%nworst feature drift: %.5f (%s)%nworst probability drift: %.5f%n"
                  + "tolerances: feature %.3f, probability %.3f",
                    rep.maxFeatureDelta, rep.worstFeature, rep.maxProbDelta, tolF, tolP));
            rep.detail = sb.toString();
        } catch (Throwable t) {
            rep.passed = false;
            rep.detail = "self-test failed to run: " + t;
        }
        return rep;
    }

    /** Mirrors Preprocess.run but takes a Mat, so the test skips Bitmap conversion. */
    private static Preprocess.Roi runPipeline(Mat rgb) {
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                rgb.cols(), rgb.rows(), android.graphics.Bitmap.Config.ARGB_8888);
        Mat rgba = new Mat();
        Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA);
        org.opencv.android.Utils.matToBitmap(rgba, bmp);
        rgba.release();
        return Preprocess.run(bmp);
    }

    /**
     * Reproduces the generator in gen_reference.py exactly, including
     * numpy.random.RandomState(seed).randn() ordering, so both sides see
     * bit-identical pixels.
     */
    private static Mat synth(int seed, int pallor) {
        int h = 300, w = 460;
        Mat img = Mat.zeros(h, w, CvType.CV_8UC3);
        Imgproc.ellipse(img, new Point(w / 2.0, h / 2.0 - 30), new Size(190, 130),
                8, 15, 165,
                new Scalar(pallor, pallor * 0.55, pallor * 0.52), -1);
        Imgproc.ellipse(img, new Point(w / 2.0, h / 2.0 - 85), new Size(190, 130),
                8, 15, 165, new Scalar(0, 0, 0), -1);

        byte[] buf = new byte[h * w * 3];
        img.get(0, 0, buf);
        double[] gauss = mt19937Gauss(seed, h * w * 3);
        for (int i = 0; i < buf.length; i++) {
            // numpy does (randn*6).astype(int16) BEFORE adding, and astype
            // truncates toward zero. Rounding here instead would shift roughly
            // half the pixels by one level and break the comparison.
            int noise = (int) (gauss[i] * 6.0);
            int v = (buf[i] & 0xFF) + noise;
            buf[i] = (byte) Math.max(0, Math.min(255, v));
        }
        // re-blacken the background exactly as the generator does
        for (int p = 0; p < h * w; p++) {
            int s = (buf[p * 3] & 0xFF) + (buf[p * 3 + 1] & 0xFF) + (buf[p * 3 + 2] & 0xFF);
            if (s < 40) { buf[p * 3] = 0; buf[p * 3 + 1] = 0; buf[p * 3 + 2] = 0; }
        }
        img.put(0, 0, buf);
        return img;
    }

    /**
     * numpy's legacy RandomState gaussian stream: MT19937 + the polar
     * (Marsaglia) method, generating pairs and caching the second value --
     * matching it exactly is what makes the two sides comparable.
     */
    private static double[] mt19937Gauss(int seed, int n) {
        MT19937 rng = new MT19937(seed);
        double[] out = new double[n];
        int i = 0;
        while (i < n) {
            double x1, x2, r2;
            do {
                x1 = 2.0 * rng.nextDouble() - 1.0;
                x2 = 2.0 * rng.nextDouble() - 1.0;
                r2 = x1 * x1 + x2 * x2;
            } while (r2 >= 1.0 || r2 == 0.0);
            double f = Math.sqrt(-2.0 * Math.log(r2) / r2);
            out[i++] = f * x2;
            if (i < n) out[i++] = f * x1;
        }
        return out;
    }

    /** Minimal MT19937 matching numpy's random_sample(). */
    private static final class MT19937 {
        private final int[] mt = new int[624];
        private int idx = 625;

        MT19937(int seed) {
            mt[0] = seed;
            for (int i = 1; i < 624; i++) {
                mt[i] = (int) (1812433253L * (mt[i - 1] ^ (mt[i - 1] >>> 30)) + i);
            }
            idx = 624;
        }

        private void generate() {
            for (int i = 0; i < 624; i++) {
                int yv = (mt[i] & 0x80000000) | (mt[(i + 1) % 624] & 0x7fffffff);
                int next = mt[(i + 397) % 624] ^ (yv >>> 1);
                if ((yv & 1) != 0) next ^= 0x9908b0df;
                mt[i] = next;
            }
            idx = 0;
        }

        private long nextUInt32() {
            if (idx >= 624) generate();
            int yv = mt[idx++];
            yv ^= (yv >>> 11);
            yv ^= (yv << 7) & 0x9d2c5680;
            yv ^= (yv << 15) & 0xefc60000;
            yv ^= (yv >>> 18);
            return yv & 0xffffffffL;
        }

        /** numpy random_sample(): (a>>5)*67108864 + (b>>6) over 2^53. */
        double nextDouble() {
            long a = nextUInt32() >>> 5;
            long b = nextUInt32() >>> 6;
            return (a * 67108864.0 + b) / 9007199254740992.0;
        }
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(in.available(), 1 << 14));
            byte[] buf = new byte[1 << 14];
            int r;
            while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
