package app.platform;

import app.util.JsonReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

import static app.platform.PlatformClient.*;
import static app.util.JsonReader.*;

public final class Logos {
    public static final String SERVER = "https://35.252.204.250";
    public static final String WEBSITE = "https://lyclccylcq.github.io/Logos/";
    private final PlatformClient client;
    private final String username;
    private final long expiresAt;

    Logos(String origin, String token, String username, long expiresAt) {
        if (!token.matches("[A-Za-z0-9_-]{43}") || expiresAt <= System.currentTimeMillis())
            throw JsonReader.invalid();
        this.client = new PlatformClient(origin, token);
        this.username = text(username);
        this.expiresAt = expiresAt;
    }

    PlatformClient client() { return client; }
    long expiresAt() { return expiresAt; }

    public static Logos login(String origin, String username, String password) {
        var response = new PlatformClient(origin, null).request("POST", "auth/login",
                "{\"username\":" + quote(username.strip()) + ",\"password\":" + quote(password) + "}");
        String token = text(response.get("token"));
        if (!(response.get("expiresAt") instanceof BigDecimal expiry)) throw JsonReader.invalid();
        return new Logos(origin, token, text(response.get("username")), expiry.longValueExact());
    }

    public String username() { return username; }

    public void logout() {
        if (!bool(client.request("POST", "auth/logout", "{}").get("signedOut"))) throw JsonReader.invalid();
    }

    public record Lesson(String id, String title, LocalDate completedOn) {
        public boolean read() { return completedOn != null; }
    }

    public record Study(LocalDate today, List<Lesson> library, List<Lesson> plan, LocalDate end,
                        int todayDone, int goal, int missing) {
        public boolean planned() { return end != null; }
    }

    public Study study() {
        var data = client.request("GET", "study", null);
        var today = date(data.get("today"));
        var lessons = new LinkedHashMap<String,Lesson>();
        for (Object row : array(data.get("lessons"))) {
            var item = object(row);
            String id = text(item.get("id"));
            var completed = item.get("completedOn");
            var lesson = new Lesson(id, text(item.get("title")), completed == null ? null : date(completed));
            if (lessons.put(id, lesson) != null) throw JsonReader.invalid();
        }
        var library = List.copyOf(lessons.values());
        if (data.get("plan") == null) return new Study(today, library, List.of(), null, 0, 0, 0);
        var plan = object(data.get("plan"));
        LocalDate start = date(plan.get("start"));
        if (!(plan.get("days") instanceof BigDecimal length)) throw JsonReader.invalid();
        int days = length.intValueExact();
        if (days < 1 || days > 365) throw JsonReader.invalid();
        var planned = new ArrayList<Lesson>();
        var seen = new HashSet<String>();
        int before = 0, todayDone = 0;
        for (Object id : array(plan.get("ids"))) {
            if (!seen.add(text(id))) throw JsonReader.invalid();
            var lesson = lessons.get(id);
            if (lesson == null) continue;
            planned.add(lesson);
            if (today.equals(lesson.completedOn())) todayDone++;
            else if (lesson.read()) before++;
        }
        // Same cumulative target and catch-up pacing as the Logos study calendar.
        int elapsed = Math.clamp(ChronoUnit.DAYS.between(start, today) + 1, 1, days);
        int due = Math.ceilDiv(planned.size() * elapsed, days);
        int pace = Math.ceilDiv(planned.size() - before, days - elapsed + 1);
        int goal = Math.max(0, Math.min(due - before, pace));
        return new Study(today, library, List.copyOf(planned), start.plusDays(days - 1L),
                todayDone, goal, seen.size() - planned.size());
    }

    public void change(Lesson lesson) {
        var result = client.request("POST", "library/progress",
                "{\"id\":" + quote(lesson.id()) + ",\"completed\":" + !lesson.read() + "}");
        if (!lesson.id().equals(result.get("id")) || bool(result.get("completed")) == lesson.read())
            throw JsonReader.invalid();
    }
}
