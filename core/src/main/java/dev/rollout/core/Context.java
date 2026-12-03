package dev.rollout.core;

import java.util.Map;

/** Who a flag is evaluated for: a stable key (user id, account id...) and any attributes rules can use. */
public record Context(String key, Map<String, Object> attributes) {

    public Context {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("a context needs a key");
        }
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    public static Context of(String key) {
        return new Context(key, Map.of());
    }

    /** "key" is the context key; anything else is looked up in the attributes (null if absent). */
    public Object get(String attribute) {
        if (attribute == null) return null;
        return "key".equals(attribute) ? key : attributes.get(attribute);
    }
}
