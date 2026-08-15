package com.zikra.anemiascreen.ml;

/**
 * Numeric helpers that reproduce the exact conventions of numpy / scipy, because
 * the Random Forest was fitted on descriptors computed with those libraries.
 *
 *  - {@link #percentileFromHistogram} follows numpy.percentile's default
 *    "linear" interpolation between order statistics.
 *  - {@link #skew} is scipy.stats.skew with bias=True   (Fisher-Pearson g1).
 *  - {@link #kurtosis} is scipy.stats.kurtosis with fisher=True, bias=True
 *    (excess kurtosis g2 -- note the -3).
 *  - Standard deviation is the population form (ddof=0), matching ndarray.std().
 */
public final class Stats {

    private Stats() {}

    /** Value at rank r (0-indexed) of the sorted data described by a histogram. */
    private static double valueAtRank(int[] hist, int rank) {
        int cum = 0;
        for (int v = 0; v < hist.length; v++) {
            cum += hist[v];
            if (cum > rank) return v;
        }
        return hist.length - 1;
    }

    /**
     * numpy.percentile(data, q) for integer-valued data given as a histogram.
     * pos = q/100 * (n-1); interpolate linearly between floor(pos) and ceil(pos).
     */
    public static double percentileFromHistogram(int[] hist, int n, double q) {
        if (n <= 0) return 0.0;
        double pos = (q / 100.0) * (n - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        double vLo = valueAtRank(hist, lo);
        if (lo == hi) return vLo;
        double vHi = valueAtRank(hist, hi);
        return vLo + (pos - lo) * (vHi - vLo);
    }

    /** Mean, population std, skewness, excess kurtosis of a histogram of 0..255 values. */
    public static double[] momentsFromHistogram(int[] hist, int n) {
        if (n <= 0) return new double[]{0, 0, 0, 0};
        double sum = 0;
        for (int v = 0; v < hist.length; v++) sum += (double) v * hist[v];
        double mean = sum / n;

        double m2 = 0, m3 = 0, m4 = 0;
        for (int v = 0; v < hist.length; v++) {
            int c = hist[v];
            if (c == 0) continue;
            double d = v - mean, d2 = d * d;
            m2 += c * d2;
            m3 += c * d2 * d;
            m4 += c * d2 * d2;
        }
        m2 /= n; m3 /= n; m4 /= n;

        double std = Math.sqrt(m2);
        // The notebook zeroes the shape moments when the channel is flat, to
        // avoid a 0/0; mirror that exactly.
        double sk = 0, ku = 0;
        if (std > 1e-6) {
            sk = m3 / Math.pow(m2, 1.5);
            ku = m4 / (m2 * m2) - 3.0;
        }
        return new double[]{mean, std, sk, ku};
    }

    /**
     * numpy.histogram(v, bins=nb, range=(0, hi)) on integer data, returned
     * normalised by its own sum (the notebook divides by sum + 1e-6).
     *
     * Bin i covers [i*w, (i+1)*w) except the final bin, which is closed.
     */
    public static void histogramInto(int[] valueCounts, int n, int nb, int hi,
                                     double[] out, int offset) {
        int[] bins = new int[nb];
        double w = hi / (double) nb;
        for (int v = 0; v < valueCounts.length; v++) {
            int c = valueCounts[v];
            if (c == 0) continue;
            if (v >= hi) continue;
            int b = (int) (v / w);
            if (b >= nb) b = nb - 1;      // closes the last bin
            bins[b] += c;
        }
        double s = 0;
        for (int b : bins) s += b;
        s += 1e-6;
        for (int i = 0; i < nb; i++) out[offset + i] = bins[i] / s;
    }
}
