package lab3.stage1;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight 2-level work plan for a single query.
 *
 * <p>Direct flights (0 stops) are evaluated immediately during plan construction.
 * All remaining 1st-leg flights are paired with their valid 2nd-leg range {@code [leg2Start, leg2End)}
 * and indexed by a prefix sum of 2nd-leg counts. This maps the skewed 2-level search space onto a uniform
 * linear range {@code [0, totalLeg2)} that can be split evenly across any chunk size / recursion threshold,
 * breaking up hub flights automatically.
 */
final class WorkPlan {
    final int[] leg1Indices;
    final int[] leg2Starts;
    final long[] workPrefix; // length = itemsCount + 1, workPrefix[0] = 0, workPrefix[itemsCount] = totalLeg2
    final int itemsCount;
    final long totalLeg2;
    final long directCount;

    private WorkPlan(int[] leg1Indices, int[] leg2Starts, long[] workPrefix, int itemsCount, long directCount) {
        this.leg1Indices = leg1Indices;
        this.leg2Starts = leg2Starts;
        this.workPrefix = workPrefix;
        this.itemsCount = itemsCount;
        this.totalLeg2 = workPrefix[itemsCount];
        this.directCount = directCount;
    }

    static WorkPlan build(
            FlightIndex flightIdx,
            int depAirport,
            int arrAirport,
            int depDay,
            TopK directTop,
            AtomicInteger sharedMaxPrice
    ) {
        int[] leg1Range = RouteSolver.firstFlightRange(flightIdx, depAirport, depDay);
        int leg1Start = leg1Range[0];
        int leg1End = leg1Range[1];
        int capacity = Math.max(1, leg1End - leg1Start);

        int[] leg1Indices = new int[capacity];
        int[] leg2Starts = new int[capacity];
        long[] workPrefix = new long[capacity + 1];
        int itemsCount = 0;
        long directCount = 0;
        long totalLeg2 = 0;

        for (int leg1Idx = leg1Start; leg1Idx < leg1End; leg1Idx++) {
            int stop1Airport = flightIdx.fromTo[leg1Idx];
            if (stop1Airport == depAirport) continue;

            if (stop1Airport == arrAirport) {
                directCount++;
                int directPrice = flightIdx.fromPrice[leg1Idx];
                int directDuration = flightIdx.fromArr[leg1Idx] - flightIdx.fromDep[leg1Idx];
                int currMaxPrice = Math.min(directTop.worstPrice(), sharedMaxPrice.getOpaque());
                if (directPrice <= currMaxPrice
                        && directTop.offer(directPrice, directDuration, flightIdx.fromFlightId[leg1Idx], -1, -1)) {
                    int newWorstPrice = directTop.worstPrice();
                    if (newWorstPrice < currMaxPrice) {
                        RouteSolver.tightenBound(sharedMaxPrice, newWorstPrice);
                    }
                }
                continue;
            }

            int stopFlightsStart = flightIdx.fromOffset[stop1Airport];
            int stopFlightsEnd = flightIdx.fromOffset[stop1Airport + 1];
            if (stopFlightsStart == stopFlightsEnd) continue;

            int leg1Arr = flightIdx.fromArr[leg1Idx];
            int earliestSecondDep = leg1Arr + RouteSolver.MIN_LAYOVER;
            int latestSecondDep = leg1Arr + RouteSolver.MAX_LAYOVER;
            if (flightIdx.fromDep[stopFlightsEnd - 1] < earliestSecondDep
                    || flightIdx.fromDep[stopFlightsStart] > latestSecondDep) {
                continue;
            }

            int leg2Start = FlightIndex.lowerBound(
                    flightIdx.fromDep, stopFlightsStart, stopFlightsEnd, earliestSecondDep);
            int leg2End = FlightIndex.upperBound(
                    flightIdx.fromDep, leg2Start, stopFlightsEnd, latestSecondDep);
            int legs2Count = leg2End - leg2Start;
            if (legs2Count <= 0) continue;

            leg1Indices[itemsCount] = leg1Idx;
            leg2Starts[itemsCount] = leg2Start;
            totalLeg2 += legs2Count;
            workPrefix[itemsCount + 1] = totalLeg2;
            itemsCount++;
        }

        return new WorkPlan(leg1Indices, leg2Starts, workPrefix, itemsCount, directCount);
    }

    /** Evaluates the linear work slice {@code [workStart, workEnd)} into {@code state}. */
    void evalWorkRange(
            FlightIndex flightIdx,
            int depAirport,
            int arrAirport,
            long workStart,
            long workEnd,
            WorkerState state,
            AtomicInteger sharedMaxPrice,
            boolean trackTiming
    ) {
        if (workStart >= workEnd) return;
        long startTimeNanos = trackTiming ? System.nanoTime() : 0L;

        int itemIdx = findItemIdx(workStart);
        long currPos = workStart;
        long routesCount = 0;

        while (currPos < workEnd && itemIdx < itemsCount) {
            long itemStart = workPrefix[itemIdx];
            long itemEnd = workPrefix[itemIdx + 1];
            long segEnd = Math.min(workEnd, itemEnd);

            int sliceStart = leg2Starts[itemIdx] + (int) (currPos - itemStart);
            int sliceEnd = leg2Starts[itemIdx] + (int) (segEnd - itemStart);

            routesCount += RouteSolver.evalLeg2Slice(
                    flightIdx,
                    depAirport,
                    arrAirport,
                    leg1Indices[itemIdx],
                    sliceStart,
                    sliceEnd,
                    state.top,
                    sharedMaxPrice
            );

            currPos = segEnd;
            itemIdx++;
        }

        state.count += routesCount;
        state.leg2Processed += (workEnd - workStart);
        state.tasksExecuted++;
        if (trackTiming) {
            state.workNanos += (System.nanoTime() - startTimeNanos);
        }
    }

    private int findItemIdx(long workPos) {
        int left = 0;
        int right = itemsCount - 1;
        while (left < right) {
            int mid = (left + right) >>> 1;
            if (workPrefix[mid + 1] <= workPos) left = mid + 1;
            else right = mid;
        }
        return left;
    }
}
