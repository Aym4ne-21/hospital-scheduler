package com.hospitalscheduler.optimization.tabu;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Engine settings; seed, fitness weights and stopping limits belong to OptimizationRequest. */
public record TabuSearchConfig(int tenure, boolean aspiration, boolean diversification, int diversificationAfter) {
    private static final Pattern OBJECT = Pattern.compile("[ \\t\\r\\n]*\\{(.*)}[ \\t\\r\\n]*", Pattern.DOTALL);
    private static final Pattern FIELD = Pattern.compile(
            "[ \\t\\r\\n]*\"([A-Za-z][A-Za-z0-9]*)\"[ \\t\\r\\n]*:[ \\t\\r\\n]*(true|false|0|[1-9][0-9]*)[ \\t\\r\\n]*");
    private static final Set<String> KEYS = Set.of("tenure", "aspiration", "diversification", "diversificationAfter");

    public TabuSearchConfig {
        if (tenure < 1 || diversificationAfter < 1) {
            throw new IllegalArgumentException("Tabu tenure and diversification interval must be positive");
        }
    }

    public static TabuSearchConfig defaults() {
        return new TabuSearchConfig(15, true, true, 20);
    }

    /** Parses just the engine object, rejecting unknown, duplicate and mistyped settings. */
    public static TabuSearchConfig fromJson(String json) {
        if (json == null) throw new IllegalArgumentException("Tabu settings are required");
        var object = OBJECT.matcher(json);
        if (!object.matches()) throw new IllegalArgumentException("Tabu settings must be a JSON object");
        Map<String, String> values = new HashMap<>();
        String body = object.group(1);
        if (!body.matches("[ \\t\\r\\n]*")) {
            for (String field : body.split(",", -1)) {
                var entry = FIELD.matcher(field);
                if (!entry.matches() || !KEYS.contains(entry.group(1))) {
                    throw new IllegalArgumentException("Invalid or unknown tabu setting: " + field);
                }
                if (values.putIfAbsent(entry.group(1), entry.group(2)) != null) {
                    throw new IllegalArgumentException("Duplicate tabu setting: " + entry.group(1));
                }
            }
        }
        TabuSearchConfig defaults = defaults();
        return new TabuSearchConfig(
                integer(values, "tenure", defaults.tenure()),
                bool(values, "aspiration", defaults.aspiration()),
                bool(values, "diversification", defaults.diversification()),
                integer(values, "diversificationAfter", defaults.diversificationAfter()));
    }

    private static int integer(Map<String, String> values, String key, int fallback) {
        try {
            return Integer.parseInt(values.getOrDefault(key, Integer.toString(fallback)));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(key + " must be an integer in range", exception);
        }
    }

    private static boolean bool(Map<String, String> values, String key, boolean fallback) {
        String value = values.getOrDefault(key, Boolean.toString(fallback));
        if (!value.equals("true") && !value.equals("false")) {
            throw new IllegalArgumentException(key + " must be a boolean");
        }
        return Boolean.parseBoolean(value);
    }
}
