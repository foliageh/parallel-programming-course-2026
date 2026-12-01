package lab3.stage1;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Common interface for Stage 1 route solvers plus the shared exact evaluation kernel.
 *
 * <p>Every solver (sequential and parallel) uses the exact same kernel methods so performance
 * comparisons reflect pure parallelization overhead and load balance rather than algorithmic drift.
 */
public interface RouteSolver extends AutoCloseable {
    String name();

    QueryResult solve(int depAirport, int arrAirport, int depDay, boolean collectThreadStats);

    @Override
    default void close() {}

    int MIN_LAYOVER = 60;
    int MAX_LAYOVER = 360;

    /**
     * Evaluates a slice {@code [leg2Start, leg2End)} of 2nd-leg flights departing from
     * {@code stop1Airport = fromTo[leg1Idx]} for a single 1st-leg flight {@code leg1Idx}.
     *
     * @return total number of valid 1-stop and 2-stop routes found in this slice
     */
    static long evalLeg2Slice(
            FlightIndex flightIdx,
            int depAirport,
            int arrAirport,
            int leg1Idx,
            int leg2Start,
            int leg2End,
            TopK localTop,
            AtomicInteger sharedMaxPrice
    ) {
        final int airportsCount = flightIdx.airportsCount;
        final int leg1Dep = flightIdx.fromDep[leg1Idx];
        final int stop1Airport = flightIdx.fromTo[leg1Idx];
        final int leg1Price = flightIdx.fromPrice[leg1Idx];
        final int leg1Id = flightIdx.fromFlightId[leg1Idx];

        final short[] fromArr = flightIdx.fromArr;
        final short[] fromTo = flightIdx.fromTo;
        final int[] fromPrice = flightIdx.fromPrice;
        final int[] fromFlightId = flightIdx.fromFlightId;

        final int[] pairOffset = flightIdx.pairOffset;
        final int[] pairMinPrice = flightIdx.pairMinPrice;
        final short[] pairDep = flightIdx.pairDep;
        final short[] pairArr = flightIdx.pairArr;
        final int[] pairPrice = flightIdx.pairPrice;
        final int[] pairFlightId = flightIdx.pairFlightId;

        int currMaxPrice = Math.min(localTop.worstPrice(), sharedMaxPrice.getOpaque());
        long routesCount = 0;

        for (int leg2Idx = leg2Start; leg2Idx < leg2End; leg2Idx++) {
            int stop2Airport = fromTo[leg2Idx];
            if (stop2Airport == depAirport || stop2Airport == stop1Airport) continue;

            int leg2Arr = fromArr[leg2Idx];
            int twoLegsPrice = leg1Price + fromPrice[leg2Idx];
            int leg2Id = fromFlightId[leg2Idx];

            if (stop2Airport == arrAirport) {
                routesCount++;
                if (twoLegsPrice <= currMaxPrice) {
                    if (localTop.offer(twoLegsPrice, leg2Arr - leg1Dep, leg1Id, leg2Id, -1)) {
                        int newWorstPrice = localTop.worstPrice();
                        if (newWorstPrice < currMaxPrice) {
                            currMaxPrice = tightenBound(sharedMaxPrice, newWorstPrice);
                        }
                    }
                }
                continue;
            }

            // 2-stop route: stop2Airport -> arrAirport
            int pairIdx = stop2Airport * airportsCount + arrAirport;
            int pairStart = pairOffset[pairIdx];
            int pairEnd = pairOffset[pairIdx + 1];
            if (pairStart == pairEnd) continue;

            int earliestThirdDep = leg2Arr + MIN_LAYOVER;
            int latestThirdDep = leg2Arr + MAX_LAYOVER;
            if (pairDep[pairEnd - 1] < earliestThirdDep || pairDep[pairStart] > latestThirdDep) continue;

            int leg3Start = FlightIndex.lowerBound(pairDep, pairStart, pairEnd, earliestThirdDep);
            int leg3End = FlightIndex.upperBound(pairDep, leg3Start, pairEnd, latestThirdDep);
            int legs3Count = leg3End - leg3Start;
            if (legs3Count <= 0) continue;

            routesCount += legs3Count;

            // Exact lossless pruning: if even the cheapest flight on stop2Airport->arrAirport
            // exceeds the 10th-best price, no flight in [leg3Start, leg3End) can enter top-10.
            if (twoLegsPrice + pairMinPrice[pairIdx] > currMaxPrice) continue;

            for (int leg3Idx = leg3Start; leg3Idx < leg3End; leg3Idx++) {
                int totalPrice = twoLegsPrice + pairPrice[leg3Idx];
                if (totalPrice <= currMaxPrice) {
                    int duration = pairArr[leg3Idx] - leg1Dep;
                    if (localTop.offer(totalPrice, duration, leg1Id, leg2Id, pairFlightId[leg3Idx])) {
                        int newWorstPrice = localTop.worstPrice();
                        if (newWorstPrice < currMaxPrice) {
                            currMaxPrice = tightenBound(sharedMaxPrice, newWorstPrice);
                        }
                    }
                }
            }
        }
        return routesCount;
    }

    /**
     * Evaluates a single 1st-leg flight {@code leg1Idx} completely (direct or all 1-stop/2-stop extensions).
     *
     * @param scannedLeg2Counter optional 1-element array incremented by the number of 2nd-leg flights scanned
     */
    static long evalFirstFlight(
            FlightIndex flightIdx,
            int depAirport,
            int arrAirport,
            int leg1Idx,
            TopK localTop,
            AtomicInteger sharedMaxPrice,
            long[] scannedLeg2Counter
    ) {
        int stop1Airport = flightIdx.fromTo[leg1Idx];
        if (stop1Airport == depAirport) return 0;

        if (stop1Airport == arrAirport) {
            int directPrice = flightIdx.fromPrice[leg1Idx];
            int directDuration = flightIdx.fromArr[leg1Idx] - flightIdx.fromDep[leg1Idx];
            int currMaxPrice = Math.min(localTop.worstPrice(), sharedMaxPrice.getOpaque());
            if (directPrice <= currMaxPrice
                    && localTop.offer(directPrice, directDuration, flightIdx.fromFlightId[leg1Idx], -1, -1)) {
                int newWorstPrice = localTop.worstPrice();
                if (newWorstPrice < currMaxPrice) {
                    tightenBound(sharedMaxPrice, newWorstPrice);
                }
            }
            return 1;
        }

        int stopFlightsStart = flightIdx.fromOffset[stop1Airport];
        int stopFlightsEnd = flightIdx.fromOffset[stop1Airport + 1];
        if (stopFlightsStart == stopFlightsEnd) return 0;

        int leg1Arr = flightIdx.fromArr[leg1Idx];
        int earliestSecondDep = leg1Arr + MIN_LAYOVER;
        int latestSecondDep = leg1Arr + MAX_LAYOVER;
        if (flightIdx.fromDep[stopFlightsEnd - 1] < earliestSecondDep
                || flightIdx.fromDep[stopFlightsStart] > latestSecondDep) {
            return 0;
        }

        int leg2Start = FlightIndex.lowerBound(
                flightIdx.fromDep, stopFlightsStart, stopFlightsEnd, earliestSecondDep);
        int leg2End = FlightIndex.upperBound(
                flightIdx.fromDep, leg2Start, stopFlightsEnd, latestSecondDep);
        if (leg2Start >= leg2End) return 0;

        if (scannedLeg2Counter != null) {
            scannedLeg2Counter[0] += (leg2End - leg2Start);
        }
        return evalLeg2Slice(
                flightIdx,
                depAirport,
                arrAirport,
                leg1Idx,
                leg2Start,
                leg2End,
                localTop,
                sharedMaxPrice
        );
    }

    /** Finds the contiguous range [start, end) of 1st-leg flights from {@code depAirport} departing on {@code depDay}. */
    static int[] firstFlightRange(FlightIndex flightIdx, int depAirport, int depDay) {
        int depFlightsStart = flightIdx.fromOffset[depAirport];
        int depFlightsEnd = flightIdx.fromOffset[depAirport + 1];
        int dayStartMin = depDay * 1440;
        int dayEndMin = dayStartMin + 1439;
        int leg1Start = FlightIndex.lowerBound(
                flightIdx.fromDep, depFlightsStart, depFlightsEnd, dayStartMin);
        int leg1End = FlightIndex.upperBound(
                flightIdx.fromDep, leg1Start, depFlightsEnd, dayEndMin);
        return new int[] {leg1Start, leg1End};
    }

    static int tightenBound(AtomicInteger sharedMaxPrice, int candidatePrice) {
        while (true) {
            int currMaxPrice = sharedMaxPrice.getOpaque();
            if (candidatePrice >= currMaxPrice) return currMaxPrice;
            if (sharedMaxPrice.weakCompareAndSetRelease(currMaxPrice, candidatePrice)) {
                return candidatePrice;
            }
        }
    }
}
