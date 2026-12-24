import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class StudentWorker {
    private static final int EXPECTED_CSV_FIELD_COUNT = 4;
    private static final int READ_BATCH_LIMIT = 256;
    private static final long INITIAL_WAIT_MILLIS = 5L;
    private static final long MAX_WAIT_MILLIS = 20L;
    private static final int COMBINER_MIN_LEVEL = 2;
    private static final int DEDUPLICATION_MIN_LEVEL = 4;

    private enum OrderStatus {
        PAID,
        PENDING,
        CANCELLED;

        static OrderStatus parseOrNull(String rawStatus) {
            return switch (rawStatus) {
                case "PAID" -> PAID;
                case "PENDING" -> PENDING;
                case "CANCELLED" -> CANCELLED;
                default -> null;
            };
        }
    }

    private record ParsedOrder(String orderId, String category, long amount, OrderStatus status) {
    }

    private StudentWorker() {
    }

    static int partition(String category, int partitions) {
        if (partitions <= 0) {
            throw new IllegalArgumentException("Partition count must be positive: " + partitions);
        }
        return Math.floorMod(category.hashCode(), partitions);
    }

    static void map(Broker.Chunk chunk, int partitions, int level, Broker broker) throws Exception {
        if (level >= COMBINER_MIN_LEVEL) {
            mapWithCombiner(chunk, partitions, broker);
        } else {
            mapDirect(chunk, partitions, broker);
        }
        broker.ack(chunk.tag());
    }

    static void reduce(int partition, int level, Broker broker) throws Exception {
        boolean deduplicateByKey = level >= DEDUPLICATION_MIN_LEVEL;
        Map<String, Long> totalsByCategory = new HashMap<>();
        Set<String> seenKeys = deduplicateByKey ? new HashSet<>() : null;

        int nextOffset = broker.offset(partition);
        int committedOffset = nextOffset;
        long currentWaitMillis = INITIAL_WAIT_MILLIS;
        while (true) {
            Broker.Batch batch = broker.read(partition, nextOffset, READ_BATCH_LIMIT);
            if (batch.state() == Broker.State.EOF) {
                if (nextOffset > committedOffset) {
                    broker.commit(partition, nextOffset);
                }
                break;
            }
            if (batch.state() == Broker.State.WAIT) {
                if (nextOffset > committedOffset) {
                    broker.commit(partition, nextOffset);
                    committedOffset = nextOffset;
                }
                Thread.sleep(currentWaitMillis);
                currentWaitMillis = Math.min(currentWaitMillis * 2, MAX_WAIT_MILLIS);
                continue;
            }
            currentWaitMillis = INITIAL_WAIT_MILLIS;
            for (Broker.Record record : batch.records()) {
                if (!deduplicateByKey || seenKeys.add(record.key())) {
                    totalsByCategory.merge(record.category(), record.value(), Long::sum);
                }
                nextOffset = record.offset() + 1;
            }
            if (nextOffset - committedOffset >= READ_BATCH_LIMIT) {
                broker.commit(partition, nextOffset);
                committedOffset = nextOffset;
            }
            if (batch.records().size() < READ_BATCH_LIMIT) {
                Thread.sleep(INITIAL_WAIT_MILLIS);
            }
        }

        for (Map.Entry<String, Long> categoryEntry : totalsByCategory.entrySet()) {
            broker.result(partition, categoryEntry.getKey(), categoryEntry.getValue());
        }
    }

    private static void mapDirect(Broker.Chunk chunk, int partitions, Broker broker) throws Exception {
        for (String rawRow : chunk.rows()) {
            ParsedOrder order = parseOrderRow(rawRow);
            if (order == null) {
                broker.dlq(rawRow);
                continue;
            }
            if (order.status() != OrderStatus.PAID) {
                continue;
            }
            int partitionIndex = partition(order.category(), partitions);
            broker.append(partitionIndex, order.orderId(), order.category(), order.amount());
        }
    }

    private static void mapWithCombiner(Broker.Chunk chunk, int partitions, Broker broker) throws Exception {
        Map<String, Long> localTotalsByCategory = new LinkedHashMap<>();
        for (String rawRow : chunk.rows()) {
            ParsedOrder order = parseOrderRow(rawRow);
            if (order == null) {
                broker.dlq(rawRow);
                continue;
            }
            if (order.status() != OrderStatus.PAID) {
                continue;
            }
            localTotalsByCategory.merge(order.category(), order.amount(), Long::sum);
        }

        for (Map.Entry<String, Long> categoryEntry : localTotalsByCategory.entrySet()) {
            String category = categoryEntry.getKey();
            long categoryTotal = categoryEntry.getValue();
            int partitionIndex = partition(category, partitions);
            String contributionKey = chunk.id() + ":" + category;
            broker.append(partitionIndex, contributionKey, category, categoryTotal);
        }
    }

    private static ParsedOrder parseOrderRow(String rawRow) {
        String[] fields = rawRow.split(",", -1);
        if (fields.length != EXPECTED_CSV_FIELD_COUNT) {
            return null;
        }
        String orderId = fields[0];
        String category = fields[1];
        String amountText = fields[2];
        String statusText = fields[3];

        if (!isValidToken(orderId) || !isValidToken(category)) {
            return null;
        }
        Long amount = parseNonNegativeAmount(amountText);
        if (amount == null) {
            return null;
        }
        OrderStatus status = OrderStatus.parseOrNull(statusText);
        if (status == null) {
            return null;
        }
        return new ParsedOrder(orderId, category, amount, status);
    }

    private static boolean isValidToken(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char currentChar = value.charAt(index);
            if (Character.isWhitespace(currentChar)
                    || currentChar == ','
                    || currentChar == ';'
                    || currentChar == '|') {
                return false;
            }
        }
        return true;
    }

    private static Long parseNonNegativeAmount(String amountText) {
        if (amountText.isEmpty()) {
            return null;
        }
        for (int index = 0; index < amountText.length(); index++) {
            char currentChar = amountText.charAt(index);
            if (currentChar < '0' || currentChar > '9') {
                return null;
            }
        }
        try {
            return Long.parseLong(amountText);
        } catch (NumberFormatException overflow) {
            return null;
        }
    }
}
