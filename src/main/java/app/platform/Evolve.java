package app.platform;

import app.util.JsonReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static app.platform.PlatformClient.*;
import static app.util.JsonReader.*;

/** Dates come from the Evolve account calendar. Do not change the user's server timezone. */
public final class Evolve {
    private final PlatformClient client;

    public Evolve(String origin, String token) {
        client = new PlatformClient(origin, token.strip());
    }

    PlatformClient client() { return client; }

    public record Day(LocalDate date, String name, String focus, String type, boolean today,
                      boolean past, boolean cancelled, boolean active, boolean done) {
        public boolean editable() {
            return !past && !active && !done && (cancelled || !type.equals("rest"));
        }
    }

    public record Week(LocalDate today, List<Day> days) {}

    public Week week() {
        var response = client.request("GET", "today", null);
        LocalDate today = date(response.get("date"));
        var week = array(response.get("week"));
        if (week.size() != (bool(response.get("has_program")) ? 7 : 0)) throw JsonReader.invalid();
        var days = new ArrayList<Day>();
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1);
        for (Object row : week) {
            var day = object(row);
            LocalDate current = date(day.get("date"));
            if (!current.equals(monday.plusDays(days.size()))) throw JsonReader.invalid();
            boolean active = false, done = false;
            for (Object item : array(day.get("sessions"))) {
                switch (text(object(item).get("status"))) {
                    case "active" -> active = true;
                    case "done" -> done = true;
                    default -> throw JsonReader.invalid();
                }
            }
            String type = text(day.get("type"));
            if (!List.of("strength", "cardio", "rest").contains(type)) throw JsonReader.invalid();
            days.add(new Day(current, text(day.get("name")), string(day.getOrDefault("focus", "")), type,
                    current.equals(today), current.isBefore(today), bool(day.get("cancelled")), active, done));
        }
        return new Week(today, List.copyOf(days));
    }

    public void change(Day target) {
        if (!target.editable()) throw new IllegalArgumentException();
        var result = client.request(target.cancelled() ? "DELETE" : "POST", "days/" + target.date() + "/cancel", null);
        if (!target.date().equals(date(result.get("date"))) || bool(result.get("cancelled")) == target.cancelled())
            throw JsonReader.invalid();
    }
}
