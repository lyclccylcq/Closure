package app.platform;

import app.util.JsonReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One immutable origin and credential per session. Never include the request or response in diagnostics. */
public final class PlatformClient {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(6)).build();

    public static final class Problem extends RuntimeException {
        private final boolean signIn;
        private Problem(String message, boolean signIn) {
            super(message);
            this.signIn = signIn;
        }
        public boolean needsLogin() { return signIn; }
    }

    private final URI origin;
    private final String token;

    PlatformClient(String address, String token) {
        try {
            origin = URI.create(address.strip());
            boolean secure = "https".equalsIgnoreCase(origin.getScheme());
            boolean local = "http".equalsIgnoreCase(origin.getScheme()) && "127.0.0.1".equals(origin.getHost());
            if ((!secure && !local) || origin.getHost() == null || origin.getRawUserInfo() != null
                    || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || !List.of("", "/").contains(origin.getRawPath()) || origin.getPort() > 65535
                    || origin.getPort() == 0) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new Problem("请填写可信的 HTTPS 服务器地址，不含路径或参数。", false);
        }
        if (token != null && !token.matches("[!-~]{1,4096}")) throw new Problem("请检查访问口令。", true);
        this.token = token;
    }

    // Only the platform session store can pair this credential with its original endpoint.
    String server() { return origin.toASCIIString(); }
    String credential() { return token; }

    Map<String,Object> request(String method, String path, String json) {
        var builder = HttpRequest.newBuilder(origin.resolve("/api/" + path))
                .timeout(Duration.ofSeconds(12)).header("Accept", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (json != null) builder.header("Content-Type", "application/json");
        var request = builder.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json)).build();
        var call = HTTP.sendAsync(request, info -> JsonReader.limitedBody());
        try {
            var response = call.get(15, TimeUnit.SECONDS);
            int status = response.statusCode();
            if (status == 401) throw new Problem(token == null ? "账号或密码不正确，请重试。" : "凭据无效或已过期，请重新连接。", true);
            if (status == 403) throw new Problem("账号无权访问，请检查账号类型和权限。", true);
            if (status == 429) throw new Problem("操作过于频繁，请稍后再试。", false);
            if (status != 200) throw new Problem("平台未能完成请求（HTTP " + status + "），请检查后重试。", false);
            String type = response.headers().firstValue("Content-Type").orElse("");
            if (!type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) throw JsonReader.invalid();
            return JsonReader.read(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response.body())).toString());
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new Problem("操作已中断。", false);
        } catch (ExecutionException | TimeoutException e) {
            call.cancel(true);
            throw new Problem("暂时无法连接，请检查服务器地址和网络。", false);
        } catch (java.nio.charset.CharacterCodingException e) {
            throw JsonReader.invalid();
        }
    }

    static List<?> array(Object value) {
        if (value instanceof List<?> list) return list;
        throw JsonReader.invalid();
    }

    static String text(Object value) {
        String s = JsonReader.string(value);
        if (s.isBlank() || s.length() > 4096) throw JsonReader.invalid();
        return s;
    }

    static LocalDate date(Object value) {
        String day = text(value);
        if (!day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw JsonReader.invalid();
        return LocalDate.parse(day);
    }

    static String quote(String value) {
        StringBuilder json = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            if (ch == '"' || ch == '\\') json.append('\\').append(ch);
            else if (ch < 32) json.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            else json.append(ch);
        }
        return json.append('"').toString();
    }
}
