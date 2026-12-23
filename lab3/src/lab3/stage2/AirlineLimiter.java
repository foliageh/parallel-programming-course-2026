package lab3.stage2;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Predicate;

/**
 * Non-blocking per-airline concurrency limiter backed by a FIFO wait queue.
 *
 * <p>Guarantees that at most {@code maxInFlight} permits are held concurrently without blocking
 * any thread. Cancelled waiters are skipped lazily on handoff.
 *
 * <p><b>Locking contract:</b> this monitor is only held for O(1) counter/queue updates and never
 * invokes external callbacks or acquires caller locks, so deadlocks with caller state are impossible.
 */
final class AirlineLimiter<T> {
    private final int maxInFlight;
    private int inFlightCount;
    private final Deque<T> waitQueue = new ArrayDeque<>();

    AirlineLimiter(int maxInFlight) {
        if (maxInFlight < 1) {
            throw new IllegalArgumentException("maxInFlight must be >= 1, got " + maxInFlight);
        }
        this.maxInFlight = maxInFlight;
    }

    /**
     * Acquires a permit immediately if capacity is available; otherwise appends {@code waiter} to the queue.
     *
     * @return {@code true} if a permit was acquired immediately and caller must dispatch the request
     */
    boolean acquireOrEnqueue(T waiter) {
        synchronized (this) {
            if (inFlightCount < maxInFlight) {
                inFlightCount++;
                return true;
            }
            waitQueue.addLast(waiter);
            return false;
        }
    }

    /**
     * Releases one held permit and transfers it directly to the first queued waiter that is still active.
     *
     * @param isCancelled predicate checked to skip waiters whose search has already timed out or finished
     * @return the next active waiter that inherited the permit, or {@code null} if the slot was returned to idle
     */
    T releaseAndTakeNext(Predicate<T> isCancelled) {
        synchronized (this) {
            while (!waitQueue.isEmpty()) {
                T nextWaiter = waitQueue.pollFirst();
                if (!isCancelled.test(nextWaiter)) {
                    // Hand off the permit directly without changing inFlightCount.
                    return nextWaiter;
                }
            }
            inFlightCount--;
            return null;
        }
    }
}
