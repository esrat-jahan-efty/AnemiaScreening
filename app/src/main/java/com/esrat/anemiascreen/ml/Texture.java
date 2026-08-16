package com.esrat.anemiascreen.ml;

/**
 * Texture descriptors ported from scikit-image, since OpenCV has no equivalent.
 *
 *  - {@link #lbpUniformHistogram} == skimage.feature.local_binary_pattern(
 *        image, P=8, R=1, method="uniform"), including its bilinear sampling and
 *        zero padding outside the image.
 *  - {@link #glcmProps} == skimage.feature.graycomatrix(..., levels=8,
 *        symmetric=True, normed=True) followed by graycoprops, averaged over the
 *        four orientations.
 *  - {@link #shannonEntropy} == skimage.measure.shannon_entropy(image, base=2).
 */
final class Texture {

    private Texture() {}

    // ---------------------------------------------------------------- LBP

    private static final int P = 8;
    private static final double Rr = 1.0;

    /** Bilinear sample with constant-0 padding, matching skimage's cval=0 mode. */
    private static double bilinear(byte[] img, int h, int w, double r, double c) {
        int r0 = (int) Math.floor(r), c0 = (int) Math.floor(c);
        int r1 = r0 + 1, c1 = c0 + 1;
        double dr = r - r0, dc = c - c0;
        double v00 = at(img, h, w, r0, c0), v01 = at(img, h, w, r0, c1);
        double v10 = at(img, h, w, r1, c0), v11 = at(img, h, w, r1, c1);
        return v00 * (1 - dr) * (1 - dc) + v01 * (1 - dr) * dc
             + v10 * dr * (1 - dc) + v11 * dr * dc;
    }

    private static double at(byte[] img, int h, int w, int r, int c) {
        if (r < 0 || r >= h || c < 0 || c >= w) return 0.0;
        return img[r * w + c] & 0xFF;
    }

    /** 10-bin histogram (values 0..9) of the uniform LBP over masked pixels. */
    static int[] lbpUniformHistogram(byte[] gray, int h, int w, boolean[] mask) {
        double[] rp = new double[P], cp = new double[P];
        for (int i = 0; i < P; i++) {
            double ang = 2.0 * Math.PI * i / P;
            rp[i] = -Rr * Math.sin(ang);
            cp[i] =  Rr * Math.cos(ang);
        }

        int[] hist = new int[10];
        int[] signed = new int[P];

        for (int r = 0; r < h; r++) {
            for (int c = 0; c < w; c++) {
                int idx = r * w + c;
                if (!mask[idx]) continue;
                double centre = gray[idx] & 0xFF;
                for (int i = 0; i < P; i++) {
                    double v = bilinear(gray, h, w, r + rp[i], c + cp[i]);
                    signed[i] = (v - centre >= 0) ? 1 : 0;
                }
                // count 0<->1 transitions around the ring
                int changes = 0;
                for (int i = 0; i < P - 1; i++) if (signed[i] != signed[i + 1]) changes++;
                if (signed[P - 1] != signed[0]) changes++;

                int value;
                if (changes <= 2) {
                    value = 0;
                    for (int i = 0; i < P; i++) value += signed[i];   // popcount
                } else {
                    value = P + 1;                                    // 9 = non-uniform
                }
                if (value >= 0 && value < 10) hist[value]++;
            }
        }
        return hist;
    }

    // --------------------------------------------------------------- GLCM

    /**
     * @return {contrast, dissimilarity, homogeneity, energy, correlation, ASM},
     *         each averaged over the four standard orientations.
     */
    static double[] glcmProps(int[] img, int h, int w, int d, int levels) {
        double[] angles = {0.0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4};
        double[] acc = new double[6];
        int used = 0;

        for (double theta : angles) {
            // skimage: offset_row = round(sin(theta)*d), offset_col = round(cos(theta)*d)
            int dr = (int) Math.round(Math.sin(theta) * d);
            int dc = (int) Math.round(Math.cos(theta) * d);

            double[][] Pm = new double[levels][levels];
            int r0 = Math.max(0, -dr), r1 = Math.min(h, h - dr);
            int c0 = Math.max(0, -dc), c1 = Math.min(w, w - dc);
            for (int r = r0; r < r1; r++) {
                for (int c = c0; c < c1; c++) {
                    int i = img[r * w + c];
                    int j = img[(r + dr) * w + (c + dc)];
                    if (i >= 0 && i < levels && j >= 0 && j < levels) Pm[i][j] += 1;
                }
            }

            // symmetric=True then normed=True
            double sum = 0;
            for (int i = 0; i < levels; i++)
                for (int j = i + 1; j < levels; j++) {
                    double t = Pm[i][j] + Pm[j][i];
                    Pm[i][j] = t; Pm[j][i] = t;
                }
            for (int i = 0; i < levels; i++) Pm[i][i] *= 2;
            for (int i = 0; i < levels; i++)
                for (int j = 0; j < levels; j++) sum += Pm[i][j];
            if (sum <= 0) continue;
            for (int i = 0; i < levels; i++)
                for (int j = 0; j < levels; j++) Pm[i][j] /= sum;

            double contrast = 0, dissim = 0, homog = 0, asm_ = 0;
            double meanI = 0, meanJ = 0;
            for (int i = 0; i < levels; i++) {
                for (int j = 0; j < levels; j++) {
                    double pv = Pm[i][j], diff = i - j;
                    contrast += pv * diff * diff;
                    dissim   += pv * Math.abs(diff);
                    homog    += pv / (1.0 + diff * diff);
                    asm_     += pv * pv;
                    meanI    += pv * i;
                    meanJ    += pv * j;
                }
            }
            double varI = 0, varJ = 0, cov = 0;
            for (int i = 0; i < levels; i++) {
                for (int j = 0; j < levels; j++) {
                    double pv = Pm[i][j], di = i - meanI, dj = j - meanJ;
                    varI += pv * di * di;
                    varJ += pv * dj * dj;
                    cov  += pv * di * dj;
                }
            }
            double sdI = Math.sqrt(varI), sdJ = Math.sqrt(varJ);
            // skimage returns 1 when a marginal is degenerate
            double corr = (sdI < 1e-15 || sdJ < 1e-15) ? 1.0 : cov / (sdI * sdJ);

            acc[0] += contrast;
            acc[1] += dissim;
            acc[2] += homog;
            acc[3] += Math.sqrt(asm_);      // energy
            acc[4] += corr;
            acc[5] += asm_;
            used++;
        }

        if (used == 0) return new double[6];
        for (int i = 0; i < 6; i++) acc[i] /= used;
        return acc;
    }

    // ------------------------------------------------------------- entropy

    /** -sum(p * log2 p) over the histogram of grey values. */
    static double shannonEntropy(int[] hist, int n) {
        if (n <= 0) return 0;
        double e = 0;
        for (int c : hist) {
            if (c == 0) continue;
            double p = c / (double) n;
            e -= p * (Math.log(p) / Math.log(2.0));
        }
        return e;
    }
}
