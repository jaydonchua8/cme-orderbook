import java.util.ArrayList;
import java.util.List;

/** Plain-Java tests. Run with: java -ea -cp <dir> MidPredictorTest */
public final class MidPredictorTest {

    private static final double TOL = 1e-12;

    private static int checks = 0;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void assertClose(double expected, double actual, String msg) {
        check(Math.abs(expected - actual) < TOL,
                msg + " expected " + expected + " but was " + actual);
    }

    private static MidPredictor.Snapshot snap(long t, long bid, long ask) {
        return new MidPredictor.Snapshot(t, bid, 10, ask, 10);
    }

    // ---------------------------------------------------------------- feature math

    static void testFeaturesHandComputed() {
        // bid 100 (qty 30), ask 102 (qty 10)
        // imbalance = (30-10)/40 = 0.5
        // micro = (102*30 + 100*10)/40 - 101 = 101.5 - 101 = 0.5
        // spread = 2
        double[] f = MidPredictor.features(new MidPredictor.Snapshot(0, 100, 30, 102, 10));
        assertClose(1.0, f[0], "bias");
        assertClose(0.5, f[1], "imbalance (30,10)");
        assertClose(0.5, f[2], "micro (30,10)");
        assertClose(2.0, f[3], "spread (30,10)");

        // balanced book: imbalance 0, microprice equals mid, spread 1
        f = MidPredictor.features(new MidPredictor.Snapshot(0, 100, 10, 101, 10));
        assertClose(0.0, f[1], "imbalance balanced");
        assertClose(0.0, f[2], "micro balanced");
        assertClose(1.0, f[3], "spread balanced");

        // bid 100 (qty 5), ask 103 (qty 15)
        // imbalance = (5-15)/20 = -0.5
        // micro = (103*5 + 100*15)/20 - 101.5 = 100.75 - 101.5 = -0.75
        // spread = 3
        f = MidPredictor.features(new MidPredictor.Snapshot(0, 100, 5, 103, 15));
        assertClose(-0.5, f[1], "imbalance (5,15)");
        assertClose(-0.75, f[2], "micro (5,15)");
        assertClose(3.0, f[3], "spread (5,15)");
    }

    // ---------------------------------------------------------------- label sign

    static void testLabelSign() {
        // mid sums (bid+ask): 200, 202, 202, 198
        List<MidPredictor.Snapshot> s = new ArrayList<>();
        s.add(snap(0, 99, 101));   // 200
        s.add(snap(1, 100, 102));  // 202
        s.add(snap(2, 100, 102));  // 202
        s.add(snap(3, 98, 100));   // 198
        check(MidPredictor.label(s, 0, 1) == 1, "rising mid should label 1");
        check(MidPredictor.label(s, 1, 1) == -1, "flat mid should be dropped (-1)");
        check(MidPredictor.label(s, 2, 1) == 0, "falling mid should label 0");
        check(MidPredictor.label(s, 3, 1) == -1, "horizon past end should be dropped (-1)");

        // horizon 2 looks two rows ahead: sums 200, 190, 210
        List<MidPredictor.Snapshot> s2 = new ArrayList<>();
        s2.add(snap(0, 99, 101));
        s2.add(snap(1, 95, 95));
        s2.add(snap(2, 105, 105));
        check(MidPredictor.label(s2, 0, 2) == 1, "horizon 2 compares row 0 with row 2");
        check(MidPredictor.label(s2, 1, 2) == -1, "horizon 2 past end should be dropped");
    }

    // ---------------------------------------------------------------- chronological split

    static void testChronologicalSplitBoundary() {
        // strictly rising mid, so no label is dropped for zero change
        List<MidPredictor.Snapshot> s = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            s.add(snap(i, 100 + i, 100 + i + 1));
        }
        MidPredictor.Split split = MidPredictor.chronologicalSplit(s, 2);
        // boundary = floor(0.7 * 10) = 7
        check(split.boundary() == 7, "boundary should be 7, was " + split.boundary());
        // train: label horizon ends before 7, so i + 2 < 7 means i in {0..4}
        check(java.util.Arrays.equals(split.trainRows(), new int[] {0, 1, 2, 3, 4}),
                "train rows should be 0..4, was " + java.util.Arrays.toString(split.trainRows()));
        // rows 5 and 6 straddle the boundary and are dropped; test starts at 7
        check(java.util.Arrays.equals(split.testRows(), new int[] {7}),
                "test rows should be [7], was " + java.util.Arrays.toString(split.testRows()));
        for (int r : split.trainRows()) {
            check(r + 2 < split.boundary(), "train label leaks past boundary at row " + r);
        }
        for (int r : split.testRows()) {
            check(r >= split.boundary(), "test row before boundary at row " + r);
        }
    }

    static void testStandardizationUsesTrainOnly() {
        // Train imbalance values: 0.2, 0.4 (mean 0.3). Test values would shift the mean if used.
        double[][] trX = {
            {1.0, 0.2, 0.0, 1.0},
            {1.0, 0.4, 0.0, 1.0},
        };
        int[] trY = {1, 0};
        MidPredictor.Logistic m = new MidPredictor.Logistic();
        m.fit(trX, trY, 0.01, 1, 1L);
        assertClose(0.3, m.mean[1], "train-only imbalance mean");
        assertClose(0.0, m.mean[0], "bias mean is zero (unscaled)");
        assertClose(1.0, m.std[0], "bias std is one (unscaled)");
    }

    // ---------------------------------------------------------------- model beats baseline

    static void testModelBeatsMajorityOnSynthetic() {
        List<MidPredictor.Snapshot> s = MidPredictor.generateSynthetic(40_000, 42L);
        MidPredictor.Results r = MidPredictor.runPipeline(s, 5, 42L);
        System.out.printf("synthetic test: majority acc=%.4f  imbalance acc=%.4f  logistic acc=%.4f  (test N=%d)%n",
                r.majorityAcc(), r.imbalanceAcc(), r.modelAcc(), r.testN());
        check(r.testN() > 0, "test set should not be empty");
        check(r.modelAcc() > r.majorityAcc(),
                "logistic (" + r.modelAcc() + ") should beat majority (" + r.majorityAcc() + ")");
        check(r.modelLogLoss() < Math.log(2.0),
                "logistic log-loss should beat the coin-flip value, was " + r.modelLogLoss());
    }

    static void testFeatureMathRejectsZeroDepth() {
        boolean threw = false;
        try {
            new MidPredictor.Snapshot(0, 100, 0, 101, 5);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "zero bid quantity should be rejected");
    }

    public static void main(String[] args) {
        testFeaturesHandComputed();
        testLabelSign();
        testChronologicalSplitBoundary();
        testStandardizationUsesTrainOnly();
        testFeatureMathRejectsZeroDepth();
        testModelBeatsMajorityOnSynthetic();
        System.out.println("MidPredictorTest: all " + checks + " checks passed");
    }
}
