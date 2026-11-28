import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Mid-price direction predictor with a chronological train/test split.
 *
 * Features per top-of-book snapshot: [bias, imbalance, microprice deviation, spread].
 * Label: +1 if the mid price H snapshots later is higher, 0 if lower.
 * Rows with a zero change or a horizon past the end of the data are dropped.
 * Model: logistic regression trained with plain SGD on TRAIN-standardized features.
 */
public final class MidPredictor {

    static final String CSV_HEADER = "timeNs,bidPx,bidQty,askPx,askQty";
    static final String SYNTHETIC_BANNER =
            "SYNTHETIC DATA: planted signal, validates the pipeline only, not a trading edge";

    static final int NUM_FEATURES = 4;
    static final double TRAIN_FRACTION = 0.7;
    static final double EPS = 1e-15;
    static final int DEFAULT_HORIZON = 5;
    static final long DEFAULT_SEED = 42L;
    static final int SYNTHETIC_STEPS = 200_000;
    static final double LEARNING_RATE = 0.02;
    static final int EPOCHS = 20;

    /** One top-of-book snapshot. Prices are integer ticks, quantities are integer lots. */
    record Snapshot(long timeNs, long bidPx, long bidQty, long askPx, long askQty) {
        Snapshot {
            if (bidQty <= 0 || askQty <= 0) {
                throw new IllegalArgumentException("quantities must be positive");
            }
        }
    }

    /**
     * Chronological split. Rows are snapshot indices.
     * trainRows: label horizon ends before the boundary.
     * testRows: snapshot index is at or after the boundary.
     * Rows whose label horizon crosses the boundary are dropped so no training label sees test prices.
     */
    record Split(int boundary, int[] trainRows, int[] testRows) {}

    record Results(int trainN, int testN, double trainUpFraction,
                   double majorityAcc, double majorityLogLoss,
                   double imbalanceAcc,
                   double modelAcc, double modelLogLoss,
                   double[] weights) {}

    // ---------------------------------------------------------------- features and labels

    /** Returns [bias, imbalance, microprice deviation in ticks, spread in ticks]. */
    static double[] features(Snapshot s) {
        double bq = s.bidQty();
        double aq = s.askQty();
        double depth = bq + aq;
        double imbalance = (bq - aq) / depth;
        double micro = (s.askPx() * bq + s.bidPx() * aq) / depth
                - (s.bidPx() + s.askPx()) / 2.0;
        double spread = s.askPx() - s.bidPx();
        return new double[] {1.0, imbalance, micro, spread};
    }

    /**
     * Direction of the mid over the horizon.
     * Returns 1 if mid(i+h) > mid(i), 0 if lower, and -1 if the row must be dropped
     * (zero change, or i+h is past the end). Compares bid+ask sums, which has the same sign as the mid.
     */
    static int label(List<Snapshot> snaps, int i, int horizon) {
        if (i + horizon >= snaps.size()) {
            return -1;
        }
        Snapshot now = snaps.get(i);
        Snapshot later = snaps.get(i + horizon);
        long midNow2 = now.bidPx() + now.askPx();
        long midLater2 = later.bidPx() + later.askPx();
        if (midLater2 > midNow2) {
            return 1;
        }
        if (midLater2 < midNow2) {
            return 0;
        }
        return -1;
    }

    static Split chronologicalSplit(List<Snapshot> snaps, int horizon) {
        if (horizon < 1) {
            throw new IllegalArgumentException("horizon must be >= 1");
        }
        int n = snaps.size();
        int boundary = (int) Math.floor(TRAIN_FRACTION * n);
        int[] train = new int[n];
        int nt = 0;
        int[] test = new int[n];
        int ne = 0;
        for (int i = 0; i + horizon < n; i++) {
            if (label(snaps, i, horizon) < 0) {
                continue;
            }
            if (i + horizon < boundary) {
                train[nt++] = i;
            } else if (i >= boundary) {
                test[ne++] = i;
            }
            // else the label horizon crosses the boundary: dropped
        }
        return new Split(boundary, Arrays.copyOf(train, nt), Arrays.copyOf(test, ne));
    }

    // ---------------------------------------------------------------- model

    static double sigmoid(double z) {
        return 1.0 / (1.0 + Math.exp(-z));
    }

    static double dot(double[] a, double[] b) {
        double s = 0.0;
        for (int j = 0; j < a.length; j++) {
            s += a[j] * b[j];
        }
        return s;
    }

    /** Logistic regression trained by plain SGD. Standardization uses training statistics only. */
    static final class Logistic {
        final double[] weights = new double[NUM_FEATURES];
        final double[] mean = new double[NUM_FEATURES];
        final double[] std = new double[NUM_FEATURES];

        void fit(double[][] rawX, int[] y, double lr, int epochs, long seed) {
            int n = rawX.length;
            if (n == 0) {
                throw new IllegalArgumentException("empty training set");
            }
            // Bias column (index 0) is left unscaled.
            mean[0] = 0.0;
            std[0] = 1.0;
            for (int j = 1; j < NUM_FEATURES; j++) {
                double m = 0.0;
                for (double[] r : rawX) {
                    m += r[j];
                }
                m /= n;
                double v = 0.0;
                for (double[] r : rawX) {
                    v += (r[j] - m) * (r[j] - m);
                }
                v /= n;
                double sd = Math.sqrt(v);
                mean[j] = m;
                std[j] = sd > 1e-12 ? sd : 1.0;
            }

            double[][] x = new double[n][];
            for (int i = 0; i < n; i++) {
                x[i] = scale(rawX[i]);
            }

            int[] order = new int[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
            }
            Random rnd = new Random(seed);
            for (int e = 0; e < epochs; e++) {
                // Shuffle within the training set only.
                for (int k = n - 1; k > 0; k--) {
                    int r = rnd.nextInt(k + 1);
                    int tmp = order[k];
                    order[k] = order[r];
                    order[r] = tmp;
                }
                for (int idx : order) {
                    double err = sigmoid(dot(weights, x[idx])) - y[idx];
                    for (int j = 0; j < NUM_FEATURES; j++) {
                        weights[j] -= lr * err * x[idx][j];
                    }
                }
            }
        }

        double[] scale(double[] raw) {
            double[] out = new double[NUM_FEATURES];
            for (int j = 0; j < NUM_FEATURES; j++) {
                out[j] = (raw[j] - mean[j]) / std[j];
            }
            return out;
        }

        /** Probability that the mid goes up. */
        double predictProb(double[] raw) {
            return sigmoid(dot(weights, scale(raw)));
        }
    }

    // ---------------------------------------------------------------- metrics

    static double accuracy(int[] pred, int[] y) {
        int correct = 0;
        for (int i = 0; i < y.length; i++) {
            if (pred[i] == y[i]) {
                correct++;
            }
        }
        return y.length == 0 ? Double.NaN : correct / (double) y.length;
    }

    static double logLoss(double[] p, int[] y) {
        double total = 0.0;
        for (int i = 0; i < y.length; i++) {
            double q = Math.min(Math.max(p[i], EPS), 1.0 - EPS);
            total -= y[i] == 1 ? Math.log(q) : Math.log(1.0 - q);
        }
        return y.length == 0 ? Double.NaN : total / y.length;
    }

    // ---------------------------------------------------------------- pipeline

    static Results runPipeline(List<Snapshot> snaps, int horizon, long seed) {
        Split split = chronologicalSplit(snaps, horizon);
        int nTrain = split.trainRows().length;
        int nTest = split.testRows().length;
        if (nTrain == 0 || nTest == 0) {
            throw new IllegalArgumentException(
                    "not enough data for a train/test split at horizon " + horizon);
        }

        double[][] trX = new double[nTrain][];
        int[] trY = new int[nTrain];
        for (int k = 0; k < nTrain; k++) {
            int row = split.trainRows()[k];
            trX[k] = features(snaps.get(row));
            trY[k] = label(snaps, row, horizon);
        }
        double[][] teX = new double[nTest][];
        int[] teY = new int[nTest];
        for (int k = 0; k < nTest; k++) {
            int row = split.testRows()[k];
            teX[k] = features(snaps.get(row));
            teY[k] = label(snaps, row, horizon);
        }

        // (a) majority class, decided on training labels only
        int trainUps = 0;
        for (int y : trY) {
            trainUps += y;
        }
        double trainUpFraction = trainUps / (double) nTrain;
        int majority = trainUpFraction >= 0.5 ? 1 : 0;
        int[] majPred = new int[nTest];
        Arrays.fill(majPred, majority);
        double[] majProb = new double[nTest];
        Arrays.fill(majProb, trainUpFraction);
        double majAcc = accuracy(majPred, teY);
        double majLL = logLoss(majProb, teY);

        // (b) sign of imbalance: up if imbalance > 0
        int[] imbPred = new int[nTest];
        for (int k = 0; k < nTest; k++) {
            imbPred[k] = teX[k][1] > 0 ? 1 : 0;
        }
        double imbAcc = accuracy(imbPred, teY);

        // logistic regression
        Logistic model = new Logistic();
        model.fit(trX, trY, LEARNING_RATE, EPOCHS, seed);
        int[] modelPred = new int[nTest];
        double[] modelProb = new double[nTest];
        for (int k = 0; k < nTest; k++) {
            modelProb[k] = model.predictProb(teX[k]);
            modelPred[k] = modelProb[k] >= 0.5 ? 1 : 0;
        }

        return new Results(nTrain, nTest, trainUpFraction,
                majAcc, majLL,
                imbAcc,
                accuracy(modelPred, teY), logLoss(modelProb, teY),
                model.weights.clone());
    }

    // ---------------------------------------------------------------- data sources

    static List<Snapshot> loadCsv(Path path) throws IOException {
        List<String> lines = Files.readAllLines(path);
        if (lines.isEmpty() || !lines.get(0).trim().equals(CSV_HEADER)) {
            throw new IllegalArgumentException("expected header: " + CSV_HEADER);
        }
        List<Snapshot> out = new ArrayList<>(lines.size());
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split(",");
            if (f.length != 5) {
                throw new IllegalArgumentException("line " + (i + 1) + ": expected 5 fields");
            }
            try {
                out.add(new Snapshot(
                        Long.parseLong(f[0].trim()),
                        Long.parseLong(f[1].trim()),
                        Long.parseLong(f[2].trim()),
                        Long.parseLong(f[3].trim()),
                        Long.parseLong(f[4].trim())));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /**
     * Random walk in ticks. The latent imbalance z follows a mean-reverting AR(1) and imbalance = tanh(z).
     * At each step the mid moves up with probability sigmoid(2.0 * imbalance).
     * Snapshot quantities are derived from the imbalance, so the observable feature carries the signal.
     */
    static List<Snapshot> generateSynthetic(int steps, long seed) {
        Random rnd = new Random(seed);
        List<Snapshot> out = new ArrayList<>(steps);
        long bid = 10_000L;
        double z = 0.0;
        for (int t = 0; t < steps; t++) {
            double imb = Math.tanh(z);
            long spread = 1 + rnd.nextInt(2);
            long ask = bid + spread;
            long total = 200 + rnd.nextInt(800);
            long bq = Math.round(total * (1.0 + imb) / 2.0);
            bq = Math.min(Math.max(bq, 1L), total - 1);
            long aq = total - bq;
            out.add(new Snapshot(t * 1_000L, bid, bq, ask, aq));

            boolean up = rnd.nextDouble() < sigmoid(2.0 * imb);
            bid += up ? 1 : -1;
            z = 0.98 * z + 0.1 * rnd.nextGaussian();
        }
        return out;
    }

    // ---------------------------------------------------------------- CLI

    static void printResults(Results r, int horizon, int n) {
        System.out.printf(Locale.ROOT, "Snapshots: %d   horizon: %d   train rows: %d   test rows: %d%n",
                n, horizon, r.trainN(), r.testN());
        System.out.printf(Locale.ROOT, "Train up-fraction: %.4f%n%n", r.trainUpFraction());
        System.out.printf(Locale.ROOT, "%-20s %10s %10s %10s%n", "Model", "Accuracy", "Log-loss", "Test N");
        System.out.printf(Locale.ROOT, "%-20s %10.4f %10.4f %10d%n",
                "majority-class", r.majorityAcc(), r.majorityLogLoss(), r.testN());
        System.out.printf(Locale.ROOT, "%-20s %10.4f %10s %10d%n",
                "sign-of-imbalance", r.imbalanceAcc(), "n/a", r.testN());
        System.out.printf(Locale.ROOT, "%-20s %10.4f %10.4f %10d%n",
                "logistic (SGD)", r.modelAcc(), r.modelLogLoss(), r.testN());
        System.out.printf(Locale.ROOT, "%nLearned weights (standardized features): bias=%.4f imbalance=%.4f micro=%.4f spread=%.4f%n",
                r.weights()[0], r.weights()[1], r.weights()[2], r.weights()[3]);
    }

    static void usage() {
        System.err.println("usage: java -cp <dir> MidPredictor (--csv <path> | --synthetic) [--horizon H] [--seed S]");
    }

    public static void main(String[] args) throws IOException {
        String csvPath = null;
        boolean synthetic = false;
        int horizon = DEFAULT_HORIZON;
        long seed = DEFAULT_SEED;
        for (int a = 0; a < args.length; a++) {
            switch (args[a]) {
                case "--csv" -> csvPath = valueOf(args, ++a, "--csv");
                case "--synthetic" -> synthetic = true;
                case "--horizon" -> horizon = Integer.parseInt(valueOf(args, ++a, "--horizon"));
                case "--seed" -> seed = Long.parseLong(valueOf(args, ++a, "--seed"));
                default -> {
                    usage();
                    System.exit(2);
                }
            }
        }
        if (synthetic == (csvPath != null)) {
            usage();
            System.exit(2);
        }

        List<Snapshot> snaps;
        if (synthetic) {
            System.out.println(SYNTHETIC_BANNER);
            snaps = generateSynthetic(SYNTHETIC_STEPS, seed);
        } else {
            snaps = loadCsv(Path.of(csvPath));
        }
        Results r = runPipeline(snaps, horizon, seed);
        printResults(r, horizon, snaps.size());
        if (synthetic) {
            System.out.println(SYNTHETIC_BANNER);
        }
    }

    private static String valueOf(String[] args, int i, String flag) {
        if (i >= args.length) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return args[i];
    }
}
