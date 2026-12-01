package lab3.stage1;

/**
 * Cache-line padded per-worker state to avoid false sharing between threads
 * and eliminate per-task TopK allocations.
 */
final class WorkerState {
    // Padding before mutable fields (avoid false sharing with adjacent objects)
    long p0, p1, p2, p3, p4, p5, p6, p7;

    final String name;
    final TopK top = new TopK();
    long count;
    long workNanos;
    long leg2Processed;
    long tasksExecuted;

    // Padding after mutable fields
    long q0, q1, q2, q3, q4, q5, q6, q7;

    WorkerState(String name) {
        this.name = name;
    }

    QueryResult.ThreadStat toStat() {
        return new QueryResult.ThreadStat(name, workNanos, count, leg2Processed, tasksExecuted);
    }
}
