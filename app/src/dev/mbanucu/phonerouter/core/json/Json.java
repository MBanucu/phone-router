package dev.mbanucu.phonerouter.core.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Zero-dependency JSON reader and writer for small registry documents. */
public final class Json {
  public static final int MAX_DEPTH = 64;

  private Json() {}

  public static Object parse(String text) {
    if (text == null) {
      throw new JsonException("JSON text must not be null");
    }
    Parser parser = new Parser(text);
    Object value = parser.parseValue(0);
    parser.skipWhitespace();
    if (!parser.atEnd()) {
      throw parser.error("unexpected trailing content");
    }
    return value;
  }

  public static String stringify(Object value) {
    StringBuilder out = new StringBuilder();
    writeValue(value, out);
    return out.toString();
  }

  private static void writeValue(Object value, StringBuilder out) {
    if (value == null) {
      out.append("null");
    } else if (value instanceof String) {
      writeString((String) value, out);
    } else if (value instanceof Boolean) {
      out.append(value);
    } else if (value instanceof Number) {
      writeNumber((Number) value, out);
    } else if (value instanceof Map) {
      writeObject((Map<?, ?>) value, out);
    } else if (value instanceof List) {
      writeArray((List<?>) value, out);
    } else {
      throw new IllegalArgumentException("unsupported JSON value: " + value.getClass().getName());
    }
  }

  private static void writeNumber(Number value, StringBuilder out) {
    double asDouble = value.doubleValue();
    if (Double.isNaN(asDouble) || Double.isInfinite(asDouble)) {
      throw new IllegalArgumentException("JSON numbers must be finite: " + value);
    }
    out.append(value);
  }

  private static void writeObject(Map<?, ?> object, StringBuilder out) {
    out.append('{');
    boolean first = true;
    for (Map.Entry<?, ?> entry : object.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalArgumentException("JSON object keys must be strings");
      }
      if (!first) {
        out.append(',');
      }
      first = false;
      writeString((String) entry.getKey(), out);
      out.append(':');
      writeValue(entry.getValue(), out);
    }
    out.append('}');
  }

  private static void writeArray(List<?> array, StringBuilder out) {
    out.append('[');
    for (int i = 0; i < array.size(); i++) {
      if (i > 0) {
        out.append(',');
      }
      writeValue(array.get(i), out);
    }
    out.append(']');
  }

  private static void writeString(String text, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"':
          out.append("\\\"");
          break;
        case '\\':
          out.append("\\\\");
          break;
        case '\b':
          out.append("\\b");
          break;
        case '\f':
          out.append("\\f");
          break;
        case '\n':
          out.append("\\n");
          break;
        case '\r':
          out.append("\\r");
          break;
        case '\t':
          out.append("\\t");
          break;
        default:
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
      }
    }
    out.append('"');
  }

  private static final class Parser {
    private final String text;
    private int index;

    Parser(String text) {
      this.text = text;
    }

    Object parseValue(int depth) {
      skipWhitespace();
      if (atEnd()) {
        throw error("expected value");
      }
      char c = text.charAt(index);
      switch (c) {
        case '{':
          return parseObject(depth + 1);
        case '[':
          return parseArray(depth + 1);
        case '"':
          return parseString();
        case 't':
          return parseLiteral("true", Boolean.TRUE);
        case 'f':
          return parseLiteral("false", Boolean.FALSE);
        case 'n':
          return parseLiteral("null", null);
        default:
          if (c == '-' || isDigit(c)) {
            return parseNumber();
          }
          throw error("unexpected character '" + c + "'");
      }
    }

    private Map<String, Object> parseObject(int depth) {
      requireDepth(depth);
      expect('{');
      Map<String, Object> object = new LinkedHashMap<>();
      skipWhitespace();
      if (peek('}')) {
        index++;
        return object;
      }
      while (true) {
        skipWhitespace();
        if (!peek('"')) {
          throw error("expected object key");
        }
        String key = parseString();
        skipWhitespace();
        expect(':');
        Object value = parseValue(depth);
        object.put(key, value);
        skipWhitespace();
        if (peek(',')) {
          index++;
          continue;
        }
        expect('}');
        return object;
      }
    }

    private List<Object> parseArray(int depth) {
      requireDepth(depth);
      expect('[');
      List<Object> array = new ArrayList<>();
      skipWhitespace();
      if (peek(']')) {
        index++;
        return array;
      }
      while (true) {
        array.add(parseValue(depth));
        skipWhitespace();
        if (peek(',')) {
          index++;
          continue;
        }
        expect(']');
        return array;
      }
    }

    private void requireDepth(int depth) {
      if (depth > MAX_DEPTH) {
        throw error("JSON nesting too deep (max " + MAX_DEPTH + ")");
      }
    }

    private String parseString() {
      expect('"');
      StringBuilder out = new StringBuilder();
      while (true) {
        if (atEnd()) {
          throw error("unterminated string");
        }
        char c = text.charAt(index++);
        if (c == '"') {
          return out.toString();
        }
        if (c != '\\') {
          if (c < 0x20) {
            throw error("control character in string");
          }
          out.append(c);
          continue;
        }
        if (atEnd()) {
          throw error("unterminated escape");
        }
        char escaped = text.charAt(index++);
        switch (escaped) {
          case '"':
            out.append('"');
            break;
          case '\\':
            out.append('\\');
            break;
          case '/':
            out.append('/');
            break;
          case 'b':
            out.append('\b');
            break;
          case 'f':
            out.append('\f');
            break;
          case 'n':
            out.append('\n');
            break;
          case 'r':
            out.append('\r');
            break;
          case 't':
            out.append('\t');
            break;
          case 'u':
            out.append(parseUnicodeEscape());
            break;
          default:
            throw error("invalid escape '\\" + escaped + "'");
        }
      }
    }

    private char parseUnicodeEscape() {
      if (index + 4 > text.length()) {
        throw error("incomplete unicode escape");
      }
      String hex = text.substring(index, index + 4);
      index += 4;
      try {
        return (char) Integer.parseInt(hex, 16);
      } catch (NumberFormatException e) {
        throw error("invalid unicode escape: " + hex);
      }
    }

    private Object parseNumber() {
      int start = index;
      if (peek('-')) {
        index++;
      }
      consumeDigits();
      boolean fractional = false;
      if (peek('.')) {
        fractional = true;
        index++;
        consumeDigits();
      }
      if (peek('e') || peek('E')) {
        fractional = true;
        index++;
        if (peek('+') || peek('-')) {
          index++;
        }
        consumeDigits();
      }
      String literal = text.substring(start, index);
      try {
        if (fractional) {
          return Double.valueOf(literal);
        }
        return Long.valueOf(literal);
      } catch (NumberFormatException e) {
        throw error("invalid number: " + literal);
      }
    }

    private void consumeDigits() {
      int start = index;
      while (!atEnd() && isDigit(text.charAt(index))) {
        index++;
      }
      if (index == start) {
        throw error("invalid number");
      }
    }

    private Object parseLiteral(String literal, Object value) {
      if (!text.startsWith(literal, index)) {
        throw error("expected " + literal);
      }
      index += literal.length();
      return value;
    }

    private void expect(char expected) {
      if (atEnd() || text.charAt(index) != expected) {
        throw error("expected '" + expected + "'");
      }
      index++;
    }

    private boolean peek(char expected) {
      return !atEnd() && text.charAt(index) == expected;
    }

    private static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }

    void skipWhitespace() {
      while (!atEnd()) {
        char c = text.charAt(index);
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
          index++;
        } else {
          return;
        }
      }
    }

    boolean atEnd() {
      return index >= text.length();
    }

    JsonException error(String message) {
      return new JsonException(message + " at position " + index);
    }
  }
}
