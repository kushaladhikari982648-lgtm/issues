package com.movtery.zalithlauncher.utils.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A very small JSON reader for the GitHub API responses the launcher downloads files from.
 *
 * <p>The launcher already parses JSON with Gson on Android, but the download decisions (which release
 * asset to fetch, which digest to verify) are policy code with no Android dependency so that they can
 * be tested on a plain JVM in CI. This reader returns the same structures Gson would
 * ({@link Map}, {@link List}, {@link String}, {@link Double}, {@link Boolean}, {@code null}) for the
 * small documents involved, and rejects malformed input with {@link IllegalArgumentException} instead
 * of returning partial data.
 */
public final class MiniJson {
    private MiniJson() {}

    public static Object parse(String text) {
        if (text == null) throw new IllegalArgumentException("No JSON");
        Parser parser = new Parser(text);
        parser.skipWhitespace();
        Object value = parser.readValue();
        parser.skipWhitespace();
        if (!parser.atEnd()) throw parser.error("Trailing characters");
        return value;
    }

    /** The document as an object, or an empty map when it is not one. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asArray(Object value) {
        return value instanceof List ? (List<Object>) value : new ArrayList<>();
    }

    /** A string member, or null. */
    public static String string(Map<String, Object> object, String key) {
        Object value = object == null ? null : object.get(key);
        return value instanceof String ? (String) value : null;
    }

    /** A numeric member, or {@code fallback} when it is missing or not a number. */
    public static long number(Map<String, Object> object, String key, long fallback) {
        Object value = object == null ? null : object.get(key);
        if (value instanceof Number) return ((Number) value).longValue();
        return fallback;
    }

    private static final class Parser {
        private final String text;
        private int index;

        Parser(String text) {
            this.text = text;
        }

        boolean atEnd() {
            return index >= text.length();
        }

        void skipWhitespace() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') index++;
                else break;
            }
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at offset " + index);
        }

        Object readValue() {
            if (atEnd()) throw error("Unexpected end of JSON");
            char c = text.charAt(index);
            switch (c) {
                case '{': return readObject();
                case '[': return readArray();
                case '"': return readString();
                case 't': expect("true"); return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null"); return null;
                default: return readNumber();
            }
        }

        private void expect(String literal) {
            if (!text.startsWith(literal, index)) throw error("Expected " + literal);
            index += literal.length();
        }

        private Map<String, Object> readObject() {
            Map<String, Object> object = new LinkedHashMap<>();
            index++; // {
            skipWhitespace();
            if (!atEnd() && text.charAt(index) == '}') {
                index++;
                return object;
            }
            while (true) {
                skipWhitespace();
                if (atEnd() || text.charAt(index) != '"') throw error("Expected a member name");
                String key = readString();
                skipWhitespace();
                if (atEnd() || text.charAt(index) != ':') throw error("Expected ':'");
                index++;
                skipWhitespace();
                object.put(key, readValue());
                skipWhitespace();
                if (atEnd()) throw error("Unterminated object");
                char c = text.charAt(index++);
                if (c == '}') return object;
                if (c != ',') throw error("Expected ',' or '}'");
            }
        }

        private List<Object> readArray() {
            List<Object> array = new ArrayList<>();
            index++; // [
            skipWhitespace();
            if (!atEnd() && text.charAt(index) == ']') {
                index++;
                return array;
            }
            while (true) {
                skipWhitespace();
                array.add(readValue());
                skipWhitespace();
                if (atEnd()) throw error("Unterminated array");
                char c = text.charAt(index++);
                if (c == ']') return array;
                if (c != ',') throw error("Expected ',' or ']'");
            }
        }

        private String readString() {
            index++; // opening quote
            StringBuilder builder = new StringBuilder();
            while (true) {
                if (atEnd()) throw error("Unterminated string");
                char c = text.charAt(index++);
                if (c == '"') return builder.toString();
                if (c != '\\') {
                    builder.append(c);
                    continue;
                }
                if (atEnd()) throw error("Unterminated escape");
                char escaped = text.charAt(index++);
                switch (escaped) {
                    case '"': builder.append('"'); break;
                    case '\\': builder.append('\\'); break;
                    case '/': builder.append('/'); break;
                    case 'b': builder.append('\b'); break;
                    case 'f': builder.append('\f'); break;
                    case 'n': builder.append('\n'); break;
                    case 'r': builder.append('\r'); break;
                    case 't': builder.append('\t'); break;
                    case 'u':
                        if (index + 4 > text.length()) throw error("Truncated unicode escape");
                        builder.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                        index += 4;
                        break;
                    default: throw error("Unknown escape \\" + escaped);
                }
            }
        }

        private Double readNumber() {
            int start = index;
            while (index < text.length()) {
                char c = text.charAt(index);
                boolean part = (c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E';
                if (!part) break;
                index++;
            }
            if (start == index) throw error("Expected a value");
            try {
                return Double.valueOf(text.substring(start, index));
            } catch (NumberFormatException e) {
                throw error("Invalid number");
            }
        }
    }
}
