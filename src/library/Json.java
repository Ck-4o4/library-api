package library;

import java.lang.reflect.RecordComponent;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tiny JSON helper so the project needs no libraries besides the MySQL driver.
 * Writes records, lists, strings and numbers; reads flat objects only.
 */
final class Json {
    private Json() {}

    static String write(Object o) {
        if (o == null) return "null";
        if (o instanceof String s) return quote(s);
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        if (o instanceof Collection<?> list) {
            StringBuilder sb = new StringBuilder("[");
            for (Object item : list) {
                if (sb.length() > 1) sb.append(',');
                sb.append(write(item));
            }
            return sb.append(']').toString();
        }
        if (o instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            for (var e : map.entrySet()) {
                if (sb.length() > 1) sb.append(',');
                sb.append(quote(e.getKey().toString())).append(':').append(write(e.getValue()));
            }
            return sb.append('}').toString();
        }
        if (o.getClass().isRecord()) {
            StringBuilder sb = new StringBuilder("{");
            for (RecordComponent rc : o.getClass().getRecordComponents()) {
                if (sb.length() > 1) sb.append(',');
                try {
                    sb.append(quote(rc.getName())).append(':').append(write(rc.getAccessor().invoke(o)));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            return sb.append('}').toString();
        }
        return quote(o.toString()); // dates
    }

    private static final Pattern FIELD =
            Pattern.compile("\"(\\w+)\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|-?\\d+)");

    static Map<String, String> readFlat(String body) {
        Map<String, String> out = new HashMap<>();
        Matcher m = FIELD.matcher(body);
        while (m.find()) {
            out.put(m.group(1), m.group(3) != null ? m.group(3).replace("\\\"", "\"").replace("\\\\", "\\") : m.group(2));
        }
        return out;
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch)); else sb.append(ch);
                }
            }
        }
        return sb.append('"').toString();
    }
}
