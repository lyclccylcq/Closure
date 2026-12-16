package app.resetwatch;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import static app.resetwatch.ResetFeed.*;

/** The server can withdraw a preview. Only current structured records enter a refreshed digest. */
final class TiboDigest {
    static final int CAPACITY = 12; // Maximum stored by the former three-topic cache.
    private TiboDigest() { }

    static List<Notice> recent(List<Notice> records, Instant now) {
        var byPost = new LinkedHashMap<String, Notice>();
        for (Notice item : records) {
            if (item.at().isAfter(now.plusSeconds(300))) continue;
            if (item.resetAt() != null && !item.pendingAt(now)) continue;
            if (!item.pendingAt(now) && item.at().isBefore(now.minus(Duration.ofDays(7)))) continue;
            byPost.put(item.postId(), item);
        }
        return byPost.values().stream()
                .sorted(Comparator.comparing((Notice n) -> n.pendingAt(now)).thenComparing(Notice::at).reversed())
                .limit(4).toList();
    }
}
