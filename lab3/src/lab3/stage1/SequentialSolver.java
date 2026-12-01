package lab3.stage1;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Baseline single-threaded solver. */
public final class SequentialSolver implements RouteSolver {
    private final FlightIndex flightIdx;

    public SequentialSolver(FlightIndex flightIdx) {
        this.flightIdx = flightIdx;
    }

    @Override
    public String name() {
        return "seq";
    }

    @Override
    public QueryResult solve(int depAirport, int arrAirport, int depDay, boolean collectThreadStats) {
        long startTimeNanos = System.nanoTime();
        int[] leg1Range = RouteSolver.firstFlightRange(flightIdx, depAirport, depDay);
        int leg1Start = leg1Range[0];
        int leg1End = leg1Range[1];

        TopK topRoutes = new TopK();
        AtomicInteger maxPrice = new AtomicInteger(Integer.MAX_VALUE);
        long[] scannedLeg2 = collectThreadStats ? new long[1] : null;
        long routesCount = 0;

        for (int leg1Idx = leg1Start; leg1Idx < leg1End; leg1Idx++) {
            routesCount += RouteSolver.evalFirstFlight(
                    flightIdx,
                    depAirport,
                    arrAirport,
                    leg1Idx,
                    topRoutes,
                    maxPrice,
                    scannedLeg2
            );
        }

        long elapsedNanos = System.nanoTime() - startTimeNanos;
        List<QueryResult.ThreadStat> threadStats = collectThreadStats
                ? List.of(new QueryResult.ThreadStat("main", elapsedNanos, routesCount, scannedLeg2[0], 1))
                : List.of();
        return new QueryResult(routesCount, topRoutes, elapsedNanos, threadStats);
    }
}
