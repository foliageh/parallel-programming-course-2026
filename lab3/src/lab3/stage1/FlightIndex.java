package lab3.stage1;

import lab3.Schedule;

import java.util.Arrays;

/**
 * Read-only Structure-of-Arrays index over {@link Schedule}, built once before queries.
 *
 * <p>Provides two CSR (Compressed Sparse Row) views, both sorted by departure time ascending:
 * <ul>
 *   <li>{@code byFrom[airport]} — all outgoing flights from an airport (for 1st and 2nd legs).</li>
 *   <li>{@code byPair[from * airportsCount + to]} — all flights on a directed edge (for O(log K) counting
 *       and exact min-price pruning of the 3rd leg).</li>
 * </ul>
 */
public final class FlightIndex {
    public final int airportsCount;
    public final int flightsCount;
    private final Schedule schedule;

    // CSR by departure airport, sorted by departure minute ascending
    public final int[] fromOffset;
    public final short[] fromDep;
    public final short[] fromArr;
    public final short[] fromTo;
    public final int[] fromPrice;
    public final int[] fromFlightId;

    // CSR by (depAirport, arrAirport) pair, sorted by departure minute ascending
    public final int[] pairOffset;
    public final int[] pairMinPrice;
    public final short[] pairDep;
    public final short[] pairArr;
    public final int[] pairPrice;
    public final int[] pairFlightId;

    private FlightIndex(Schedule schedule) {
        this.schedule = schedule;
        this.airportsCount = schedule.nAirports;
        this.flightsCount = schedule.nFlights;
        if (airportsCount > Short.MAX_VALUE) {
            throw new IllegalArgumentException("airportsCount exceeds short range: " + airportsCount);
        }

        int pairsCount = airportsCount * airportsCount;
        int[] fromCounts = new int[airportsCount];
        int[] pairCounts = new int[pairsCount];
        int[] minPrices = new int[pairsCount];
        Arrays.fill(minPrices, Integer.MAX_VALUE);

        int maxDep = 0;
        for (int flightId = 0; flightId < flightsCount; flightId++) {
            int dep = schedule.dep(flightId);
            int arr = schedule.arr(flightId);
            int from = schedule.from(flightId);
            int to = schedule.to(flightId);
            int price = schedule.price(flightId);
            if (dep < 0 || dep > Short.MAX_VALUE || arr < 0 || arr > Short.MAX_VALUE) {
                throw new IllegalArgumentException("dep/arr out of short range for flight " + flightId);
            }
            if (dep > maxDep) maxDep = dep;
            fromCounts[from]++;
            int pairIdx = from * airportsCount + to;
            pairCounts[pairIdx]++;
            if (price < minPrices[pairIdx]) minPrices[pairIdx] = price;
        }
        this.pairMinPrice = minPrices;

        // Global counting sort of flightIds by departure minute ascending (stable, O(N + maxDep)).
        // Scattering flights in dep-ascending order into per-from and per-pair buckets
        // automatically leaves every bucket sorted by departure minute ascending.
        int[] depCounts = new int[maxDep + 1];
        for (int flightId = 0; flightId < flightsCount; flightId++) {
            depCounts[schedule.dep(flightId)]++;
        }
        int[] depWritePos = new int[maxDep + 1];
        int offset = 0;
        for (int depMin = 0; depMin <= maxDep; depMin++) {
            depWritePos[depMin] = offset;
            offset += depCounts[depMin];
        }
        int[] flightIdsByDep = new int[flightsCount];
        for (int flightId = 0; flightId < flightsCount; flightId++) {
            int depMin = schedule.dep(flightId);
            flightIdsByDep[depWritePos[depMin]++] = flightId;
        }

        // Prefix sums for CSR offsets
        this.fromOffset = new int[airportsCount + 1];
        for (int airport = 0; airport < airportsCount; airport++) {
            fromOffset[airport + 1] = fromOffset[airport] + fromCounts[airport];
        }
        this.pairOffset = new int[pairsCount + 1];
        for (int pairIdx = 0; pairIdx < pairsCount; pairIdx++) {
            pairOffset[pairIdx + 1] = pairOffset[pairIdx] + pairCounts[pairIdx];
        }

        this.fromDep = new short[flightsCount];
        this.fromArr = new short[flightsCount];
        this.fromTo = new short[flightsCount];
        this.fromPrice = new int[flightsCount];
        this.fromFlightId = new int[flightsCount];

        this.pairDep = new short[flightsCount];
        this.pairArr = new short[flightsCount];
        this.pairPrice = new int[flightsCount];
        this.pairFlightId = new int[flightsCount];

        int[] fromWritePos = Arrays.copyOf(fromOffset, airportsCount);
        int[] pairWritePos = Arrays.copyOf(pairOffset, pairsCount);

        for (int k = 0; k < flightsCount; k++) {
            int flightId = flightIdsByDep[k];
            short dep = (short) schedule.dep(flightId);
            short arr = (short) schedule.arr(flightId);
            int from = schedule.from(flightId);
            int to = schedule.to(flightId);
            int price = schedule.price(flightId);

            int fromPos = fromWritePos[from]++;
            fromDep[fromPos] = dep;
            fromArr[fromPos] = arr;
            fromTo[fromPos] = (short) to;
            fromPrice[fromPos] = price;
            fromFlightId[fromPos] = flightId;

            int pairPos = pairWritePos[from * airportsCount + to]++;
            pairDep[pairPos] = dep;
            pairArr[pairPos] = arr;
            pairPrice[pairPos] = price;
            pairFlightId[pairPos] = flightId;
        }
    }

    public static FlightIndex build(Schedule schedule) {
        return new FlightIndex(schedule);
    }

    public int airport(String code) {
        return schedule.airportId(code);
    }

    public String airportCode(int airport) {
        return schedule.airportCode(airport);
    }

    /** First index in [fromIdx, toIdx) with sortedArr[i] >= target. */
    public static int lowerBound(short[] sortedArr, int fromIdx, int toIdx, int target) {
        int left = fromIdx;
        int right = toIdx;
        while (left < right) {
            int mid = (left + right) >>> 1;
            if (sortedArr[mid] < target) left = mid + 1;
            else right = mid;
        }
        return left;
    }

    /** First index in [fromIdx, toIdx) with sortedArr[i] > target. */
    public static int upperBound(short[] sortedArr, int fromIdx, int toIdx, int target) {
        int left = fromIdx;
        int right = toIdx;
        while (left < right) {
            int mid = (left + right) >>> 1;
            if (sortedArr[mid] <= target) left = mid + 1;
            else right = mid;
        }
        return left;
    }
}
