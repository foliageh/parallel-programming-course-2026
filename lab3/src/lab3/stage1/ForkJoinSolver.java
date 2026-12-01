package lab3.stage1;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Parallel version using {@link ForkJoinPool} and recursive divide-and-conquer ({@link RecursiveAction})
 * with work-stealing over the 2-level {@link WorkPlan}.
 *
 * <p>Ranges larger than {@code threshold} (2nd-leg flights) are split in half recursively until leaf
 * tasks have size {@code <= threshold}. Each ForkJoin worker accumulates into its own padded slot.
 */
public final class ForkJoinSolver implements RouteSolver {
    private static final class IdWorkerThread extends ForkJoinWorkerThread {
        final int workerIdx;
        int epoch = -1;
        WorkerState state;

        IdWorkerThread(ForkJoinPool pool, int workerIdx) {
            super(pool);
            this.workerIdx = workerIdx;
            setName("fj-" + workerIdx);
        }
    }

    private final FlightIndex flightIdx;
    private final int threads;
    private final int threshold;
    private final ForkJoinPool pool;
    private int nextEpoch = 0;

    public ForkJoinSolver(FlightIndex flightIdx, int threads, int threshold) {
        if (threads < 1) throw new IllegalArgumentException("threads must be >= 1");
        if (threshold < 1) throw new IllegalArgumentException("threshold must be >= 1");
        this.flightIdx = flightIdx;
        this.threads = threads;
        this.threshold = threshold;
        AtomicInteger nextWorkerIdx = new AtomicInteger();
        this.pool = new ForkJoinPool(
                threads,
                fjPool -> new IdWorkerThread(fjPool, nextWorkerIdx.getAndIncrement()),
                null,
                false
        );
    }

    @Override
    public String name() {
        return "forkjoin";
    }

    @Override
    public QueryResult solve(int depAirport, int arrAirport, int depDay, boolean collectThreadStats) {
        long startTimeNanos = System.nanoTime();
        TopK mergedTop = new TopK();
        AtomicInteger sharedMaxPrice = new AtomicInteger(Integer.MAX_VALUE);

        WorkPlan plan = WorkPlan.build(flightIdx, depAirport, arrAirport, depDay, mergedTop, sharedMaxPrice);
        long totalRoutes = plan.directCount;

        final int currEpoch = ++nextEpoch;
        ConcurrentLinkedQueue<WorkerState> usedStates = new ConcurrentLinkedQueue<>();

        if (plan.totalLeg2 > 0) {
            class SplitTask extends RecursiveAction {
                final long workStart;
                final long workEnd;

                SplitTask(long workStart, long workEnd) {
                    this.workStart = workStart;
                    this.workEnd = workEnd;
                }

                @Override
                protected void compute() {
                    long rangeLen = workEnd - workStart;
                    if (rangeLen <= threshold) {
                        IdWorkerThread worker = (IdWorkerThread) Thread.currentThread();
                        WorkerState state = worker.state;
                        if (worker.epoch != currEpoch) {
                            state = new WorkerState(worker.getName());
                            worker.state = state;
                            worker.epoch = currEpoch;
                            usedStates.add(state);
                        }
                        plan.evalWorkRange(
                                flightIdx,
                                depAirport,
                                arrAirport,
                                workStart,
                                workEnd,
                                state,
                                sharedMaxPrice,
                                collectThreadStats
                        );
                        return;
                    }
                    long workMid = (workStart + workEnd) >>> 1;
                    SplitTask leftTask = new SplitTask(workStart, workMid);
                    SplitTask rightTask = new SplitTask(workMid, workEnd);
                    leftTask.fork();
                    rightTask.compute();
                    leftTask.join();
                }
            }
            // submit().join() guarantees execution runs strictly on ForkJoinPool worker threads
            pool.submit(new SplitTask(0, plan.totalLeg2)).join();
        }

        List<WorkerState> sortedStates = new ArrayList<>(usedStates);
        sortedStates.sort(Comparator.comparingInt(
                state -> Integer.parseInt(state.name.substring(state.name.indexOf('-') + 1))));

        List<QueryResult.ThreadStat> threadStats = collectThreadStats ? new ArrayList<>(sortedStates.size()) : List.of();
        for (WorkerState state : sortedStates) {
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
