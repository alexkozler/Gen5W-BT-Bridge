package com.gen5w.bridge.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small strict JSON reader and writer. Objects are LinkedHashMap, arrays ArrayList, numbers Long
 * (integers that fit) or Double, plus String, Boolean and null. Pure Java so the same code runs on
 * the head unit, the phone and the PC tests (Android's org.json is not on a PC).
 *
 * Strict on purpose: no trailing commas, no comments, no NaN, no duplicate keys, no unescaped
 * control characters, nesting at most MAX_DEPTH. Input size is bounded by the frame size.
 */
public final class Json {
    public static final int MAX_DEPTH = 32;

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    /** Thrown for text that is not strict JSON. */
    public static final class SyntaxException extends Exception {
        private static final long serialVersionUID = 1L;

        public SyntaxException(String message) {
            super(message);
        }
    }

    /** Parses one JSON value; the whole text must be that value (whitespace around it allowed). */
    public static Object parse(String text) throws SyntaxException {
        if (text == null) throw new SyntaxException("no text");
        Json j = new Json(text);
        try {
            j.ws();
            Object v = j.value(0);
            j.ws();
            if (j.i != j.s.length()) throw new SyntaxException("text after the value at " + j.i);
            return v;
        } catch (StringIndexOutOfBoundsException e) {
            throw new SyntaxException("unexpected end");
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asArray(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    // ---- reader ----

    private Object value(int depth) throws SyntaxException {
        if (depth > MAX_DEPTH) throw new SyntaxException("nested too deep");
        if (i >= s.length()) throw new SyntaxException("unexpected end");
        char c = s.charAt(i);
        if (c == '{') return obj(depth);
        if (c == '[') return arr(depth);
        if (c == '"') return str();
        if (s.startsWith("true", i)) {
            i += 4;
            return Boolean.TRUE;
        }
        if (s.startsWith("false", i)) {
            i += 5;
            return Boolean.FALSE;
        }
        if (s.startsWith("null", i)) {
            i += 4;
            return null;
        }
        if (c == '-' || (c >= '0' && c <= '9')) return num();
        throw new SyntaxException("unexpected '" + c + "' at " + i);
    }

    private Map<String, Object> obj(int depth) throws SyntaxException {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        i++;
        ws();
        if (peek() == '}') {
            i++;
            return m;
        }
        while (true) {
            ws();
            if (peek() != '"') throw new SyntaxException("expected a key at " + i);
            String k = str();
            if (m.containsKey(k)) throw new SyntaxException("duplicate key \"" + k + "\"");
            ws();
            expect(':');
            ws();
            m.put(k, value(depth + 1));
            ws();
            char c = next();
            if (c == '}') return m;
            if (c != ',') throw new SyntaxException("expected ',' or '}' at " + (i - 1));
        }
    }

    private List<Object> arr(int depth) throws SyntaxException {
        List<Object> a = new ArrayList<Object>();
        i++;
        ws();
        if (peek() == ']') {
            i++;
            return a;
        }
        while (true) {
            ws();
            a.add(value(depth + 1));
            ws();
            char c = next();
            if (c == ']') return a;
            if (c != ',') throw new SyntaxException("expected ',' or ']' at " + (i - 1));
        }
    }

    private String str() throws SyntaxException {
        expect('"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return b.toString();
            if (c < 0x20) throw new SyntaxException("control character in a string at " + (i - 1));
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = next();
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u': {
                    if (i + 4 > s.length()) throw new SyntaxException("short \\u escape");
                    int v = 0;
                    for (int k = 0; k < 4; k++) {
                        int d = Character.digit(s.charAt(i++), 16);
                        if (d < 0) throw new SyntaxException("bad \\u escape at " + (i - 1));
                        v = v * 16 + d;
                    }
                    b.append((char) v);
                    break;
                }
                default:
                    throw new SyntaxException("bad escape \\" + e + " at " + (i - 1));
            }
        }
    }

    private Object num() throws SyntaxException {
        int start = i;
        boolean integer = true;
        if (peekOr('\0') == '-') i++;
        char c = peekOr('\0');
        if (c == '0') {
            i++;
        } else if (c >= '1' && c <= '9') {
            while (isDigit(peekOr('\0'))) i++;
        } else {
            throw new SyntaxException("bad number at " + start);
        }
        if (peekOr('\0') == '.') {
            integer = false;
            i++;
            if (!isDigit(peekOr('\0'))) throw new SyntaxException("bad fraction at " + start);
            while (isDigit(peekOr('\0'))) i++;
        }
        c = peekOr('\0');
        if (c == 'e' || c == 'E') {
            integer = false;
            i++;
            c = peekOr('\0');
            if (c == '+' || c == '-') i++;
            if (!isDigit(peekOr('\0'))) throw new SyntaxException("bad exponent at " + start);
            while (isDigit(peekOr('\0'))) i++;
        }
        String t = s.substring(start, i);
        if (integer) {
            try {
                return Long.valueOf(Long.parseLong(t));
            } catch (NumberFormatException tooBig) {
                // falls through to a double
            }
        }
        double d = Double.parseDouble(t);
        if (Double.isInfinite(d) || Double.isNaN(d)) throw new SyntaxException("number out of range at " + start);
        return Double.valueOf(d);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') return;
            i++;
        }
    }

    private char peek() throws SyntaxException {
        if (i >= s.length()) throw new SyntaxException("unexpected end");
        return s.charAt(i);
    }

    private char peekOr(char dflt) {
        return i < s.length() ? s.charAt(i) : dflt;
    }

    private char next() throws SyntaxException {
        if (i >= s.length()) throw new SyntaxException("unexpected end");
        return s.charAt(i++);
    }

    private void expect(char c) throws SyntaxException {
        if (next() != c) throw new SyntaxException("expected '" + c + "' at " + (i - 1));
    }

    // ---- writer ----

    /** Compact JSON for a Map/List/String/Number/Boolean/null tree. Keys must be strings. */
    public static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("nested too deep");
        if (v == null) {
            b.append("null");
        } else if (v instanceof String) {
            quote(b, (String) v);
        } else if (v instanceof Boolean) {
            b.append(((Boolean) v).booleanValue() ? "true" : "false");
        } else if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte) {
            b.append(((Number) v).longValue());
        } else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) throw new IllegalArgumentException("not a JSON number: " + d);
            if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d).append(".0");
            else b.append(d);
        } else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            Iterator<?> it = ((Map<?, ?>) v).entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<?, ?> e = (Map.Entry<?, ?>) it.next();
                if (!(e.getKey() instanceof String)) throw new IllegalArgumentException("non-string key");
                if (!first) b.append(',');
                first = false;
                quote(b, (String) e.getKey());
                b.append(':');
                write(b, e.getValue(), depth + 1);
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            List<?> l = (List<?>) v;
            for (int k = 0; k < l.size(); k++) {
                if (k > 0) b.append(',');
                write(b, l.get(k), depth + 1);
            }
            b.append(']');
        } else {
            throw new IllegalArgumentException("not a JSON value: " + v.getClass().getName());
        }
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static void quote(StringBuilder b, String t) {
        b.append('"');
        for (int k = 0; k < t.length(); k++) {
            char c = t.charAt(k);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) {
                        b.append("\\u").append(HEX[(c >> 12) & 0xf]).append(HEX[(c >> 8) & 0xf])
                                .append(HEX[(c >> 4) & 0xf]).append(HEX[c & 0xf]);
                    } else {
                        b.append(c);
                    }
            }
        }
        b.append('"');
    }

    /** Builds a LinkedHashMap from key, value pairs: Json.obj("a", 1L, "b", "x"). */
    public static Map<String, Object> obj(Object... kv) {
        if (kv.length % 2 != 0) throw new IllegalArgumentException("odd number of arguments");
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int k = 0; k < kv.length; k += 2) m.put((String) kv[k], kv[k + 1]);
        return m;
    }
}
