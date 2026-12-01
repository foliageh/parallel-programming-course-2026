package lab3.stage1;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Simple parallel version: manual {@link Thread}s with static contiguous splitting of 1st-leg flights.
 *
 * <p>Deliberately splits only at level 1 (by 1st-leg flight count) to expose hub-induced load imbalance
 * in per-thread measurements and serve as the simple baseline against dynamic/work-stealing versions.
 */
public final class StaticThreadSolver implements RouteSolver {
    private final FlightIndex flightIdx;
    private final int threads;

    public StaticThreadSolver(FlightIndex flightIdx, int threads) {
        if (threads < 1) throw new IllegalArgumentException("threads must be >= 1");
        this.flightIdx = flightIdx;
        this.threads = threads;
    }

    @Override
    public String name() {
        return "static";
    }

    @Override
    public QueryResult solve(int depAirport, int arrAirport, int depDay, boolean collectThreadStats) {
        long startTimeNanos = System.nanoTime();
        int[] leg1Range = RouteSolver.firstFlightRange(flightIdx, depAirport, depDay);
        int leg1Start = leg1Range[0];
        int leg1End = leg1Range[1];
        int legs1Count = leg1End - leg1Start;

        AtomicInteger sharedMaxPrice = new AtomicInteger(Integer.MAX_VALUE);
        WorkerState[] states = new WorkerState[threads];
        Thread[] workers = new Thread[threads];

        for (int threadIdx = 0; threadIdx < threads; threadIdx++) {
            int chunkStart = leg1Start + (int) ((long) threadIdx * legs1Count / threads);
            int chunkEnd = leg1Start + (int) ((long) (threadIdx + 1) * legs1Count / threads);
            WorkerState state = new WorkerState("static-" + threadIdx);
            states[threadIdx] = state;
            workers[threadIdx] = new Thread(() -> {
                long workerStartNanos = collectThreadStats ? System.nanoTime() : 0L;
                long[] scannedLeg2 = collectThreadStats ? new long[1] : null;
                long workerRoutes = 0;
                for (int leg1Idx = chunkStart; leg1Idx < chunkEnd; leg1Idx++) {
                    workerRoutes += RouteSolver.evalFirstFlight(
                            flightIdx, depAirport, arrAirport, leg1Idx, state.top, sharedMaxPrice, scannedLeg2);
                }
                state.count = workerRoutes;
                state.tasksExecuted = (chunkStart < chunkEnd) ? 1 : 0;
                if (collectThreadStats) {
                    state.leg2Processed = scannedLeg2[0];
                    state.workNanos = System.nanoTime() - workerStartNanos;
                }
            }, "static-worker-" + threadIdx);
            workers[threadIdx].start();
        }

        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }

        long totalRoutes = 0;
        TopK mergedTop = new TopK();
        List<QueryResult.ThreadStat> threadStats = collectThreadStats ? new ArrayList<>(threads) : List.of();
        for (WorkerState state : states) {
            totalRoutes += state.count;
            mergedTop.merge(state.top);
            if (collectThreadStats) threadStats.add(state.toStat());
        }

        long elapsedNanos = System.nanoTime() - startTimeNanos;
        return new QueryResult(totalRoutes, mergedTop, elapsedNanos, threadStats);
    }
}
