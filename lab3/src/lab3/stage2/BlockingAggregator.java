package lab3.stage2;

import lab3.Aggregator;
import lab3.AirlineClient;
import lab3.Answer;
import lab3.Kit;
import lab3.PriceKey;
import lab3.PriceResult;
import lab3.Search;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stage 2 blocking aggregator: fixed platform thread pool + blocking {@link AirlineClient#get}.
 *
 * <p>Options ({@code --opt key=value}):
 * <ul>
 *   <li>{@code pool} — number of worker threads (default 200)</li>
 *   <li>{@code margin} — safety margin before the 300 ms deadline in ms (default 20)</li>
 *   <li>{@code retries} — max retry attempts on temporary {@code ERR} (default 3)</li>
 * </ul>
 */
public final class BlockingAggregator implements Aggregator {
    private static final long MIN_RETRY_REMAINING_NANOS = 15_000_000L;

    private final AirlineClient client;
    private final Map<String, Semaphore> airlineSemaphores;
    private final ExecutorService workerPool;
    private final ScheduledExecutorService deadlineScheduler;
    private final long safetyMarginNanos;
    private final int maxRetries;

    public BlockingAggregator(Kit kit) {
        this.client = kit.client();
        int poolSize = kit.intOption("pool", 200);
        int marginMs = kit.intOption("margin", 20);
        this.maxRetries = kit.intOption("retries", 3);
        this.safetyMarginNanos = TimeUnit.MILLISECONDS.toNanos(marginMs);

        Map<String, Semaphore> semaphores = new ConcurrentHashMap<>();
        for (Map.Entry<String, Integer> entry : kit.limits().entrySet()) {
            semaphores.put(entry.getKey(), new Semaphore(entry.getValue(), false));
        }
        this.airlineSemaphores = semaphores;

        AtomicInteger workerCounter = new AtomicInteger(1);
        this.workerPool = Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable, "blocking-agg-worker-" + workerCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });

        this.deadlineScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "blocking-agg-deadline");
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
        workerPool.shutdownNow();
    }

    /** Tracks one in-flight search across all its per-key blocking tasks and its deadline timer. */
    private final class SearchSession {
        final Search search;
        final List<PriceKey> uniqueKeys;
        final long cutoffNanos;
        final CompletableFuture<Answer> answerFuture = new CompletableFuture<>();
        final ConcurrentHashMap<PriceKey, PriceResult> okResultsByKey = new ConcurrentHashMap<>();
        final KeyTask[] tasks;
        final AtomicInteger unfinishedTasks;
        final AtomicInteger activeNetworkCalls = new AtomicInteger(0);
        final AtomicBoolean stopping = new AtomicBoolean(false);
        final AtomicBoolean answerCompleted = new AtomicBoolean(false);
        volatile ScheduledFuture<?> deadlineTask;

        SearchSession(Search search, List<PriceKey> uniqueKeys, long cutoffNanos) {
            this.search = search;
            this.uniqueKeys = uniqueKeys;
            this.cutoffNanos = cutoffNanos;
            this.tasks = new KeyTask[uniqueKeys.size()];
            this.unfinishedTasks = new AtomicInteger(uniqueKeys.size());
        }

        void start() {
            long delayNanos = cutoffNanos - System.nanoTime();
            if (delayNanos <= 0L) {
                completeAnswerOnce();
                return;
            }

            for (int index = 0; index < uniqueKeys.size(); index++) {
                tasks[index] = new KeyTask(this, uniqueKeys.get(index));
            }

            deadlineTask = deadlineScheduler.schedule(this::onDeadlineReached, delayNanos, TimeUnit.NANOSECONDS);

            for (KeyTask task : tasks) {
                if (stopping.get()) {
                    if (task.skipBeforeExecution()) {
                        onTaskFinished();
                    }
                    continue;
                }
                workerPool.execute(task);
            }
        }

        void onDeadlineReached() {
            if (!stopping.compareAndSet(false, true)) {
                return;
            }
            for (KeyTask task : tasks) {
                if (task != null) {
                    task.cancelOrInterruptSemaphoreWait();
                }
            }
            if (activeNetworkCalls.get() == 0) {
                completeAnswerOnce();
            }
        }

        void onNetworkCallExited() {
            if (activeNetworkCalls.decrementAndGet() == 0 && stopping.get()) {
                completeAnswerOnce();
            }
        }

        void onTaskFinished() {
            if (unfinishedTasks.decrementAndGet() == 0) {
                ScheduledFuture<?> timer = deadlineTask;
                if (timer != null) {
                    timer.cancel(false);
                }
                completeAnswerOnce();
            }
        }

        void completeAnswerOnce() {
            if (!answerCompleted.compareAndSet(false, true)) {
                return;
            }
            ScheduledFuture<?> timer = deadlineTask;
            if (timer != null) {
                timer.cancel(false);
            }
            answerFuture.complete(SearchAnswerBuilder.buildAnswer(search, okResultsByKey));
        }
    }

    /** Blocking task fetching live prices for one unique {@link PriceKey} of a search. */
    private final class KeyTask implements Runnable {
        final SearchSession session;
        final PriceKey priceKey;
        final Object stateLock = new Object();
        Thread waitingOnSemaphoreThread;
        boolean cancelled;
        boolean completed;

        KeyTask(SearchSession session, PriceKey priceKey) {
            this.session = session;
            this.priceKey = priceKey;
        }

        boolean skipBeforeExecution() {
            synchronized (stateLock) {
                if (completed) {
                    return false;
                }
                cancelled = true;
                completed = true;
                return true;
            }
        }

        void cancelOrInterruptSemaphoreWait() {
            synchronized (stateLock) {
                cancelled = true;
                // Only interrupt if blocked on Semaphore.tryAcquire; in-flight client.get() already
                // enforces cutoffNanos via TimeoutException, which preserves already-arrived OK replies.
                if (waitingOnSemaphoreThread != null) {
                    waitingOnSemaphoreThread.interrupt();
                }
            }
        }

        @Override
        public void run() {
            synchronized (stateLock) {
                if (cancelled || session.stopping.get()) {
                    completed = true;
                    session.onTaskFinished();
                    return;
                }
            }

            Semaphore airlineSemaphore = airlineSemaphores.get(priceKey.airline());
            try {
                for (int attempt = 0; attempt <= maxRetries; attempt++) {
                    if (isCancelledOrExpired()) {
                        break;
                    }
                    long remainingBeforeAcquire = session.cutoffNanos - System.nanoTime();
                    if (remainingBeforeAcquire <= 0L) {
                        break;
                    }

                    boolean acquired = acquirePermitInterruptibly(airlineSemaphore, remainingBeforeAcquire);
                    if (!acquired) {
                        break;
                    }

                    boolean enteredCall = false;
                    try {
                        if (isCancelledOrExpired()) {
                            break;
                        }
                        long remainingForCall = session.cutoffNanos - System.nanoTime();
                        if (remainingForCall <= 0L) {
                            break;
                        }

                        session.activeNetworkCalls.incrementAndGet();
                        enteredCall = true;
                        if (isCancelledOrExpired()) {
                            break;
                        }

                        PriceResult result = client.get(priceKey, session.search.id(), Duration.ofNanos(remainingForCall));
                        if (result.ok()) {
                            session.okResultsByKey.put(priceKey, result);
                            break;
                        }
                        if (result.kind() == PriceResult.Kind.TIMEOUT) {
                            break;
                        }
                        if (session.cutoffNanos - System.nanoTime() < MIN_RETRY_REMAINING_NANOS) {
                            break;
                        }
                    } finally {
                        airlineSemaphore.release();
                        if (enteredCall) {
                            session.onNetworkCallExited();
                        }
                    }
                }
            } catch (InterruptedException interrupted) {
                // Expected when the search deadline interrupts a Semaphore.tryAcquire wait.
            } finally {
                synchronized (stateLock) {
                    waitingOnSemaphoreThread = null;
                    completed = true;
                    Thread.interrupted();
                }
                session.onTaskFinished();
            }
        }

        private boolean acquirePermitInterruptibly(Semaphore semaphore, long timeoutNanos) throws InterruptedException {
            synchronized (stateLock) {
                if (cancelled || session.stopping.get()) {
                    return false;
                }
                waitingOnSemaphoreThread = Thread.currentThread();
            }
            try {
                return semaphore.tryAcquire(timeoutNanos, TimeUnit.NANOSECONDS);
            } finally {
                synchronized (stateLock) {
                    waitingOnSemaphoreThread = null;
                    Thread.interrupted();
                }
            }
        }

        private boolean isCancelledOrExpired() {
            return cancelled || session.stopping.get() || Thread.currentThread().isInterrupted();
        }
    }
}
