package lab3.stage1;

import lab3.Schedule;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * CLI entry point for Lab 3 Stage 1 (CPU-bound route search).
 *
 * <p>Usage:
 * <pre>
 *   # Run all 20 queries in Stage1Check format:
 *   .\stage1.ps1 --mode seq|static|pool|forkjoin [--threads 12] [--threshold 4096]
 *                [--warmup 0] [--runs 1] [--out output.txt] [--thread-stats]
 *
 *   # Run full Lab 3 Stage 1 benchmark suite (scaling, threshold sweep, per-thread balance):
 *   .\stage1.ps1 --bench [--warmup 2] [--runs 7] [--threshold 4096] [--csv-dir results/stage1]
 * </pre>
 */
public final class Stage1Main {

    record Query(String id, String depCode, String arrCode, int depDay, int depAirport, int arrAirport) {}

    public static void main(String[] argv) throws Exception {
        Map<String, String> opts = new HashMap<>();
        Set<String> flags = new HashSet<>();
        for (int argIdx = 0; argIdx < argv.length; argIdx++) {
            String arg = argv[argIdx];
            switch (arg) {
                case "--bench", "--thread-stats", "--help", "-h" -> flags.add(arg);
                default -> {
                    if (!arg.startsWith("--") || argIdx + 1 >= argv.length) {
                        System.err.println("Bad argument: " + arg);
                        printUsage();
                        System.exit(2);
                    }
                    opts.put(arg, argv[++argIdx]);
                }
            }
        }
        if (flags.contains("--help") || flags.contains("-h")) {
            printUsage();
            return;
        }

        Path dataDir = Path.of(opts.getOrDefault("--data", "data"));
        long startLoadNanos = System.nanoTime();
        Schedule schedule = Schedule.open(dataDir.resolve("schedule.bin"));
        FlightIndex flightIdx = FlightIndex.build(schedule);
        double indexMs = (System.nanoTime() - startLoadNanos) / 1_000_000.0;
        List<Query> queries = loadQueries(dataDir.resolve("queries.txt"), flightIdx);
        System.err.printf(Locale.ROOT,
                "Loaded %d flights (%d airports) and built index in %.1f ms (P=%d logical CPUs)%n",
                flightIdx.flightsCount, flightIdx.airportsCount, indexMs, Runtime.getRuntime().availableProcessors());

        if (flags.contains("--bench")) {
            runBenchmark(flightIdx, queries, opts);
        } else {
            runQueries(flightIdx, queries, opts, flags.contains("--thread-stats"));
        }
    }

    private static void runQueries(
            FlightIndex flightIdx,
            List<Query> queries,
            Map<String, String> opts,
            boolean collectThreadStats
    ) throws IOException {
        String mode = opts.getOrDefault("--mode", "seq");
        int logicalCpus = Runtime.getRuntime().availableProcessors();
        int threads = Integer.parseInt(opts.getOrDefault("--threads", String.valueOf(logicalCpus)));
        int threshold = Integer.parseInt(opts.getOrDefault("--threshold", "4096"));
        int warmupRuns = Integer.parseInt(opts.getOrDefault("--warmup", "0"));
        int measuredRuns = Integer.parseInt(opts.getOrDefault("--runs", "1"));
        String onlyQuery = opts.get("--query");
        String outPath = opts.get("--out");

        StringBuilder output = new StringBuilder();
        try (RouteSolver solver = createSolver(mode, flightIdx, threads, threshold)) {
            for (Query query : queries) {
                if (onlyQuery != null && !onlyQuery.equalsIgnoreCase(query.id)) continue;

                for (int w = 0; w < warmupRuns; w++) {
                    solver.solve(query.depAirport, query.arrAirport, query.depDay, false);
                }

                long[] runTimesNanos = new long[measuredRuns];
                QueryResult lastResult = null;
                for (int runIdx = 0; runIdx < measuredRuns; runIdx++) {
                    boolean collectNow = collectThreadStats && (runIdx == measuredRuns - 1);
                    lastResult = solver.solve(query.depAirport, query.arrAirport, query.depDay, collectNow);
                    runTimesNanos[runIdx] = lastResult.elapsedNanos();
                }
                Arrays.sort(runTimesNanos);
                long medianNanos = runTimesNanos[runTimesNanos.length / 2];
                long medianMs = Math.round(medianNanos / 1_000_000.0);

                output.append(String.format(Locale.ROOT, "%s %s %s %d count=%d ms=%d%n",
                        query.id, query.depCode, query.arrCode, query.depDay, lastResult.count(), medianMs));
                for (int idx = 0; idx < lastResult.top().size(); idx++) {
                    output.append(lastResult.top().formatLine(idx)).append('\n');
                }

                if (collectThreadStats) {
                    System.err.printf(Locale.ROOT,
                            "--- Thread stats for %s (%s, threads=%d, threshold=%d, median=%.2f ms) ---%n",
                            query.id, mode, threads, threshold, medianNanos / 1_000_000.0);
                    for (QueryResult.ThreadStat stat : lastResult.threadStats()) {
                        System.err.printf(Locale.ROOT,
                                "  %-12s work=%8.2f ms  routes=%11d  leg2=%9d  tasks=%6d%n",
                                stat.threadName(), stat.workNanos() / 1_000_000.0,
                                stat.routesCounted(), stat.leg2Processed(), stat.tasksExecuted());
                    }
                }
            }
        }

        if (outPath != null) {
            Path outputFile = Path.of(outPath);
            if (outputFile.getParent() != null) Files.createDirectories(outputFile.getParent());
            Files.writeString(outputFile, output.toString(), StandardCharsets.UTF_8);
            System.err.println("Wrote Stage 1 output to " + outputFile.toAbsolutePath());
        } else {
            System.out.print(output);
        }
    }

    private static void runBenchmark(FlightIndex flightIdx, List<Query> allQueries, Map<String, String> opts)
            throws IOException {
        int logicalCpus = Runtime.getRuntime().availableProcessors();
        int warmupRuns = Integer.parseInt(opts.getOrDefault("--warmup", "2"));
        int measuredRuns = Integer.parseInt(opts.getOrDefault("--runs", "7"));
        int defaultThreshold = Integer.parseInt(opts.getOrDefault("--threshold", "4096"));
        Path csvDir = Path.of(opts.getOrDefault("--csv-dir", "results/stage1"));
        Files.createDirectories(csvDir);

        // Selected queries: Q1, Q2, Q6 (heavy) and Q11 (light) by default
        String queryListArg = opts.getOrDefault("--queries", "Q1,Q2,Q6,Q11");
        List<Query> benchQueries = new ArrayList<>();
        Map<String, Query> queriesById = new LinkedHashMap<>();
        for (Query query : allQueries) queriesById.put(query.id, query);
        for (String queryId : queryListArg.split(",")) {
            Query query = queriesById.get(queryId.trim().toUpperCase(Locale.ROOT));
            if (query == null) throw new IllegalArgumentException("Unknown query: " + queryId);
            benchQueries.add(query);
        }

        // Thread counts: all powers of 2 < P, then P, then 2*P
        List<Integer> threadCounts = new ArrayList<>();
        for (int threads = 1; threads < logicalCpus; threads *= 2) threadCounts.add(threads);
        threadCounts.add(logicalCpus);
        threadCounts.add(2 * logicalCpus);

        System.out.printf(Locale.ROOT,
                "Benchmarking queries=%s, P=%d, threads=%s, threshold=%d, warmup=%d, runs=%d%n%n",
                queryListArg, logicalCpus, threadCounts, defaultThreshold, warmupRuns, measuredRuns);

        // Clean up temporary arrays left by FlightIndex construction before timing
        System.gc();
        try { Thread.sleep(150); } catch (InterruptedException ignored) {}

        // Global JIT warmup so C2 compiles the hot kernel before any timed measurement (including seq)
        Query warmupQuery = benchQueries.get(0);
        try (RouteSolver warmSeq = new SequentialSolver(flightIdx);
             RouteSolver warmPool = new PoolSolver(flightIdx, Math.min(4, logicalCpus), defaultThreshold);
             RouteSolver warmFj = new ForkJoinSolver(flightIdx, Math.min(4, logicalCpus), defaultThreshold)) {
            for (int i = 0; i < 8; i++) {
                warmSeq.solve(warmupQuery.depAirport, warmupQuery.arrAirport, warmupQuery.depDay, false);
                warmPool.solve(warmupQuery.depAirport, warmupQuery.arrAirport, warmupQuery.depDay, false);
                warmFj.solve(warmupQuery.depAirport, warmupQuery.arrAirport, warmupQuery.depDay, false);
            }
        }

        // 1. Sequential baseline
        Map<String, Double> seqMedianMs = new LinkedHashMap<>();
        Map<String, Long> refCounts = new LinkedHashMap<>();
        try (RouteSolver seqSolver = new SequentialSolver(flightIdx)) {
            System.out.println("=== 1. Sequential baseline ===");
            for (Query query : benchQueries) {
                Measure measurement = measure(seqSolver, query, warmupRuns, measuredRuns);
                seqMedianMs.put(query.id, measurement.medianMs);
                refCounts.put(query.id, measurement.result.count());
                WorkPlan workPlan = WorkPlan.build(
                        flightIdx,
                        query.depAirport,
                        query.arrAirport,
                        query.depDay,
                        new TopK(),
                        new AtomicInteger(Integer.MAX_VALUE)
                );
                System.out.printf(Locale.ROOT,
                        "  %-3s (%s->%s d=%d): count=%10d  leg1=%4d  leg2=%9d  seq_median=%7.2f ms%n",
                        query.id, query.depCode, query.arrCode, query.depDay,
                        measurement.result.count(), workPlan.itemsCount, workPlan.totalLeg2, measurement.medianMs);
            }
        }

        // 2. Scaling vs thread count
        System.out.println("\n=== 2. Scaling vs threads ===");
        List<String> modes = List.of("static", "pool", "forkjoin");
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(csvDir.resolve("scaling.csv"), StandardCharsets.UTF_8))) {
            csv.println("query,mode,threads,threshold,median_ms,seq_ms,speedup");
            for (Query query : benchQueries) {
                double baselineMs = seqMedianMs.get(query.id);
                System.out.printf(Locale.ROOT, "%nQuery %s (seq = %.2f ms):%n", query.id, baselineMs);
                System.out.printf("  %-10s %7s %10s %10s%n", "mode", "threads", "median_ms", "speedup");
                for (String mode : modes) {
                    for (int threads : threadCounts) {
                        try (RouteSolver solver = createSolver(mode, flightIdx, threads, defaultThreshold)) {
                            Measure measurement = measure(solver, query, warmupRuns, measuredRuns);
                            if (measurement.result.count() != refCounts.get(query.id)) {
                                throw new AssertionError("Count mismatch for " + mode + " on " + query.id);
                            }
                            double speedup = baselineMs / measurement.medianMs;
                            System.out.printf(Locale.ROOT, "  %-10s %7d %10.2f %9.2fx%n",
                                    mode, threads, measurement.medianMs, speedup);
                            csv.printf(Locale.ROOT, "%s,%s,%d,%d,%.3f,%.3f,%.3f%n",
                                    query.id, mode, threads, defaultThreshold, measurement.medianMs, baselineMs, speedup);
                        }
                    }
                }
            }
        }

        // 3. Threshold sweep on heavy queries (Q1 and Q6) at P threads
        System.out.printf(Locale.ROOT, "%n=== 3. Threshold sweep at P=%d threads ===%n", logicalCpus);
        int[] thresholds = {16, 64, 256, 1024, 4096, 16384, 65536, 262144, 1048576};
        List<Query> heavyQueries = new ArrayList<>();
        if (queriesById.containsKey("Q1")) heavyQueries.add(queriesById.get("Q1"));
        if (queriesById.containsKey("Q6")) heavyQueries.add(queriesById.get("Q6"));
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(csvDir.resolve("threshold.csv"), StandardCharsets.UTF_8))) {
            csv.println("query,mode,threads,threshold,median_ms,speedup");
            for (Query query : heavyQueries) {
                double baselineMs = seqMedianMs.getOrDefault(query.id, 1.0);
                System.out.printf(Locale.ROOT, "%nQuery %s (P=%d):%n", query.id, logicalCpus);
                System.out.printf("  %-10s %10s %10s %10s%n", "mode", "threshold", "median_ms", "speedup");
                for (String mode : List.of("forkjoin", "pool")) {
                    for (int threshold : thresholds) {
                        try (RouteSolver solver = createSolver(mode, flightIdx, logicalCpus, threshold)) {
                            Measure measurement = measure(solver, query, warmupRuns, measuredRuns);
                            double speedup = baselineMs / measurement.medianMs;
                            System.out.printf(Locale.ROOT, "  %-10s %10d %10.2f %9.2fx%n",
                                    mode, threshold, measurement.medianMs, speedup);
                            csv.printf(Locale.ROOT, "%s,%s,%d,%d,%.3f,%.3f%n",
                                    query.id, mode, logicalCpus, threshold, measurement.medianMs, speedup);
                        }
                    }
                }
            }
        }

        // 4. Per-thread work distribution on heavy queries at P threads
        System.out.printf(Locale.ROOT, "%n=== 4. Per-thread work distribution at P=%d threads ===%n", logicalCpus);
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(csvDir.resolve("threads.csv"), StandardCharsets.UTF_8))) {
            csv.println("query,mode,thread,work_ms,routes_counted,leg2_processed,tasks_executed");
            for (Query query : heavyQueries) {
                for (String mode : List.of("static", "pool", "forkjoin")) {
                    try (RouteSolver solver = createSolver(mode, flightIdx, logicalCpus, defaultThreshold)) {
                        for (int w = 0; w < warmupRuns; w++) {
                            solver.solve(query.depAirport, query.arrAirport, query.depDay, false);
                        }
                        QueryResult result = solver.solve(query.depAirport, query.arrAirport, query.depDay, true);
                        System.out.printf(Locale.ROOT, "%n%s — %s (total %.2f ms):%n",
                                query.id, mode, result.elapsedMsExact());
                        for (QueryResult.ThreadStat stat : result.threadStats()) {
                            double workMs = stat.workNanos() / 1_000_000.0;
                            System.out.printf(Locale.ROOT,
                                    "  %-10s work=%7.2f ms  routes=%11d  leg2=%9d  tasks=%6d%n",
                                    stat.threadName(), workMs, stat.routesCounted(),
                                    stat.leg2Processed(), stat.tasksExecuted());
                            csv.printf(Locale.ROOT, "%s,%s,%s,%.3f,%d,%d,%d%n",
                                    query.id, mode, stat.threadName(), workMs,
                                    stat.routesCounted(), stat.leg2Processed(), stat.tasksExecuted());
                        }
                    }
                }
            }
        }

        System.out.println("\nSaved CSV files to " + csvDir.toAbsolutePath());
    }

    private record Measure(double medianMs, QueryResult result) {}

    private static Measure measure(RouteSolver solver, Query query, int warmupRuns, int measuredRuns) {
        for (int w = 0; w < warmupRuns; w++) {
            solver.solve(query.depAirport, query.arrAirport, query.depDay, false);
        }
        long[] runTimesNanos = new long[measuredRuns];
        QueryResult lastResult = null;
        for (int runIdx = 0; runIdx < measuredRuns; runIdx++) {
            lastResult = solver.solve(query.depAirport, query.arrAirport, query.depDay, false);
            runTimesNanos[runIdx] = lastResult.elapsedNanos();
        }
        Arrays.sort(runTimesNanos);
        return new Measure(runTimesNanos[runTimesNanos.length / 2] / 1_000_000.0, lastResult);
    }

    private static RouteSolver createSolver(String mode, FlightIndex flightIdx, int threads, int threshold) {
        return switch (mode.toLowerCase(Locale.ROOT)) {
            case "seq" -> new SequentialSolver(flightIdx);
            case "static" -> new StaticThreadSolver(flightIdx, threads);
            case "pool" -> new PoolSolver(flightIdx, threads, threshold);
            case "forkjoin", "fj" -> new ForkJoinSolver(flightIdx, threads, threshold);
            default -> throw new IllegalArgumentException("Unknown mode: " + mode + " (use seq|static|pool|forkjoin)");
        };
    }

    private static List<Query> loadQueries(Path file, FlightIndex flightIdx) throws IOException {
        List<Query> queries = new ArrayList<>();
        int queryNum = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\\s+");
            queryNum++;
            int depAirport = flightIdx.airport(parts[0]);
            int arrAirport = flightIdx.airport(parts[1]);
            if (depAirport < 0 || arrAirport < 0) {
                throw new IllegalArgumentException("Unknown airport in query: " + line);
            }
            queries.add(new Query("Q" + queryNum, parts[0], parts[1], Integer.parseInt(parts[2]), depAirport, arrAirport));
        }
        return queries;
    }

    private static void printUsage() {
        System.err.println("""
                Usage:
                  .\\stage1.ps1 --mode seq|static|pool|forkjoin [--threads N] [--threshold K]
                               [--warmup W] [--runs R] [--query Q1] [--out file.txt] [--thread-stats]
                  .\\stage1.ps1 --bench [--queries Q1,Q2,Q6,Q11] [--warmup 2] [--runs 7]
                               [--threshold 4096] [--csv-dir results/stage1]""");
    }
}
