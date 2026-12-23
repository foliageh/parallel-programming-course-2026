package lab3.stage2;

import lab3.Aggregator;
import lab3.AirlineClient;
import lab3.Answer;
import lab3.Kit;
import lab3.PriceCall;
import lab3.PriceKey;
import lab3.PriceResult;
import lab3.Search;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stage 2 non-blocking asynchronous aggregator using {@link CompletableFuture} and {@link AirlineClient#getAsync}.
 *
 * <p>Enforces per-airline concurrency limits without blocking any thread via {@link AirlineLimiter},
 * retries temporary {@code ERR} replies while time remains, and explicitly cancels every in-flight
 * {@link PriceCall} before completing the search {@link Answer} at the deadline.
 *
 * <p>Options ({@code --opt key=value}):
 * <ul>
 *   <li>{@code margin} — safety margin before the 300 ms deadline in ms (default 20)</li>
 *   <li>{@code retries} — max retry attempts on temporary {@code ERR} (default 3)</li>
 * </ul>
 */
public final class AsyncAggregator implements Aggregator {
    private static final long MIN_RETRY_REMAINING_NANOS = 15_000_000L;
    private static final long RACED_REPLY_WAIT_MS = 5L;

    private final AirlineClient client;
    private final Map<String, AirlineLimiter<KeyRequest>> airlineLimiters;
    private final ScheduledExecutorService deadlineScheduler;
    private final long safetyMarginNanos;
    private final int maxRetries;

    public AsyncAggregator(Kit kit) {
        this.client = kit.client();
        int marginMs = kit.intOption("margin", 20);
        this.maxRetries = kit.intOption("retries", 3);
        this.safetyMarginNanos = TimeUnit.MILLISECONDS.toNanos(marginMs);

        Map<String, AirlineLimiter<KeyRequest>> limiters = new ConcurrentHashMap<>();
        for (Map.Entry<String, Integer> entry : kit.limits().entrySet()) {
            limiters.put(entry.getKey(), new AirlineLimiter<>(entry.getValue()));
        }
        this.airlineLimiters = limiters;

        this.deadlineScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "async-agg-deadline");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public CompletableFuture<Answer> search(Search search) {
        List<PriceKey> uniqueKeys = SearchAnswerBuilder.collectUniquePriceKeys(search);
        if (uniqueKeys.isEmpty()) {
            return CompletableFuture.completedFuture(Answer.of(search, List.of()));
        }

        long cutoffNanos = search.deadlineNanos() - safetyMarginNanos;
        SearchSession session = new SearchSession(search, uniqueKeys, cutoffNanos);
        session.start();
        return session.answerFuture;
    }

    @Override
    public void close() {
        deadlineScheduler.shutdownNow();
    }

    /** Tracks all unique price key requests and deadline handling for one search. */
    private final class SearchSession {
        final Search search;
        final List<PriceKey> uniqueKeys;
        final long cutoffNanos;
        final CompletableFuture<Answer> answerFuture = new CompletableFuture<>();
        final ConcurrentHashMap<PriceKey, PriceResult> okResultsByKey = new ConcurrentHashMap<>();
        final KeyRequest[] keyRequests;
        final AtomicInteger pendingKeys;
        final AtomicBoolean finished = new AtomicBoolean(false);
        volatile ScheduledFuture<?> deadlineTask;

        SearchSession(Search search, List<PriceKey> uniqueKeys, long cutoffNanos) {
            this.search = search;
            this.uniqueKeys = uniqueKeys;
            this.cutoffNanos = cutoffNanos;
            this.keyRequests = new KeyRequest[uniqueKeys.size()];
            this.pendingKeys = new AtomicInteger(uniqueKeys.size());
        }

        void start() {
            long delayNanos = cutoffNanos - System.nanoTime();
            if (delayNanos <= 0L) {
                finishAndComplete();
                return;
            }

            for (int index = 0; index < uniqueKeys.size(); index++) {
                PriceKey priceKey = uniqueKeys.get(index);
                AirlineLimiter<KeyRequest> limiter = airlineLimiters.get(priceKey.airline());
                keyRequests[index] = new KeyRequest(this, priceKey, limiter);
            }

            deadlineTask = deadlineScheduler.schedule(this::finishAndComplete, delayNanos, TimeUnit.NANOSECONDS);

            for (KeyRequest keyRequest : keyRequests) {
                if (finished.get()) {
                    break;
                }
                keyRequest.submitAttempt();
            }
        }

        void onKeyTerminal() {
            if (pendingKeys.decrementAndGet() == 0) {
                finishAndComplete();
            }
        }

        void finishAndComplete() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            ScheduledFuture<?> timer = deadlineTask;
            if (timer != null) {
                timer.cancel(false);
            }

            // Explicitly cancel every still-active PriceCall before completing the Answer future,
            // so all CANCEL lines are flushed to the mock before Harness sends DONE.
            for (KeyRequest keyRequest : keyRequests) {
                if (keyRequest != null) {
                    keyRequest.cancelBeforeAnswer();
                }
            }

            answerFuture.complete(SearchAnswerBuilder.buildAnswer(search, okResultsByKey));
        }
    }

    /** Manages retries, slot ownership, and explicit cancellation for one {@link PriceKey} of a search. */
    private final class KeyRequest {
        final SearchSession session;
        final PriceKey priceKey;
        final AirlineLimiter<KeyRequest> limiter;
        final Object lock = new Object();

        volatile boolean cancelled;
        boolean terminal;
        int attemptNumber;
        PriceCall activeCall;
        AtomicBoolean activePermitReleased;

        KeyRequest(SearchSession session, PriceKey priceKey, AirlineLimiter<KeyRequest> limiter) {
            this.session = session;
            this.priceKey = priceKey;
            this.limiter = limiter;
        }

        boolean isCancelled() {
            return cancelled || session.finished.get();
        }

        void submitAttempt() {
            if (isCancelled()) {
                return;
            }
            if (limiter.acquireOrEnqueue(this)) {
                dispatchHoldingPermit(this);
            }
        }

        /**
         * Launches a network request for {@code initialRequest} while holding one concurrency permit on
         * {@link #limiter}. If a request is already cancelled/expired, iteratively hands the permit to the
         * next queued waiter without recursion.
         */
        private void dispatchHoldingPermit(KeyRequest initialRequest) {
            KeyRequest current = initialRequest;
            while (current != null) {
                AtomicBoolean permitReleased = new AtomicBoolean(false);
                PriceCall startedCall = current.tryStartCall(permitReleased);
                if (startedCall != null) {
                    KeyRequest owner = current;
                    startedCall.future().whenComplete((result, error) ->
                            owner.onAttemptCompleted(startedCall, permitReleased, result, error));
                    return;
                }
                current = permitReleased.compareAndSet(false, true)
                        ? current.limiter.releaseAndTakeNext(KeyRequest::isCancelled)
                        : null;
            }
        }

        private PriceCall tryStartCall(AtomicBoolean permitReleased) {
            synchronized (lock) {
                if (cancelled || terminal || session.finished.get() || System.nanoTime() >= session.cutoffNanos) {
                    return null;
                }
                PriceCall startedCall = client.getAsync(priceKey, session.search.id());
                activeCall = startedCall;
                activePermitReleased = permitReleased;
                return startedCall;
            }
        }

        private void onAttemptCompleted(
                PriceCall completedCall,
                AtomicBoolean permitReleased,
                PriceResult result,
                Throwable error
        ) {
            releasePermitOnce(permitReleased);

            synchronized (lock) {
                if (activeCall == completedCall) {
                    activeCall = null;
                    activePermitReleased = null;
                }
                if (cancelled || terminal || session.finished.get()) {
                    return;
                }
            }

            if (error != null || result == null) {
                markTerminal();
                return;
            }

            if (result.ok()) {
                session.okResultsByKey.put(priceKey, result);
                markTerminal();
                return;
            }

            if (result.kind() == PriceResult.Kind.ERR) {
                boolean shouldRetry;
                synchronized (lock) {
                    shouldRetry = !cancelled
                            && !terminal
                            && !session.finished.get()
                            && attemptNumber < maxRetries
                            && (session.cutoffNanos - System.nanoTime()) >= MIN_RETRY_REMAINING_NANOS;
                    if (shouldRetry) {
                        attemptNumber++;
                    }
                }
                if (shouldRetry) {
                    submitAttempt();
                } else {
                    markTerminal();
                }
                return;
            }

            markTerminal();
        }

        /**
         * Cancels any queued or in-flight attempt at the search deadline.
         * If the mock answered right before {@code cancel()}, captures the {@code OK} result so it is not lost.
         */
        void cancelBeforeAnswer() {
            PriceCall callToCancel;
            AtomicBoolean permitToRelease;
            synchronized (lock) {
                cancelled = true;
                callToCancel = activeCall;
                permitToRelease = activePermitReleased;
                activeCall = null;
                activePermitReleased = null;
            }

            if (callToCancel == null) {
                return;
            }

            if (callToCancel.cancel()) {
                // CANCEL was synchronously flushed on this airline's TCP connection; safe to free the slot immediately.
                releasePermitOnce(permitToRelease);
            } else {
                // Reader thread already removed reqId and is completing the future (possibly parsing a large OK line).
                PriceResult racedResult = callToCancel.future().getNow(null);
                if (racedResult == null) {
                    try {
                        racedResult = callToCancel.future().get(RACED_REPLY_WAIT_MS, TimeUnit.MILLISECONDS);
                    } catch (Exception ignored) {
                    }
                }
                if (racedResult != null && racedResult.ok()) {
                    session.okResultsByKey.put(priceKey, racedResult);
                }
            }
        }

        private void releasePermitOnce(AtomicBoolean permitReleased) {
            if (!permitReleased.compareAndSet(false, true)) {
                return;
            }
            KeyRequest nextRequest = limiter.releaseAndTakeNext(KeyRequest::isCancelled);
            if (nextRequest != null) {
                dispatchHoldingPermit(nextRequest);
            }
        }

        private void markTerminal() {
            boolean becameTerminal;
            synchronized (lock) {
                becameTerminal = !terminal;
                terminal = true;
            }
            if (becameTerminal) {
                session.onKeyTerminal();
            }
        }
    }
}
