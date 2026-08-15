package com.zikra.anemiascreen.ml;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Random Forest / Random Forest Regressor inference over the plain-JSON trees
 * exported by the notebook (cells [17.1] and [17.1b]).
 *
 * The exported format is deliberately dumb -- parallel arrays of feature index,
 * threshold, left child, right child and leaf value -- so the phone needs no ML
 * runtime at all. Traversal follows scikit-learn's convention: go left when
 * {@code x[feature] <= threshold}, and a node is a leaf when its feature index
 * is negative.
 */
public final class Forest {

    private final int[][] feature;
    private final float[][] threshold;
    private final int[][] left;
    private final int[][] right;
    private final float[][] value;

    public final int nFeatures;
    public final int nTrees;
    /** Threshold shipped alongside a classifier; NaN for a regressor. */
    public final double decisionThreshold;

    private Forest(int[][] feature, float[][] threshold, int[][] left, int[][] right,
                   float[][] value, int nFeatures, double decisionThreshold) {
        this.feature = feature;
        this.threshold = threshold;
        this.left = left;
        this.right = right;
        this.value = value;
        this.nTrees = feature.length;
        this.nFeatures = nFeatures;
        this.decisionThreshold = decisionThreshold;
    }

    /**
     * @param valueKey "value1" for the classifier (P(anemic) at each leaf) or
     *                 "value" for the haemoglobin regressor (g/dL at each leaf).
     */
    public static Forest fromAsset(Context ctx, String assetName, String valueKey)
            throws Exception {
        String json = readAsset(ctx, assetName);
        JSONObject root = new JSONObject(json);
        JSONArray trees = root.getJSONArray("trees");

        int nt = trees.length();
        int[][] fe = new int[nt][];
        float[][] th = new float[nt][];
        int[][] lf = new int[nt][];
        int[][] rt = new int[nt][];
        float[][] va = new float[nt][];

        for (int t = 0; t < nt; t++) {
            JSONObject tr = trees.getJSONObject(t);
            JSONArray jf = tr.getJSONArray("feature");
            JSONArray jt = tr.getJSONArray("threshold");
            JSONArray jl = tr.getJSONArray("left");
            JSONArray jr = tr.getJSONArray("right");
            JSONArray jv = tr.getJSONArray(valueKey);
            int nn = jf.length();
            fe[t] = new int[nn]; th[t] = new float[nn];
            lf[t] = new int[nn]; rt[t] = new int[nn];
            va[t] = new float[nn];
            for (int i = 0; i < nn; i++) {
                fe[t][i] = jf.getInt(i);
                th[t][i] = (float) jt.getDouble(i);
                lf[t][i] = jl.getInt(i);
                rt[t][i] = jr.getInt(i);
                va[t][i] = (float) jv.getDouble(i);
            }
        }

        int nFeat = root.optInt("n_features", Features.N_FEAT);
        double thr = root.has("threshold") ? root.getDouble("threshold") : Double.NaN;
        return new Forest(fe, th, lf, rt, va, nFeat, thr);
    }

    /** Mean of the per-tree leaf values -- probability for the classifier, g/dL for the regressor. */
    public double predict(double[] x) {
        double acc = 0;
        for (int t = 0; t < nTrees; t++) {
            int node = 0;
            int[] fe = feature[t];
            while (fe[node] >= 0) {                       // negative feature => leaf
                node = (x[fe[node]] <= threshold[t][node]) ? left[t][node] : right[t][node];
            }
            acc += value[t][node];
        }
        return acc / nTrees;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(in.available(), 1 << 16));
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
