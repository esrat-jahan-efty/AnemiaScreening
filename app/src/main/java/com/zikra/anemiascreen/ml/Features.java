package com.zikra.anemiascreen.ml;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/**
 * The 212-dimensional conjunctival descriptor, ported from {@code extract_features}
 * (notebook cell [3.1]).
 *
 * Layout -- the Random Forest indexes features positionally, so this order is a
 * hard contract with rf_model.json:
 *
 *   [0  .. 47 ]  4 colour spaces (RGB, HSV, Lab, YCrCb) x 3 channels
 *                x {mean, std, skew, kurtosis}
 *   [48 .. 77 ]  percentiles P5/P25/P50/P75/P95 in RGB and Lab
 *   [78 .. 91 ]  14 ratio / clinical indices
 *   [92 ..187 ]  16-bin histograms of H, S, V, L, a*, b*
 *   [188..197 ]  10-bin uniform LBP (P=8, R=1)
 *   [198..209 ]  GLCM at d in {1,3}: contrast, dissimilarity, homogeneity,
 *                energy, correlation, ASM  (averaged over 4 angles)
 *   [210]        Shannon entropy
 *   [211]        Canny edge density
 *
 * Every statistic is taken over ROI pixels only.
 */
public final class Features {

    public static final int N_FEAT = 212;
    private static final double EPS = 1e-6;
    private static final int[] PCTS = {5, 25, 50, 75, 95};

    private Features() {}

    public static double[] extract(Mat rgb, Mat mask) {
        int h = rgb.rows(), w = rgb.cols(), n = h * w;

        byte[] mb = new byte[n];
        mask.get(0, 0, mb);
        boolean[] m = new boolean[n];
        int count = 0;
        for (int i = 0; i < n; i++) { m[i] = mb[i] != 0; if (m[i]) count++; }
        if (count < 50) {                       // notebook: fall back to all pixels
            for (int i = 0; i < n; i++) m[i] = true;
            count = n;
        }

        // ---- colour-space conversions (OpenCV, identical to cv2) ------------
        Mat hsv = new Mat(), lab = new Mat(), ycc = new Mat(), gray = new Mat();
        Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV);
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab);
        Imgproc.cvtColor(rgb, ycc, Imgproc.COLOR_RGB2YCrCb);
        Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY);

        byte[][] planes = new byte[4][];   // RGB, HSV, Lab, YCrCb interleaved
        planes[0] = new byte[n * 3]; rgb.get(0, 0, planes[0]);
        planes[1] = new byte[n * 3]; hsv.get(0, 0, planes[1]);
        planes[2] = new byte[n * 3]; lab.get(0, 0, planes[2]);
        planes[3] = new byte[n * 3]; ycc.get(0, 0, planes[3]);

        double[] f = new double[N_FEAT];
        int p = 0;

        // ---- [0..47] moments in four colour spaces --------------------------
        // Histograms are built once per (space, channel) and reused for the
        // percentile block, which is what makes this cheap enough for a phone.
        int[][][] hists = new int[4][3][];
        for (int sp = 0; sp < 4; sp++) {
            for (int ch = 0; ch < 3; ch++) {
                int[] hist = new int[256];
                byte[] pl = planes[sp];
                for (int i = 0; i < n; i++) if (m[i]) hist[pl[i * 3 + ch] & 0xFF]++;
                hists[sp][ch] = hist;
                double[] mo = Stats.momentsFromHistogram(hist, count);
                f[p++] = mo[0]; f[p++] = mo[1]; f[p++] = mo[2]; f[p++] = mo[3];
            }
        }

        // ---- [48..77] percentiles in RGB and Lab ----------------------------
        int[] pctSpaces = {0, 2};               // RGB, Lab
        for (int sp : pctSpaces) {
            for (int ch = 0; ch < 3; ch++) {
                for (int q : PCTS) {
                    f[p++] = Stats.percentileFromHistogram(hists[sp][ch], count, q);
                }
            }
        }

        // ---- [78..91] ratio and clinical indices ----------------------------
        double R = mean(hists[0][0], count), G = mean(hists[0][1], count), B = mean(hists[0][2], count);
        double aM = mean(hists[2][1], count), bM = mean(hists[2][2], count);
        double crM = mean(hists[3][1], count);
        double satM = mean(hists[1][1], count), valM = mean(hists[1][2], count);

        double ery = 100.0 * (Math.log10(255.0 / (G + EPS)) - Math.log10(255.0 / (R + EPS)));

        // circular mean of hue; OpenCV stores H in [0,180) so the notebook
        // rescales by 2*pi/180 before averaging sin and cos.
        double sSin = 0, sCos = 0;
        byte[] hsvPl = planes[1];
        for (int i = 0; i < n; i++) {
            if (!m[i]) continue;
            double ang = (hsvPl[i * 3] & 0xFF) * (2.0 * Math.PI / 180.0);
            sSin += Math.sin(ang); sCos += Math.cos(ang);
        }
        double hueCirc = Math.atan2(sSin / count, sCos / count);

        f[p++] = R / (G + EPS);
        f[p++] = R / (B + EPS);
        f[p++] = G / (B + EPS);
        f[p++] = (R - G) / (R + G + EPS);
        f[p++] = (R - B) / (R + B + EPS);
        f[p++] = ery;
        f[p++] = G / (R + G + B + EPS);
        f[p++] = aM;
        f[p++] = bM;
        f[p++] = crM;
        f[p++] = satM;
        f[p++] = valM;
        f[p++] = Math.sqrt((aM - 128) * (aM - 128) + (bM - 128) * (bM - 128));
        f[p++] = hueCirc;

        // ---- [92..187] chromatic histograms: H,S,V then L,a,b ---------------
        int[][] histOrder = {{1, 0}, {1, 1}, {1, 2}, {2, 0}, {2, 1}, {2, 2}};
        for (int[] sc : histOrder) {
            Stats.histogramInto(hists[sc[0]][sc[1]], count, 16, 256, f, p);
            p += 16;
        }

        // ---- [188..197] LBP --------------------------------------------------
        byte[] gr = new byte[n];
        gray.get(0, 0, gr);
        int[] lbpHist = Texture.lbpUniformHistogram(gr, h, w, m);
        double lbpSum = 0;
        for (int v : lbpHist) lbpSum += v;
        lbpSum += EPS;
        for (int i = 0; i < 10; i++) f[p++] = lbpHist[i] / lbpSum;

        // ---- [198..209] GLCM -------------------------------------------------
        // Notebook: g = gray.copy(); g[~m] = 0; g8 = g // 32
        int[] g8 = new int[n];
        for (int i = 0; i < n; i++) g8[i] = m[i] ? ((gr[i] & 0xFF) / 32) : 0;
        for (int d : new int[]{1, 3}) {
            double[] props = Texture.glcmProps(g8, h, w, d, 8);
            for (double v : props) f[p++] = v;
        }

        // ---- [210] Shannon entropy of the whole grey image --------------------
        int[] gHist = new int[256];
        for (int i = 0; i < n; i++) gHist[gr[i] & 0xFF]++;
        f[p++] = Texture.shannonEntropy(gHist, n);

        // ---- [211] Canny edge density inside the ROI --------------------------
        Mat edges = new Mat();
        Imgproc.Canny(gray, edges, 60, 160);
        byte[] eb = new byte[n];
        edges.get(0, 0, eb);
        int ec = 0;
        for (int i = 0; i < n; i++) if (m[i] && (eb[i] & 0xFF) > 0) ec++;
        f[p++] = ec / (double) count;

        hsv.release(); lab.release(); ycc.release(); gray.release(); edges.release();

        for (int i = 0; i < N_FEAT; i++) {
            if (Double.isNaN(f[i]) || Double.isInfinite(f[i])) f[i] = 0.0;
        }
        return f;
    }

    private static double mean(int[] hist, int n) {
        if (n <= 0) return 0;
        double s = 0;
        for (int v = 0; v < hist.length; v++) s += (double) v * hist[v];
        return s / n;
    }
}
