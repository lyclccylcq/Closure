package app.resetwatch;

import app.util.JsonReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** Keyless, read-only relay of public Tibo announcements, never personal quota data. */
public final class ResetFeed implements AutoCloseable {
    public static final URI SOURCE = URI.create("https://codex-reset.com/");
    private HttpClient http;
    private final java.util.function.Supplier<HttpClient> clients;
    private final URI endpoint, forecastEndpoint;
    private final Clock clock;
    private volatile CompletableFuture<?> pending;

    public enum Kind {
        RESET("重置公告", "博士，Tibo 发了新的 Codex 额度重置公告。补给有消息了，记得去看看自己的额度。"),
        PREVIEW("重置预告", "博士，Tibo 预告了 Codex 额度重置，还没确认落地。我继续盯着，有消息再叫你。"),
        BANKED_ANNOUNCED("可储存重置次数 · 已公告", "博士，Tibo 公告了新的可储存重置次数。这份补给要手动使用，先别当成额度已经恢复啦。"),
        BANKED_ARRIVING("可储存重置次数 · 发放中", "博士，Tibo 说可储存的重置次数正在发放。我把消息记下了，到账还得看你自己的账户。"),
        BANKED_AVAILABLE("可储存重置次数 · 已上线", "博士，Tibo 说可储存的重置次数已经上线。去看看自己的账户有没有这份补给吧。");
        public final String label, speech;
        Kind(String label, String speech) { this.label = label; this.speech = speech; }
    }
    /** Only a clock time explicitly given in a post warrants minute-level speech. */
    public enum Timing { STANDARD, POST_BY, POST_AT }
    public record Notice(String id, Kind kind, Instant at, String summary, URI url, Instant resetAt, Timing timing) {
        public Notice(String id, Kind kind, Instant at, String summary, URI url) { this(id, kind, at, summary, url, null); }
        public Notice(String id, Kind kind, Instant at, String summary, URI url, Instant resetAt) {
            this(id, kind, at, summary, url, resetAt, Timing.STANDARD);
        }
        public Notice {
            Objects.requireNonNull(kind); Objects.requireNonNull(at); Objects.requireNonNull(summary); Objects.requireNonNull(timing);
            if (id == null || !id.matches("[A-Za-z0-9._:-]{1,100}") || !validPost(url) || summary.length() > 500
                    || timing != Timing.STANDARD && resetAt == null
                    || resetAt != null && (kind != Kind.PREVIEW || !resetAt.isAfter(at) || resetAt.isAfter(at.plus(Duration.ofDays(31)))))
                throw new IllegalArgumentException("无效的重置消息。");
        }
        public String postId() { return url.getRawPath().substring("/thsottiaux/status/".length()); }
        public String key() { return id + ":" + kind; }
        public boolean pendingAt(Instant now) { return kind == Kind.PREVIEW && resetAt != null && now.isBefore(resetAt); }
    }
    public record Snapshot(Instant fetchedAt, List<Notice> notices, String warning, Duration retryAfter) {
        public Snapshot(Instant fetchedAt, List<Notice> notices) { this(fetchedAt, notices, "", null); }
        Snapshot withoutPreview(String extra, Duration retry) {
            return new Snapshot(fetchedAt, notices.stream().filter(n -> n.kind() != Kind.PREVIEW).toList(), warning + extra, retry);
        }
        public Snapshot { Objects.requireNonNull(fetchedAt); notices = List.copyOf(notices); Objects.requireNonNull(warning); }
    }
    @FunctionalInterface public interface Source { Snapshot fetch() throws IOException; }
    public static final class FeedException extends IOException {
        public final Duration retryAfter;
        FeedException(String message, Duration retryAfter) { super(message); this.retryAfter = retryAfter; }
    }

    public ResetFeed() {
        this(() -> HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build(),
                URI.create("https://codex-reset.com/api/feed?locale=zh"), URI.create("https://codex-reset.com/api/forecast?locale=zh"), Clock.systemUTC());
    }
    ResetFeed(HttpClient http, URI endpoint, Clock clock) { this(http, endpoint, null, clock); }
    ResetFeed(HttpClient http, URI endpoint, URI forecastEndpoint, Clock clock) {
        this(() -> http, endpoint, forecastEndpoint, clock);
    }
    ResetFeed(java.util.function.Supplier<HttpClient> clients, URI endpoint, URI forecastEndpoint, Clock clock) {
        this.clients = Objects.requireNonNull(clients); this.endpoint = endpoint; this.forecastEndpoint = forecastEndpoint; this.clock = clock;
    }
    private synchronized HttpClient client() {
        if (http == null) http = Objects.requireNonNull(clients.get());
        return http;
    }

    public Snapshot fetch() throws IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        Snapshot feed;
        Map<String,Object> data;
        try {
            data = JsonReader.read(read(endpoint, deadline));
            feed = parse(data, clock.instant());
        } catch (RuntimeException error) { throw new IOException("公开消息源数据异常。"); }
        if (forecastEndpoint == null) return feed;
        try { return withForecast(feed, read(forecastEndpoint, deadline), clock.instant(), data.get("tweets")); }
        catch (IOException | RuntimeException error) {
            // Ordinary announcements remain usable; unavailable timing never licenses replay.
            Duration retry = error instanceof FeedException limited ? limited.retryAfter : null;
            return feed.withoutPreview("预告时间暂无法确认，本次不提醒预告。", retry);
        }
    }

    private String read(URI uri, long deadline) throws IOException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).header("Accept", "application/json")
                .header("User-Agent", "Closure/1.0 (+https://github.com/lyclccylcq/Closure)").GET().build();
        var operation = client().sendAsync(request, info -> JsonReader.limitedBody()); pending = operation;
        try {
            var response = operation.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (response.statusCode() == 429) throw new FeedException("消息源限流，已延后检查。", retryAfter(response.headers().firstValue("Retry-After").orElse(""), clock.instant()));
            if (response.statusCode() != 200) throw new IOException("公开消息源暂时不可用（HTTP " + response.statusCode() + "）。");
            if (!response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT).startsWith("application/json"))
                throw new IOException("公开消息源返回了非 JSON 内容。");
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(response.body())).toString();
        } catch (TimeoutException error) { operation.cancel(true); throw new IOException("公开消息源连接超时。");
        } catch (InterruptedException error) { operation.cancel(true); Thread.currentThread().interrupt(); throw new IOException("检查已取消。");
        } catch (ExecutionException | RuntimeException error) { throw new IOException("公开消息源数据或连接异常。");
        } finally { pending = null; }
    }

    static Snapshot withForecast(Snapshot feed, String body, Instant now) {
        return withForecast(feed, body, now, null);
    }

    private static Snapshot withForecast(Snapshot feed, String body, Instant now, Object tweets) {
        var forecast = JsonReader.read(body);
        Instant updated = Instant.parse(JsonReader.string(forecast.get("updated_at")));
        if (updated.isBefore(now.minus(Duration.ofMinutes(15))) || updated.isAfter(now.plusSeconds(300))) throw JsonReader.invalid();
        var notices = new ArrayList<>(feed.notices().stream().filter(n -> n.kind() != Kind.PREVIEW).toList());
        if (forecast.get("latest_alert") instanceof Map<?,?> alert && "watch".equals(alert.get("kind"))
                && "active".equals(alert.get("state")) && Boolean.FALSE.equals(alert.get("corrected"))) {
            Instant at = Instant.parse(JsonReader.string(alert.get("source_at")));
            URI url = URI.create(JsonReader.string(alert.get("url")));
            if (!validPost(url) || at.isAfter(now.plusSeconds(300))) throw JsonReader.invalid();
            Instant resetAt = null;
            Timing timing = Timing.STANDARD;
            var window = blank(alert.get("window")) ? Map.of() : JsonReader.object(alert.get("window"));
            if (blank(window.get("start_at")) && blank(window.get("end_at")) && blank(window.get("target_at"))) {
                var postTime = ResetPostTime.parse(originalText(tweets, url, at, alert.get("summary")), at);
                if (postTime != null) {
                    resetAt = postTime.instant();
                    timing = postTime.timing();
                }
            } else {
                Instant begin = Instant.parse(JsonReader.string(window.get("start_at")));
                Instant end = Instant.parse(JsonReader.string(window.get("end_at")));
                ZoneId.of(JsonReader.string(window.get("time_zone")));
                resetAt = blank(window.get("target_at")) ? end : Instant.parse(JsonReader.string(window.get("target_at")));
                if (begin.isAfter(end) || resetAt.isBefore(begin) || resetAt.isAfter(end) || !resetAt.isAfter(at)
                        || resetAt.isAfter(at.plus(Duration.ofDays(31)))) throw JsonReader.invalid();
            }
            if (resetAt != null && !now.isBefore(resetAt)) return feed.withoutPreview("", null);
            String summary = Objects.toString(alert.get("localized_summary"), "");
            if (summary.isBlank()) summary = JsonReader.string(alert.get("summary"));
            summary = summary.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip();
            if (summary.isBlank() || summary.length() > 500) throw JsonReader.invalid();
            notices.add(new Notice(JsonReader.string(alert.get("id")), Kind.PREVIEW, at, summary, url, resetAt, timing));
        }
        return new Snapshot(feed.fetchedAt().isBefore(updated) ? feed.fetchedAt() : updated,
                notices.stream().sorted(Comparator.comparing(Notice::at)).toList(), feed.warning(), null);
    }

    private static boolean blank(Object value) { return value == null || value instanceof String s && s.isBlank(); }

    // The forecast also carries an untranslated copy when the post has left the feed.
    private static String originalText(Object tweets, URI url, Instant at, Object original) {
        if (tweets instanceof List<?> rows) {
            String postId = url.getPath().substring("/thsottiaux/status/".length());
            for (Object row : rows) {
                if (!(row instanceof Map<?,?> post) || !url.toString().equals(post.get("url"))) continue;
                if (post.get("id") != null && !postId.equals(post.get("id"))) return null;
                try {
                    if (post.get("at") != null && Instant.parse(JsonReader.string(post.get("at"))).getEpochSecond() != at.getEpochSecond())
                        return null;
                } catch (IllegalArgumentException | DateTimeException invalid) { return null; }
                if (post.get("text") instanceof String text && !text.isBlank()) return text;
            }
        }
        return original instanceof String text ? text : null;
    }

    static Snapshot parse(String body, Instant now) { return parse(JsonReader.read(body), now); }

    private static Snapshot parse(Map<String,Object> json, Instant now) {
        Instant fetched = Instant.parse(JsonReader.string(json.get("fetched_at")));
        if (!Boolean.FALSE.equals(json.get("stale")) || fetched.isBefore(now.minus(Duration.ofMinutes(15)))
                || fetched.isAfter(now.plus(Duration.ofMinutes(5)))) throw new IllegalArgumentException("消息源数据已过期，等待更新。");
        if (!(json.get("events") instanceof List<?> rows) || rows.size() > 1000) throw JsonReader.invalid();
        Map<String,Notice> notices = new LinkedHashMap<>();
        for (Object row : rows) {
            try {
                var event = JsonReader.object(row);
                URI url = URI.create(JsonReader.string(event.get("url")));
                if (!validPost(url)) continue;
                Kind kind = null;
                if ("reset".equals(event.get("group"))) {
                    if (Boolean.TRUE.equals(event.get("preview"))) kind = Kind.PREVIEW;
                    else if ("announced".equals(event.get("announcement_state"))) kind = Kind.RESET;
                } else if ("credits".equals(event.get("group"))) {
                    kind = switch (Objects.toString(event.get("banked_state"), "")) {
                        case "announced" -> Kind.BANKED_ANNOUNCED;
                        case "arriving" -> Kind.BANKED_ARRIVING;
                        case "available" -> Kind.BANKED_AVAILABLE;
                        default -> null;
                    };
                }
                if (kind == null) continue;
                Instant at = Instant.parse(JsonReader.string(event.get("announced_at")));
                if (at.isAfter(now.plus(Duration.ofMinutes(5)))) continue;
                String summary = Objects.toString(event.get("localized_summary"), "");
                if (summary.isBlank()) summary = JsonReader.string(event.get("summary"));
                summary = summary.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip();
                if (summary.isBlank() || summary.length() > 500) continue;
                var notice = new Notice(JsonReader.string(event.get("id")), kind, at, summary, url);
                notices.putIfAbsent(notice.key(), notice);
            } catch (RuntimeException ignored) { /* One unrelated or malformed row cannot invent an alert. */ }
        }
        // Free-form posts alone never establish a reset.
        return new Snapshot(fetched, notices.values().stream().sorted(Comparator.comparing(Notice::at)).toList());
    }

    public static boolean validPost(URI url) {
        return url != null && "https".equalsIgnoreCase(url.getScheme()) && url.getUserInfo() == null && url.getPort() == -1
                && Set.of("x.com", "twitter.com", "www.x.com", "www.twitter.com").contains(Objects.toString(url.getHost(), "").toLowerCase(Locale.ROOT))
                && url.getRawQuery() == null && url.getRawFragment() == null
                && url.getRawPath().matches("/thsottiaux/status/[0-9]{5,24}");
    }
    private static Duration retryAfter(String value, Instant now) {
        try {
            long seconds = value.matches("[0-9]{1,8}") ? Long.parseLong(value)
                    : Duration.between(now, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds();
            return Duration.ofSeconds(Math.max(60, Math.min(86400, seconds)));
        } catch (RuntimeException ignored) { return Duration.ofMinutes(5); }
    }
    @Override public void close() { var operation = pending; if (operation != null) operation.cancel(true); if (http != null) http.shutdownNow(); }
}
