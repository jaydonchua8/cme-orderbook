# Mid-price direction predictor

`MidPredictor.java` predicts whether the mid price will be higher or lower H snapshots from now, using only top-of-book snapshots. It has no dependency on the SBE codecs or Gradle, and uses only the JDK (Java 17+).

## What it does

Each snapshot is `timeNs,bidPx,bidQty,askPx,askQty` (prices in integer ticks, quantities in integer lots).

- **Features** per snapshot: `[bias 1.0, imbalance, microprice deviation (ticks), spread (ticks)]`
  - imbalance = `(bidQty - askQty) / (bidQty + askQty)`
  - microprice deviation = `(askPx*bidQty + bidPx*askQty)/(bidQty+askQty) - (bidPx+askPx)/2.0`
  - spread = `askPx - bidPx`
- **Label**: `+1` if the mid at `i+H` is higher than at `i`, `0` if lower. Rows with zero change or with `i+H` past the end are dropped.
- **Split**: chronological. Snapshots before 70% of the data are for training, the rest for testing. A training row is kept only if its label horizon also ends before the boundary, so no training label uses test prices. Nothing is shuffled across the boundary.
- **Model**: logistic regression trained with plain SGD (learning rate 0.02, 20 epochs, shuffled within the training set only). Features are standardized with training-set mean and standard deviation only. The bias column is not scaled.
- **Baselines** on the test set: majority class (decided from training labels), and sign of imbalance (predict up if imbalance > 0).

## How to run

Run from the repository root.

```
mkdir -p /tmp/pred-out
javac -d /tmp/pred-out predictor/*.java
java -ea -cp /tmp/pred-out MidPredictorTest
java -cp /tmp/pred-out MidPredictor --synthetic
```

Real data:

```
java -cp /tmp/pred-out MidPredictor --csv path/to/snapshots.csv
java -cp /tmp/pred-out MidPredictor --csv path/to/snapshots.csv --horizon 10 --seed 7
```

The CSV must start with this exact header line:

```
timeNs,bidPx,bidQty,askPx,askQty
```

Flags: `--csv <path>` or `--synthetic` (exactly one), `--horizon H` (default 5), `--seed S` (default 42, used for the synthetic generator and SGD shuffling).

## How to read the results

The output is a table with one row per model, all scored on the same test rows:

```
Model                  Accuracy   Log-loss     Test N
majority-class           0.4895     0.6932      59995
sign-of-imbalance        0.7511        n/a      59995
logistic (SGD)           0.7517     0.5075      59995
```

- **Accuracy** is the fraction of test rows predicted correctly. Compare it with the majority-class row first, since a model that only predicts the majority class gets that score.
- **Log-loss** measures the quality of the probabilities, with lower being better. A constant guess at the training up-fraction gives about 0.693 for a balanced set. The sign heuristic outputs only hard labels, so its log-loss is reported as n/a.
- **Test N** is the number of labeled test rows. Small N means wide uncertainty.
- The learned weights are on standardized features. Their sign shows the direction of each feature's effect, and their magnitude is comparable across features only within one run.

A logistic model that does not beat both baselines on accuracy and log-loss has learned nothing usable on that data.

## Synthetic results

`--synthetic` generates 200,000 steps (seed 42). The output from the run used to verify this change:

- Train rows: 139,995. Test rows: 59,995.
- Majority-class accuracy: 0.4895. Sign-of-imbalance accuracy: 0.7511. Logistic accuracy: 0.7517, log-loss 0.5075.

The synthetic run prints this banner at the start and at the end:

```
SYNTHETIC DATA: planted signal, validates the pipeline only, not a trading edge
```

## Caveats (read before drawing conclusions)

- **Synthetic data has a planted signal.** The generator makes the next move up with probability `sigmoid(2.0 * imbalance)`, so the imbalance feature predicts direction by construction. The synthetic run shows that the pipeline runs end to end and that the model learns the planted signal. It says nothing about whether any real market has this edge.
- **Real CME data** requires feeding real top-of-book snapshots through `--csv`. Producing that file from the order book is outside this predictor. Check for data gaps, session boundaries, and stale quotes before trusting the output.
- **Transaction costs, latency, and queue position are NOT modeled.** A predicted direction is not a tradable profit. A realistic backtest needs fill probabilities, the cost of crossing the spread, and the delay between a signal and an order reaching the book.
- **Evaluation is a single chronological split**, not a rolling walk-forward with re-training. A single split can look good by luck of the period it covers. Repeating the evaluation over several periods is the next step before drawing any conclusion.
- Label horizons are measured in snapshots, not in clock time. If the snapshot rate varies, the same `--horizon` means different durations.
