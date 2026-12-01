package lab3.stage1;

import java.util.List;

/** Result of evaluating a single Stage 1 query, including optional per-thread work breakdown. */
public record QueryResult(
        long count,
        TopK top,
        long elapsedNanos,
        List<ThreadStat> threadStats
) {
    public record ThreadStat(
            String threadName,
            long workNanos,
            long routesCounted,
            long leg2Processed,
            long tasksExecuted
    ) {}

    public long elapsedMs() {
        return Math.round(elapsedNanos / 1_000_000.0);
    }

    public double elapsedMsExact() {
        return elapsedNanos / 1_000_000.0;
    }
}
