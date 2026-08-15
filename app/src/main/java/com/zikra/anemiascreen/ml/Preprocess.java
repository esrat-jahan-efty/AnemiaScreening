package com.zikra.anemiascreen.ml;

import android.graphics.Bitmap;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/**
 * Conjunctiva ROI isolation + illumination normalisation.
 *
 * This is a direct port of {@code auto_conjunctiva_roi} / {@code clahe_luminance} /
 * {@code prepare} from the training notebook (cell [2.1]). The steps and the
 * constants must stay identical to the ones the Random Forest was trained on --
 * any drift here shifts the 212-D descriptor and silently costs accuracy.
 */
public final class Preprocess {

    public static final int IMG = 224;

    /**
     * Largest share of the frame the located component may cover before it is
     * treated as a mis-fire.
     *
     * The a* >= P80 gate keeps the reddest fifth of the image. On the clinical
     * crops the model was trained on, the frame is almost entirely everted
     * eyelid, so that fifth really is conjunctiva. On a phone photo of a whole
     * eye the same rule also keeps eyebrow, lid and cheek, because skin is
     * reddish too and occupies most of the frame; the largest component then
     * spans nearly everything and the descriptor is measured over skin. Any
     * component this large is not a conjunctiva.
     */
    private static final double MAX_ROI_FRAME_FRACTION = 0.45;

    /** Result of the ROI stage: the 224x224 crop plus its tissue mask. */
    public static final class Roi {
        public final Mat rgb;      // CV_8UC3, IMG x IMG
        public final Mat mask;     // CV_8UC1, IMG x IMG, 0/1
        public final boolean found;   // false => fell back to a centre crop
        public final double tissueFraction;
        /** ROI bounding box as a share of the source frame; > 0.45 means it latched onto skin. */
        public final double frameFraction;

        Roi(Mat rgb, Mat mask, boolean found, double tissueFraction, double frameFraction) {
            this.rgb = rgb;
            this.mask = mask;
            this.found = found;
            this.tissueFraction = tissueFraction;
            this.frameFraction = frameFraction;
        }

        /** True when the located region is too big to plausibly be conjunctiva. */
        public boolean roiImplausible() {
            return found && frameFraction > MAX_ROI_FRAME_FRACTION;
        }

        public void release() {
            rgb.release();
            mask.release();
        }
    }

    private Preprocess() {}

    /**
     * Full chain: bitmap -> ROI crop -> CLAHE(L) -> 224x224.
     */
    public static Roi run(Bitmap bitmap) {
        Mat src = new Mat();
        Bitmap safe = bitmap.getConfig() == Bitmap.Config.ARGB_8888
                ? bitmap : bitmap.copy(Bitmap.Config.ARGB_8888, false);
        Utils.bitmapToMat(safe, src);            // RGBA
        Mat rgb = new Mat();
        Imgproc.cvtColor(src, rgb, Imgproc.COLOR_RGBA2RGB);
        src.release();

        // Very large camera images make the morphology stage slow without
        // changing the outcome; the notebook worked from dataset-sized images.
        if (Math.max(rgb.width(), rgb.height()) > 1600) {
            double s = 1600.0 / Math.max(rgb.width(), rgb.height());
            Mat small = new Mat();
            Imgproc.resize(rgb, small, new Size(Math.round(rgb.width() * s),
                                                Math.round(rgb.height() * s)),
                           0, 0, Imgproc.INTER_AREA);
            rgb.release();
            rgb = small;
        }

        double frameArea = (double) rgb.width() * rgb.height();

        Object[] loc = localise(rgb);
        Mat crop = (Mat) loc[0];
        Mat mask = (Mat) loc[1];
        boolean found = (Boolean) loc[2];
        double frameFraction = (crop.width() * (double) crop.height()) / frameArea;
        rgb.release();

        Mat norm = claheLuminance(crop);
        crop.release();

        Mat outRgb = new Mat();
        Mat outMask = new Mat();
        Imgproc.resize(norm, outRgb, new Size(IMG, IMG), 0, 0, Imgproc.INTER_AREA);
        Imgproc.resize(mask, outMask, new Size(IMG, IMG), 0, 0, Imgproc.INTER_NEAREST);
        norm.release();
        mask.release();

        // prepare(): if the mask collapses, fall back to using every pixel.
        double area = Core.countNonZero(outMask);
        double frac = area / (double) (IMG * IMG);
        if (area < 0.02 * IMG * IMG) {
            outMask.setTo(new Scalar(1));
            frac = 1.0;
        }
        return new Roi(outRgb, outMask, found, frac, frameFraction);
    }

    /**
     * Unsupervised palpebral-conjunctiva localiser.
     * mask = (a* >= P80) AND (S > 35) AND (40 < V < 250), morphologically
     * cleaned, largest connected component, bounding box padded by 8%.
     */
    private static Object[] localise(Mat rgb) {
        int h = rgb.rows(), w = rgb.cols();

        Mat lab = new Mat(), hsv = new Mat();
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab);
        Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV);

        List<Mat> labCh = new ArrayList<>(), hsvCh = new ArrayList<>();
        Core.split(lab, labCh);
        Core.split(hsv, hsvCh);
        Mat A = labCh.get(1), S = hsvCh.get(1), V = hsvCh.get(2);

        double p80 = percentileOfMat(A, 80.0);

        Mat mask = new Mat(h, w, CvType.CV_8UC1);
        byte[] ab = new byte[h * w], sb = new byte[h * w], vb = new byte[h * w];
        A.get(0, 0, ab);
        S.get(0, 0, sb);
        V.get(0, 0, vb);
        byte[] mb = new byte[h * w];
        for (int i = 0; i < h * w; i++) {
            int a = ab[i] & 0xFF, s = sb[i] & 0xFF, v = vb[i] & 0xFF;
            mb[i] = (byte) ((a >= p80 && s > 35 && v > 40 && v < 250) ? 1 : 0);
        }
        mask.put(0, 0, mb);

        lab.release(); hsv.release();
        for (Mat m : labCh) m.release();
        for (Mat m : hsvCh) m.release();

        Mat k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(9, 9));
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, k);
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, k);
        k.release();
        fillHoles(mask);

        Mat labels = new Mat(), stats = new Mat(), centroids = new Mat();
        int n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S);

        int best = -1;
        double bestArea = 0;
        for (int i = 1; i < n; i++) {
            double a = stats.get(i, Imgproc.CC_STAT_AREA)[0];
            if (a > bestArea) { bestArea = a; best = i; }
        }

        Mat cropRgb, cropMask;
        boolean found = false;

        if (best > 0 && bestArea >= 0.015 * h * w) {
            int x = (int) stats.get(best, Imgproc.CC_STAT_LEFT)[0];
            int y = (int) stats.get(best, Imgproc.CC_STAT_TOP)[0];
            int ww = (int) stats.get(best, Imgproc.CC_STAT_WIDTH)[0];
            int hh = (int) stats.get(best, Imgproc.CC_STAT_HEIGHT)[0];
            int px = (int) (0.08 * ww), py = (int) (0.08 * hh);
            int x0 = Math.max(0, x - px), y0 = Math.max(0, y - py);
            int x1 = Math.min(w, x + ww + px), y1 = Math.min(h, y + hh + py);
            Rect r = new Rect(x0, y0, x1 - x0, y1 - y0);

            cropRgb = new Mat(rgb, r).clone();

            // keep only the winning component inside the crop
            Mat lblCrop = new Mat(labels, r);
            cropMask = new Mat(r.height, r.width, CvType.CV_8UC1);
            int[] lbuf = new int[r.width * r.height];
            lblCrop.get(0, 0, lbuf);
            byte[] cbuf = new byte[r.width * r.height];
            for (int i = 0; i < lbuf.length; i++) cbuf[i] = (byte) (lbuf[i] == best ? 1 : 0);
            cropMask.put(0, 0, cbuf);
            found = true;
        } else {
            int y0 = (int) (0.15 * h), y1 = (int) (0.85 * h);
            int x0 = (int) (0.15 * w), x1 = (int) (0.85 * w);
            Rect r = new Rect(x0, y0, x1 - x0, y1 - y0);
            cropRgb = new Mat(rgb, r).clone();
            cropMask = Mat.ones(r.height, r.width, CvType.CV_8UC1);
        }

        mask.release(); labels.release(); stats.release(); centroids.release();
        return new Object[]{cropRgb, cropMask, found};
    }

    /** CLAHE on the L channel only, leaving the a and b chroma -- the pallor cue -- untouched. */
    private static Mat claheLuminance(Mat rgb) {
        Mat lab = new Mat();
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab);
        List<Mat> ch = new ArrayList<>();
        Core.split(lab, ch);
        Mat l2 = new Mat();
        Imgproc.createCLAHE(2.0, new Size(8, 8)).apply(ch.get(0), l2);
        ch.get(0).release();
        ch.set(0, l2);
        Core.merge(ch, lab);
        Mat out = new Mat();
        Imgproc.cvtColor(lab, out, Imgproc.COLOR_Lab2RGB);
        lab.release();
        for (Mat m : ch) m.release();
        return out;
    }

    /** binary_fill_holes: flood the outside, everything unreached is an enclosed hole. */
    private static void fillHoles(Mat mask) {
        int h = mask.rows(), w = mask.cols();

        Mat inv = new Mat();
        Core.compare(mask, new Scalar(0), inv, Core.CMP_EQ);   // 255 where background

        // Pad with a one-pixel background frame before flooding. Without it, a
        // region touching the top-left corner makes the seed land on foreground,
        // the outside never gets cleared, and the whole frame is then treated as
        // one giant hole -- the mask degenerates to all-ones.
        Mat padded = new Mat();
        Core.copyMakeBorder(inv, padded, 1, 1, 1, 1, Core.BORDER_CONSTANT, new Scalar(255));

        Mat ff = new Mat(padded.rows() + 2, padded.cols() + 2, CvType.CV_8UC1, new Scalar(0));
        Imgproc.floodFill(padded, ff, new Point(0, 0), new Scalar(0));

        Mat inside = new Mat(padded, new Rect(1, 1, w, h));
        byte[] ib = new byte[h * w], mb = new byte[h * w];
        inside.get(0, 0, ib);
        mask.get(0, 0, mb);
        for (int i = 0; i < h * w; i++) if ((ib[i] & 0xFF) != 0) mb[i] = 1;
        mask.put(0, 0, mb);

        inv.release(); padded.release(); ff.release();
    }

    /** numpy.percentile with linear interpolation, over every pixel of a CV_8U Mat. */
    static double percentileOfMat(Mat m, double q) {
        int n = m.rows() * m.cols();
        byte[] b = new byte[n];
        m.get(0, 0, b);
        int[] hist = new int[256];
        for (int i = 0; i < n; i++) hist[b[i] & 0xFF]++;
        return Stats.percentileFromHistogram(hist, n, q);
    }
}
