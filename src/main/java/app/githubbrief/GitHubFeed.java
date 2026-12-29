package app.githubbrief;

import app.util.JsonReader;
import java.io.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Public, anonymous reads only. Trending reports gains, search reports lifetime stars. */
public final class GitHubFeed implements GitHubBrief.Source {
    public static final URI TRENDING = URI.create("https://github.com/trending?since=daily");
    public enum Origin { TRENDING, RECENT }
    private static final int LIMIT = 1_048_576;
    private static final Pattern SLUG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}");
    private static final Pattern UNSUITABLE = Pattern.compile(
            "(?i)\\b(?:hentai|porn|nsfw|malware|ransomware|hacking|red team|phishing|uncensored|jailbreak|keylogger)\\b|成人内容|色情|勒索软件|破解工具");
    private static final Pattern REPO = Pattern.compile("\\bhref=\"/([\\w.-]+/[\\w.-]+)\"");
    private static final Pattern LANGUAGE = Pattern.compile("itemprop=\"programmingLanguage\"[^>]*>([^<]+)<");
    private static final Pattern GAIN = Pattern.compile("([0-9][0-9,]{0,12})\\s+stars? today\\b");
    @FunctionalInterface interface Read { String get(URI uri) throws IOException; }

    public record Project(String name, String description, String language, int stars) {
        public Project {
            if (!SLUG.matcher(name).matches() || name.contains("..") || name.endsWith(".git")
                    || stars < 0 || stars > 100_000_000) throw new IllegalArgumentException("Invalid GitHub project");
            if (description.length() > 4096 || language.length() > 128 || UNSUITABLE.matcher(name + " " + description).find())
                throw new IllegalArgumentException("Excluded project");
            description = clean(description, 126);
            language = clean(language, 24);
        }
        public URI url() { return URI.create("https://github.com/" + name); }
        public String title() { return name.substring(name.indexOf('/') + 1); }
        public String topic() { return Topics.match(this).label; }
    }

    public record Edition(Origin origin, List<Project> projects) {
        public Edition {
            Objects.requireNonNull(origin);
            projects = List.copyOf(projects);
            if (projects.size() != 3 || projects.stream().map(p -> p.name.toLowerCase(Locale.ROOT)).distinct().count() != 3)
                throw new IllegalArgumentException("A briefing needs three distinct projects");
        }
        public Optional<ProjectIntro> introduction() { return ProjectIntro.pick(origin, projects); }
    }

    /** Order specific uses before broad technology terms. Keep the source's ranking within a group. */
    private record Topics(String label, Pattern pattern, boolean preferred) {
        Topics(String label, String keywords, boolean preferred) {
            this(label, Pattern.compile(keywords, Pattern.CASE_INSENSITIVE), preferred);
        }
        private static final List<Topics> RULES = List.of(
                new Topics("AI 视频创作", "ai video|video (?:edit|generat)|视频生成|视频剪辑", true),
                new Topics("AI 音乐生成", "text to (?:music|.*songs)|music generat|音乐生成", true),
                new Topics("AI 编程助手", "coding agent|ai coding|code assistant|编程助手|编程智能体", true),
                new Topics("智能体开发工具", "agentic|agent framework|agent skills|\\bmcp\\b|智能体框架", true),
                new Topics("语音交互智能体", "voice.+agent|语音智能体", true),
                new Topics("AI 智能体", "\\bagents?\\b|智能体", true),
                new Topics("语音工具", "speech|\\btts\\b|语音", true),
                new Topics("模型推理工具", "inference|推理框架", true),
                new Topics("AI 模型", "\\b(?:llms?|transformers?)\\b|foundation model|大语言模型|大模型", true),
                new Topics("AI 工具", "\\b(?:ai|gpt|chatgpt|openai|codex|claude)\\b|machine learning|人工智能|机器学习", true),
                new Topics("命令行工具", "\\bcli\\b|command.line|terminal|命令行", true),
                new Topics("编程语言与编译工具", "programming language|compiler|编程语言|编译器", true),
                new Topics("软件开发工具", "developer|engineers?|\\b(?:ide|sdk|api|plugins?|devtools?)\\b|debugg|开发工具", true),
                new Topics("数据库工具", "database|\\bsql\\b|数据库", true),
                new Topics("开发框架", "framework|library|开发框架", true),
                new Topics("我的世界相关项目", "minecraft", false),
                new Topics("游戏项目", "\\bgame\\b|游戏", false),
                new Topics("聊天客户端", "chat client|聊天客户端", false),
                new Topics("图形与动画", "webgl|animation|动画", false),
                new Topics("地图与地理工具", "\\bmaps?\\b|地理|地图", false),
                new Topics("学习资料", "tutorial|course|learn|教程", false));
        private static final Topics OTHER = new Topics("其他热门项目", "", false);
        static Topics match(Project project) {
            String search = project.title().replaceAll("[-_.]", " ") + " " + project.description;
            return RULES.stream().filter(t -> t.pattern.matcher(search).find()).findFirst().orElse(OTHER);
        }
    }

    static Edition choose(Origin origin, List<Project> projects) {
        var unique = new LinkedHashMap<String, Project>();
        for (var p : projects) unique.putIfAbsent(p.name.toLowerCase(Locale.ROOT), p);
        var ranked = List.copyOf(unique.values());
        var preferred = new ArrayList<Project>();
        var general = new ArrayList<Project>();
        for (var p : ranked) (Topics.match(p).preferred ? preferred : general).add(p);
        var selected = new LinkedHashSet<Project>();
        preferred.stream().limit(2).forEach(selected::add);
        general.stream().findFirst().ifPresent(selected::add);
        selected.addAll(ranked);
        var cards = new ArrayList<>(selected.stream().limit(3).toList());
        // Keep the three links useful even when the highest rows have only a name or a slogan.
        if (cards.size() == 3 && ProjectIntro.pick(origin, cards).isEmpty()) {
            ProjectIntro.pick(origin, ranked).ifPresent(intro -> {
                int replace = cards.size() - 1;
                boolean sameGroup = Topics.match(intro.project()).preferred;
                for (int i = replace; i >= 0; i--) {
                    if (Topics.match(cards.get(i)).preferred == sameGroup) { replace = i; break; }
                }
                cards.set(replace, intro.project());
            });
        }
        return new Edition(origin, cards);
    }

    static URI search(LocalDate today) {
        return URI.create("https://api.github.com/search/repositories?q=created%3A%3E%3D" + today.minusDays(6)
                + "+archived%3Afalse+fork%3Afalse+stars%3A%3E%3D10&sort=stars&order=desc&per_page=30");
    }
    @Override public Edition fetch() throws IOException {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        try { return fetch(uri -> download(client, uri), LocalDate.now(ZoneOffset.UTC)); }
        finally { client.shutdownNow(); }
    }
    static Edition fetch(Read read, LocalDate today) throws IOException {
        try { return trending(read.get(TRENDING)); }
        catch (IOException | IllegalArgumentException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try { return recent(read.get(search(today)), today); }
            catch (IllegalArgumentException invalid) { throw new IOException("GitHub 暂无可用的完整榜单。"); }
        }
    }
    private static String download(HttpClient client, URI uri) throws IOException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                .header("Accept", uri.equals(TRENDING) ? "text/html" : "application/vnd.github+json")
                .header("Accept-Encoding", "gzip").header("User-Agent", "Closure/1.0 (+https://github.com/lyclccylcq/Closure)").GET().build();
        var operation = client.sendAsync(request, info -> JsonReader.limitedBody());
        try {
            var response = operation.get(9, TimeUnit.SECONDS);
            if (response.statusCode() != 200) throw new IOException("GitHub HTTP " + response.statusCode());
            byte[] bytes = response.body();
            if ("gzip".equalsIgnoreCase(response.headers().firstValue("Content-Encoding").orElse(""))) {
                try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                    bytes = gzip.readNBytes(LIMIT + 1);
                    if (bytes.length > LIMIT) throw new IOException("GitHub response too large");
                }
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (InterruptedException interrupted) {
            operation.cancel(true); Thread.currentThread().interrupt(); throw new InterruptedIOException();
        } catch (ExecutionException | TimeoutException error) {
            operation.cancel(true); throw new IOException("GitHub 请求未完成。", error);
        }
    }

    static Edition trending(String html) {
        if (html.length() > LIMIT) throw new IllegalArgumentException();
        List<Project> rows = new ArrayList<>();
        int start = 0;
        while ((start = html.indexOf("<article", start)) >= 0 && rows.size() < 50) {
            int end = html.indexOf("</article>", start);
            if (end < 0) break;
            String card = html.substring(start, end);
            start = end + 10;
            if (card.length() > 65536) continue;
            var name = REPO.matcher(section(card, "<h2", "</h2>"));
            var stars = GAIN.matcher(card);
            var language = LANGUAGE.matcher(card);
            if (!name.find() || !stars.find()) continue;
            try {
                rows.add(new Project(name.group(1), section(card, card.contains("<p>") ? "<p>" : "<p ", "</p>"),
                        language.find() ? language.group(1) : "", Integer.parseInt(stars.group(1).replace(",", ""))));
            } catch (IllegalArgumentException ignored) { /* Keep independent valid rows. */ }
        }
        return choose(Origin.TRENDING, rows);
    }
    private static String section(String html, String start, String end) {
        int a = html.indexOf(start);
        if (a < 0) return "";
        a = html.indexOf('>', a);
        int b = html.indexOf(end, a + 1);
        return a >= 0 && b > a ? html.substring(a + 1, b) : "";
    }
    private static String clean(String value, int max) {
        String s = value.replaceAll("<[^<>]{0,512}>", " ").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
                .replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
        return s.codePointCount(0, s.length()) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max - 1)) + "…";
    }
    static Edition recent(String json, LocalDate today) {
        var data = JsonReader.read(json);
        if (!(data.get("items") instanceof List<?> items) || items.size() > 100) throw JsonReader.invalid();
        var rows = new ArrayList<Project>();
        for (Object item : items) {
            try {
                var fields = JsonReader.object(item);
                if (JsonReader.bool(fields.get("private")) || JsonReader.bool(fields.get("fork"))
                        || JsonReader.bool(fields.get("archived"))) continue;
                var day = Instant.parse(JsonReader.string(fields.get("created_at"))).atZone(ZoneOffset.UTC).toLocalDate();
                if (day.isAfter(today) || day.isBefore(today.minusDays(6))) continue;
                if (!(fields.get("stargazers_count") instanceof BigDecimal count) || count.intValueExact() < 10) continue;
                var project = new Project(JsonReader.string(fields.get("full_name")),
                        Objects.toString(fields.get("description"), ""), Objects.toString(fields.get("language"), ""), count.intValueExact());
                if (project.url().toString().equals(fields.get("html_url"))) rows.add(project);
            } catch (RuntimeException ignored) { /* Ignore an invalid result, never follow arbitrary links. */ }
        }
        return choose(Origin.RECENT, rows);
    }
}
