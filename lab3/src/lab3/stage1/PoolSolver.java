package lab3.stage1;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Parallel version using a fixed {@link ExecutorService} thread pool with dynamic 2-level task chunking.
 *
 * <p>The query's 2-level work space {@code [0, totalLeg2)} is sliced into uniform tasks of size
 * {@code threshold} (2nd-leg flights per task) and submitted to the shared pool queue.
 */
public final class PoolSolver implements RouteSolver {
    private static final class PoolWorkerThread extends Thread {
        final int workerIdx;

        PoolWorkerThread(Runnable task, int workerIdx) {
            super(task, "pool-worker-" + workerIdx);
            this.workerIdx = workerIdx;
        }
    }

    private final FlightIndex flightIdx;
    private final int threads;
    private final int threshold;
    private final ExecutorService pool;

    public PoolSolver(FlightIndex flightIdx, int threads, int threshold) {
        if (threads < 1) throw new IllegalArgumentException("threads must be >= 1");
        if (threshold < 1) throw new IllegalArgumentException("threshold must be >= 1");
        this.flightIdx = flightIdx;
        this.threads = threads;
        this.threshold = threshold;
        AtomicInteger nextWorkerIdx = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(threads, task -> {
            PoolWorkerThread worker = new PoolWorkerThread(task, nextWorkerIdx.getAndIncrement());
            worker.setDaemon(true);
            return worker;
        });
    }

    @Override
    public String name() {
        return "pool";
    }

    @Override
    public QueryResult solve(int depAirport, int arrAirport, int depDay, boolean collectThreadStats) {
        long startTimeNanos = System.nanoTime();
        TopK mergedTop = new TopK();
        AtomicInteger sharedMaxPrice = new AtomicInteger(Integer.MAX_VALUE);

        WorkPlan plan = WorkPlan.build(flightIdx, depAirport, arrAirport, depDay, mergedTop, sharedMaxPrice);
        long totalRoutes = plan.directCount;

        WorkerState[] states = new WorkerState[threads];
        for (int workerIdx = 0; workerIdx < threads; workerIdx++) {
            states[workerIdx] = new WorkerState("pool-" + workerIdx);
        }

        if (plan.totalLeg2 > 0) {
            int tasksCount = (int) ((plan.totalLeg2 + threshold - 1) / threshold);
            CountDownLatch doneLatch = new CountDownLatch(tasksCount);
            for (int taskIdx = 0; taskIdx < tasksCount; taskIdx++) {
                long workStart = (long) taskIdx * threshold;
                long workEnd = Math.min(plan.totalLeg2, workStart + threshold);
                pool.execute(() -> {
                    try {
                        int workerIdx = ((PoolWorkerThread) Thread.currentThread()).workerIdx;
                        plan.evalWorkRange(
                                flightIdx,
                                depAirport,
                                arrAirport,
                                workStart,
                                workEnd,
                                states[workerIdx],
                                sharedMaxPrice,
                                collectThreadStats
                        );
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }
            try {
                doneLatch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }

        List<QueryResult.ThreadStat> threadStats = collectThreadStats ? new ArrayList<>(threads) : List.of();
        for (WorkerState state : states) {
            totalRoutes += state.count;
            mergedTop.merge(state.top);
            if (collectThreadStats) threadStats.add(state.toStat());
        }

        long elapsedNanos = System.nanoTime() - startTimeNanos;
        return new QueryResult(totalRoutes, mergedTop, elapsedNanos, threadStats);
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
