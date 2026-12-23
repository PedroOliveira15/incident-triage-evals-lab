package dev.pedro.triage.eval;

import java.util.List;

import dev.pedro.triage.Decision;
import dev.pedro.triage.Runbook;
import dev.pedro.triage.Runbook.Category;

record Scorecard(int cases, int failedCalls, double macroF1, int exactRunbooks, int actionable,
                 int wrongRunbooks, int abstainedOnActionable, int correctReviews, int reviewCases,
                 double p95Millis) {

    record Observation(String id, Runbook expected, Decision decision, long micros) {}

    static Scorecard from(List<Observation> rows) {
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("An empty evaluation has no score.");
        }
        int failed = 0;
        int exact = 0;
        int wrongRunbooks = 0;
        int reviewCases = 0;
        int correctReviews = 0;
        int abstainedOnActionable = 0;
        for (var row : rows) {
            boolean review = row.expected() == Runbook.REVIEW;
            if (review) {
                reviewCases++;
            }
            if (row.decision().failed()) {
                failed++;
            } else if (row.decision().runbook() == Runbook.REVIEW) {
                if (review) {
                    correctReviews++;
                } else {
                    abstainedOnActionable++;
                }
            } else if (row.decision().runbook() == row.expected()) {
                exact++;
            } else if (!review) {
                wrongRunbooks++;
            }
        }

        long[] latencies = rows.stream().mapToLong(Observation::micros).sorted().toArray();
        int rank = (int) Math.ceil(0.95 * rows.size());
        return new Scorecard(rows.size(), failed, macroF1(rows), exact, rows.size() - reviewCases,
                wrongRunbooks, abstainedOnActionable, correctReviews, reviewCases, latencies[rank - 1] / 1000.0);
    }

    private static double macroF1(List<Observation> rows) {
        double sum = 0;
        for (Category category : Category.values()) {
            int actual = 0;
            int predicted = 0;
            int truePositives = 0;
            for (var row : rows) {
                boolean expected = row.expected().category() == category;
                boolean matched = !row.decision().failed() && row.decision().runbook().category() == category;
                if (expected) {
                    actual++;
                }
                if (matched) {
                    predicted++;
                }
                if (expected && matched) {
                    truePositives++;
                }
            }
            if (actual + predicted > 0) {
                sum += 2.0 * truePositives / (actual + predicted);
            }
        }
        return sum / Category.values().length;
    }
}
