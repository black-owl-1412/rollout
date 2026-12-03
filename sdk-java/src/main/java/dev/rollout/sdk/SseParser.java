package dev.rollout.sdk;

import java.util.function.BiConsumer;

/**
 * Turns the lines of a server-sent events stream into (event, data) pairs, following the WHATWG rules the server
 * relies on: fields end at a blank line, several data lines are joined with newlines, comment lines start with ':'.
 */
final class SseParser {

    private final BiConsumer<String, String> onEvent;
    private String event = "message";
    private final StringBuilder data = new StringBuilder();
    private boolean hasData;

    SseParser(BiConsumer<String, String> onEvent) {
        this.onEvent = onEvent;
    }

    void line(String line) {
        if (line.isEmpty()) {
            if (hasData) onEvent.accept(event, data.toString());
            event = "message";
            data.setLength(0);
            hasData = false;
            return;
        }
        if (line.startsWith(":")) return;
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) value = value.substring(1);
        switch (field) {
            case "event" -> event = value;
            case "data" -> {
                if (hasData) data.append('\n');
                data.append(value);
                hasData = true;
            }
            default -> {
                // id and retry are not used by this protocol
            }
        }
    }
}
