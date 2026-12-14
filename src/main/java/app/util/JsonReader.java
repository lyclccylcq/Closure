package app.util;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded strict reader for untrusted network responses; duplicate keys and trailing data fail. */
public final class JsonReader {
    private static final int MAX_BODY = 1_048_576;
    private final String source;
    private int at;
    private JsonReader(String source) { this.source = source; }

    public static Map<String,Object> read(String source) {
        if (source == null || source.length() > MAX_BODY) throw invalid();
        JsonReader reader = new JsonReader(source);
        Map<String,Object> result = object(reader.value(0));
        reader.space();
        if (reader.at != source.length()) throw invalid();
        return result;
    }

    @SuppressWarnings("unchecked")
    public static Map<String,Object> object(Object value) {
        if (!(value instanceof Map<?,?>)) throw invalid();
        return (Map<String,Object>) value;
    }

    static BigDecimal number(Object value) {
        try {
            BigDecimal number = value instanceof BigDecimal b ? b : new BigDecimal((String) value);
            // Cover finite floating-point values and exact decimal strings, while keeping formatting bounded.
            if (number.precision() > 512 || Math.abs((long) number.scale()) > 512) throw invalid();
            return number;
        } catch (RuntimeException invalid) { throw invalid(); }
    }

    public static String string(Object value) {
        if (!(value instanceof String text)) throw invalid();
        return text;
    }

    public static boolean bool(Object value) {
        if (!(value instanceof Boolean b)) throw invalid();
        return b;
    }

    private Object value(int depth) {
        if (depth > 24) throw invalid();
        space();
        if (at >= source.length()) throw invalid();
        char c = source.charAt(at);
        if (c == '"') return string();
        if (take('{')) {
            Map<String,Object> fields = new LinkedHashMap<>();
            if (!takeSpace('}')) {
                do {
                    String key = string(); expect(':');
                    if (fields.containsKey(key)) throw invalid();
                    fields.put(key, value(depth + 1));
                    if (takeSpace('}')) break;
                    expect(',');
                } while (true);
            }
            return fields;
        }
        if (take('[')) {
            List<Object> values = new ArrayList<>();
            if (!takeSpace(']')) {
                do {
                    values.add(value(depth + 1));
                    if (takeSpace(']')) break;
                    expect(',');
                } while (true);
            }
            return values;
        }
        for (String literal : List.of("true", "false", "null")) {
            if (source.startsWith(literal, at)) {
                at += literal.length();
                return literal.equals("null") ? null : Boolean.valueOf(literal);
            }
        }
        int start = at;
        while (at < source.length() && "-+0123456789.eE".indexOf(source.charAt(at)) >= 0) at++;
        String token = source.substring(start, at);
        if (!token.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) throw invalid();
        return number(token);
    }

    private String string() {
        expect('"'); StringBuilder text = new StringBuilder();
        while (at < source.length()) {
            char c = source.charAt(at++);
            if (c == '"') return text.toString();
            if (c < 32) throw invalid();
            if (c != '\\') { text.append(c); continue; }
            if (at >= source.length()) throw invalid();
            char escaped = source.charAt(at++);
            switch (escaped) {
                case '"', '\\', '/' -> text.append(escaped);
                case 'b' -> text.append('\b');
                case 'f' -> text.append('\f');
                case 'n' -> text.append('\n');
                case 'r' -> text.append('\r');
                case 't' -> text.append('\t');
                case 'u' -> {
                    if (at + 4 > source.length()) throw invalid();
                    String hex = source.substring(at, at + 4);
                    if (!hex.matches("[0-9a-fA-F]{4}")) throw invalid();
                    text.append((char) Integer.parseInt(hex, 16)); at += 4;
                }
                default -> throw invalid();
            }
        }
        throw invalid();
    }
    private void space() { while (at < source.length() && " \t\r\n".indexOf(source.charAt(at)) >= 0) at++; }
    private void expect(char c) { if (!takeSpace(c)) throw invalid(); }
    private boolean takeSpace(char c) { space(); return take(c); }
    private boolean take(char c) { if (at < source.length() && source.charAt(at) == c) { at++; return true; } return false; }
    public static IllegalArgumentException invalid() { return new IllegalArgumentException("服务返回的数据格式无法确认。"); }

    public static HttpResponse.BodySubscriber<byte[]> limitedBody() {
        return new LimitedBody();
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long size;
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
        public void onNext(List<ByteBuffer> buffers) {
            size += buffers.stream().mapToLong(ByteBuffer::remaining).sum();
            if (size > MAX_BODY) { subscription.cancel(); delegate.onError(new IOException("消息响应过大。")); }
            else delegate.onNext(buffers);
        }
        public void onError(Throwable error) { delegate.onError(error); }
        public void onComplete() { delegate.onComplete(); }
    }
}
