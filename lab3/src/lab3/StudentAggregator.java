package lab3;

import lab3.stage2.AsyncAggregator;
import lab3.stage2.BlockingAggregator;

import java.util.concurrent.CompletableFuture;

/**
 * Default Stage 2 entry point delegating to {@link AsyncAggregator} (or {@link BlockingAggregator}
 * when {@code --opt mode=blocking} is passed).
 *
 * <p>Run specific implementations directly with:
 * <pre>
 *   .\run.ps1 --impl lab3.stage2.BlockingAggregator --rate 50 --opt pool=200
 *   .\run.ps1 --impl lab3.stage2.AsyncAggregator --rate 50
 * </pre>
 */
public class StudentAggregator implements Aggregator {
    private final Aggregator delegate;

    public StudentAggregator(Kit kit) {
        String mode = kit.options().getOrDefault("mode", "async");
        this.delegate = "blocking".equalsIgnoreCase(mode)
                ? new BlockingAggregator(kit)
                : new AsyncAggregator(kit);
    }

    @Override
    public CompletableFuture<Answer> search(Search search) {
        return delegate.search(search);
    }

    @Override
    public void close() throws Exception {
        delegate.close();
    }
}
