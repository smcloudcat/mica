package com.mica.browser.i18n;

import com.mica.browser.R;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntFunction;

import javax.xml.parsers.DocumentBuilderFactory;

/** Real XML strings for JVM presentation tests, without Android Resources. */
public final class TestStrings {
    public static final IntFunction<String> ZH = load("values");
    public static final IntFunction<String> EN = load("values-en");

    private TestStrings() {}

    private static String unescape(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 == raw.length()) {
                out.append(c);
                continue;
            }
            char escaped = raw.charAt(++i);
            switch (escaped) {
                case 'n': out.append('\n'); break;
                case 't': out.append('\t'); break;
                case 'r': out.append('\r'); break;
                case 'u':
                    if (i + 4 >= raw.length()) throw new AssertionError("Incomplete Unicode escape");
                    out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                    i += 4;
                    break;
                default: out.append(escaped);
            }
        }
        return out.toString();
    }

    private static IntFunction<String> load(String folder) {
        try {
            File file = new File("src/main/res/" + folder + "/strings.xml");
            if (!file.isFile()) file = new File("app/src/main/res/" + folder + "/strings.xml");
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            NodeList nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string");
            Map<Integer, String> strings = new HashMap<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                Element item = (Element) nodes.item(i);
                Field field = R.string.class.getField(item.getAttribute("name"));
                String text = unescape(item.getTextContent());
                strings.put(field.getInt(null), text);
            }
            return id -> {
                String value = strings.get(id);
                if (value == null) throw new AssertionError("Missing " + folder + " string ID " + id);
                return value;
            };
        } catch (Exception e) {
            throw new AssertionError("Cannot load " + folder + " test strings", e);
        }
    }
}
