package com.proofix.agent.relate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Cypher literals for the export script. Strings are single-quoted; a backslash, a quote and every
 * character outside printable ASCII are escaped ({@code \\}, {@code \'}, {@code \n}, or a backslash-u and four hex digits),
 * so the script is plain ASCII and no value can end a literal early. Numbers are written in plain
 * decimal; NaN and infinities are refused (they are never measurements).
 */
public final class Cypher {
    private Cypher() {}

    /** Labels, relationship types and property keys: letters, digits and underscores, starting with a letter. */
    static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    public static String string(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('\'');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '\'' -> b.append("\\'");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.append('\'').toString();
    }

    /** A String, Boolean, or finite number as a literal. */
    public static String value(Object v) {
        if (v instanceof String s) return string(s);
        if (v instanceof Boolean x) return x.toString();
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) return v.toString();
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) throw new IllegalArgumentException("not a finite number");
            String p = BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
            return p.contains(".") ? p : p + ".0";
        }
        throw new IllegalArgumentException("unsupported value type " + (v == null ? "null" : v.getClass().getSimpleName()));
    }

    /** {@code {k: v, ...}} in the map's order; null values are left out (not measured = no property). */
    public static String props(Map<String, Object> props) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, Object> e : props.entrySet()) {
            if (e.getValue() == null) continue;
            if (b.length() > 1) b.append(", ");
            b.append(name(e.getKey())).append(": ").append(value(e.getValue()));
        }
        return b.append('}').toString();
    }

    /** An ordered property map from key, value pairs (a null value = not measured, left out when written). */
    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    public static String name(String n) {
        if (!NAME.matcher(n).matches()) throw new IllegalArgumentException("not a plain name");
        return n;
    }
}
