package lab3.stage2;

import lab3.Answer;
import lab3.Flight;
import lab3.PriceKey;
import lab3.PriceResult;
import lab3.Search;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared Stage 2 helper for deduplicating segment price keys within a single search
 * and assembling the final {@link Answer} according to the lab rules.
 */
public final class SearchAnswerBuilder {
    private SearchAnswerBuilder() {}

    /**
     * Collects all unique {@link PriceKey}s needed for {@code search}, preserving encounter order.
     * Deduplication is strictly per-search because mock prices and {@code DONE} accounting depend on {@code searchId}.
     */
    public static List<PriceKey> collectUniquePriceKeys(Search search) {
        Set<PriceKey> uniqueKeys = new LinkedHashSet<>();
        for (Search.Route route : search.routes()) {
            for (Flight flight : route.flights()) {
                uniqueKeys.add(flight.priceKey());
            }
        }
        return new ArrayList<>(uniqueKeys);
    }

    /**
     * Builds {@link Answer} from the {@code OK} airline replies collected for {@code search}.
     *
     * <p>Rules per route:
     * <ul>
     *   <li>If any flight's key has an {@code OK} reply and the flight is absent from it -> {@code NO_SEATS} immediately.</li>
     *   <li>Else if every flight's key has an {@code OK} reply with a seat -> {@code PRICED(sum)}.</li>
     *   <li>Otherwise -> {@code UNPRICED}.</li>
     * </ul>
     */
    public static Answer buildAnswer(Search search, Map<PriceKey, PriceResult> okResultsByKey) {
        List<Search.Route> candidateRoutes = search.routes();
        List<Answer.RouteResult> routeResults = new ArrayList<>(candidateRoutes.size());

        for (Search.Route route : candidateRoutes) {
            boolean anyNoSeats = false;
            boolean allPriced = true;
            int totalPrice = 0;

            for (Flight flight : route.flights()) {
                PriceResult priceResult = okResultsByKey.get(flight.priceKey());
                if (priceResult == null || !priceResult.ok()) {
                    allPriced = false;
                    continue;
                }
                int livePrice = priceResult.priceOf(flight.id());
                if (livePrice < 0) {
                    anyNoSeats = true;
                    break;
                }
                totalPrice += livePrice;
            }

            if (anyNoSeats) {
                routeResults.add(Answer.RouteResult.NO_SEATS);
            } else if (allPriced) {
                routeResults.add(Answer.RouteResult.priced(totalPrice));
            } else {
                routeResults.add(Answer.RouteResult.UNPRICED);
            }
        }

        return Answer.of(search, routeResults);
    }
}
