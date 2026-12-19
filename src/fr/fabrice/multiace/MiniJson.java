package fr.fabrice.multiace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mini parseur JSON sans dépendance (objets, tableaux, chaînes, nombres,
 * booléens, null), suffisant pour les réponses Moonraker et testable
 * hors ligne. Les nombres sont rendus en Double, les objets en
 * Map&lt;String, Object&gt;, les tableaux en List&lt;Object&gt;.
 */
final class MiniJson {

    private final String text;
    private int pos;

    private MiniJson(String text) {
        this.text = text == null ? "" : text;
    }

    static Object parse(String text) {
        MiniJson parser = new MiniJson(text);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (parser.pos != parser.text.length()) {
            throw new IllegalArgumentException(I18n.t("JSON: contenu en trop à ") + parser.pos);
        }
        return value;
    }

    private Object parseValue() {
        skipWhitespace();
        if (pos >= text.length()) {
            throw new IllegalArgumentException(I18n.t("JSON vide"));
        }
        char c = text.charAt(pos);
        if (c == '{') {
            return parseObject();
        }
        if (c == '[') {
            return parseArray();
        }
        if (c == '"') {
            return parseString();
        }
        if (c == 't') {
            expect("true");
            return Boolean.TRUE;
        }
        if (c == 'f') {
            expect("false");
            return Boolean.FALSE;
        }
        if (c == 'n') {
            expect("null");
            return null;
        }
        return parseNumber();
    }

    private Map<String, Object> parseObject() {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // {
        skipWhitespace();
        if (consume('}')) {
            return map;
        }
        while (true) {
            skipWhitespace();
            String key = parseString();
            skipWhitespace();
            if (!consume(':')) {
                throw new IllegalArgumentException("JSON: ':' attendu à " + pos);
            }
            map.put(key, parseValue());
            skipWhitespace();
            if (consume('}')) {
                return map;
            }
            if (!consume(',')) {
                throw new IllegalArgumentException("JSON: ',' attendu à " + pos);
            }
        }
    }

    private List<Object> parseArray() {
        List<Object> list = new ArrayList<>();
        pos++; // [
        skipWhitespace();
        if (consume(']')) {
            return list;
        }
        while (true) {
            list.add(parseValue());
            skipWhitespace();
            if (consume(']')) {
                return list;
            }
            if (!consume(',')) {
                throw new IllegalArgumentException("JSON: ',' attendu à " + pos);
            }
        }
    }

    private String parseString() {
        if (!consume('"')) {
            throw new IllegalArgumentException(I18n.t("JSON: chaîne attendue à ") + pos);
        }
        StringBuilder sb = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                if (pos >= text.length()) {
                    break;
                }
                char esc = text.charAt(pos++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (pos + 4 > text.length()) {
                            throw new IllegalArgumentException("JSON: \\u incomplet");
                        }
                        sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        pos += 4;
                        break;
                    default:
                        throw new IllegalArgumentException("JSON: échappement \\" + esc);
                }
            } else {
                sb.append(c);
            }
        }
        throw new IllegalArgumentException("JSON: chaîne non terminée");
    }

    private Double parseNumber() {
        int start = pos;
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.'
                    || c == 'e' || c == 'E') {
                pos++;
            } else {
                break;
            }
        }
        if (start == pos) {
            throw new IllegalArgumentException("JSON: valeur inattendue à " + pos);
        }
        return Double.valueOf(text.substring(start, pos));
    }

    private void expect(String literal) {
        if (!text.regionMatches(pos, literal, 0, literal.length())) {
            throw new IllegalArgumentException("JSON: " + literal + " attendu à " + pos);
        }
        pos += literal.length();
    }

    private boolean consume(char c) {
        if (pos < text.length() && text.charAt(pos) == c) {
            pos++;
            return true;
        }
        return false;
    }

    private void skipWhitespace() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                pos++;
            } else {
                break;
            }
        }
    }
}
