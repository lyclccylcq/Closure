package app.resetwatch;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import static app.resetwatch.ResetFeed.*;

/** A small rolling window, separate from the durable receipt log. */
final class TiboDigest {
    static final Duration WINDOW = Duration.ofDays(7);
    private static final int PER_TOPIC = 4;
    static final int CAPACITY = Topic.values().length * PER_TOPIC;
    private TiboDigest() { }

    static List<Notice> recent(List<Notice> previous, List<Notice> fetched, Instant now) {
        // Posts can rotate out of the short feed between polls. Only the current forecast can supply a preview.
        var byPost = new LinkedHashMap<String, Notice>();
        for (var old : previous) if (old.kind().post()) byPost.put(old.postId(), old);
        for (var item : fetched) {
            if (item.at().isAfter(now.plusSeconds(300))) continue;
            if (item.kind() == Kind.PREVIEW && item.resetAt() != null && !item.pendingAt(now)) continue;
            byPost.put(item.postId(), item);
        }
        var sorted = byPost.values().stream()
                .filter(n -> n.pendingAt(now) || !n.at().isBefore(now.minus(WINDOW)))
                .sorted(Comparator.comparing((Notice n) -> n.pendingAt(now)).thenComparing(Notice::at).reversed())
                .toList();
        var counts = new EnumMap<Topic, Integer>(Topic.class);
        var result = new ArrayList<Notice>();
        int usage = 0;
        for (var item : sorted) {
            // Leave room for resets even on days with many replies about plan limits.
            if (item.kind() == Kind.USAGE && ++usage > 2) continue;
            if (counts.merge(item.kind().topic(), 1, Integer::sum) <= PER_TOPIC) result.add(item);
        }
        return List.copyOf(result);
    }
}
