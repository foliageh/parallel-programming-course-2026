package lab3.stage1;

/**
 * Fixed-capacity sorted container holding the top-10 cheapest routes.
 *
 * <p>Tie-breaking order (matches lab3 README):
 * <ol>
 *   <li>smaller total price</li>
 *   <li>smaller total duration (last.arr - first.dep)</li>
 *   <li>lexicographically smaller flightId sequence (leg1, then leg2, then leg3)</li>
 * </ol>
 *
 * <p>Not thread-safe; intended to be used per-thread/per-task and merged at the end.
 */
public final class TopK {
    public static final int K = 10;

    private final int[] prices = new int[K];
    private final int[] durations = new int[K];
    private final int[] leg1Ids = new int[K];
    private final int[] leg2Ids = new int[K];
    private final int[] leg3Ids = new int[K];
    private int size = 0;

    public int size() {
        return size;
    }

    /** Worst price currently in top-K, or Integer.MAX_VALUE if fewer than K routes are stored. */
    public int worstPrice() {
        return size < K ? Integer.MAX_VALUE : prices[K - 1];
    }

    /** Offers a route to top-K. Returns true if the worst price threshold decreased. */
    public boolean offer(int price, int duration, int leg1Id, int leg2Id, int leg3Id) {
        if (size == K) {
            int lastIdx = K - 1;
            if (!isBetter(price, duration, leg1Id, leg2Id, leg3Id,
                    prices[lastIdx], durations[lastIdx],
                    leg1Ids[lastIdx], leg2Ids[lastIdx], leg3Ids[lastIdx])) {
                return false;
            }
        }
        int prevWorstPrice = worstPrice();
        int insertPos = size < K ? size++ : K - 1;
        while (insertPos > 0 && isBetter(price, duration, leg1Id, leg2Id, leg3Id,
                prices[insertPos - 1], durations[insertPos - 1],
                leg1Ids[insertPos - 1], leg2Ids[insertPos - 1], leg3Ids[insertPos - 1])) {
            prices[insertPos] = prices[insertPos - 1];
            durations[insertPos] = durations[insertPos - 1];
            leg1Ids[insertPos] = leg1Ids[insertPos - 1];
            leg2Ids[insertPos] = leg2Ids[insertPos - 1];
            leg3Ids[insertPos] = leg3Ids[insertPos - 1];
            insertPos--;
        }
        prices[insertPos] = price;
        durations[insertPos] = duration;
        leg1Ids[insertPos] = leg1Id;
        leg2Ids[insertPos] = leg2Id;
        leg3Ids[insertPos] = leg3Id;
        return worstPrice() < prevWorstPrice;
    }

    public void merge(TopK other) {
        for (int idx = 0; idx < other.size; idx++) {
            offer(other.prices[idx], other.durations[idx],
                    other.leg1Ids[idx], other.leg2Ids[idx], other.leg3Ids[idx]);
        }
    }

    public int price(int idx) { return prices[idx]; }
    public int duration(int idx) { return durations[idx]; }
    public int leg1Id(int idx) { return leg1Ids[idx]; }
    public int leg2Id(int idx) { return leg2Ids[idx]; }
    public int leg3Id(int idx) { return leg3Ids[idx]; }

    public String formatLine(int idx) {
        if (leg2Ids[idx] < 0) {
            return "  " + prices[idx] + " " + durations[idx] + " " + leg1Ids[idx];
        } else if (leg3Ids[idx] < 0) {
            return "  " + prices[idx] + " " + durations[idx] + " "
                    + leg1Ids[idx] + "-" + leg2Ids[idx];
        } else {
            return "  " + prices[idx] + " " + durations[idx] + " "
                    + leg1Ids[idx] + "-" + leg2Ids[idx] + "-" + leg3Ids[idx];
        }
    }

    private static boolean isBetter(
            int priceA, int durA, int leg1A, int leg2A, int leg3A,
            int priceB, int durB, int leg1B, int leg2B, int leg3B
    ) {
        if (priceA != priceB) return priceA < priceB;
        if (durA != durB) return durA < durB;
        if (leg1A != leg1B) return leg1A < leg1B;
        if (leg2A != leg2B) return leg2A < leg2B;
        return leg3A < leg3B;
    }
}
