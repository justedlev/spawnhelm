package io.github.justedlev.spawnkeeper;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Turns the nested names of a YAML file into names with dots, such as {@code console.lines}.
 *
 * <p>It reads the file piece by piece, instead of as a tree, to notice names that appear twice. This also never follows
 * aliases, which could make a small file very large, and it ignores everything below a name that is not a section. The
 * library stops at 1000 levels. Its own size limit does not count everything, so the caller has to check the size.
 */
@RequiredArgsConstructor
final class YamlSettings {

    private static final YAMLFactory YAML = new YAMLFactory();

    /**
     * Whether a name can have other names below it.
     */
    private final Predicate<String> section;
    private final Properties values = new Properties();
    private final Set<String> found = new HashSet<>();
    private final Set<String> repeated = new TreeSet<>();

    /**
     * @param values   an empty text stands for something that cannot be a value, such as a list
     * @param repeated names that appear more than once, of which the values contain only the last one
     */
    record Result(Properties values, Set<String> repeated) {
    }

    /**
     * @param section whether a name with dots can have other names below it
     * @throws IOException if the text is not valid YAML or does not consist of names and values
     */
    static Result read(String text, Predicate<String> section) throws IOException {
        YamlSettings settings = new YamlSettings(section);
        try (YAMLParser parser = YAML.createParser(text)) {
            JsonToken start = parser.nextToken();
            if (start == JsonToken.START_OBJECT) {
                settings.readSection(parser, "");
            } else if (start != null && start != JsonToken.VALUE_NULL) {
                throw new IOException("No names");
            }
            if (parser.nextToken() != null) {
                throw new IOException("More than one document");
            }
        }
        return new Result(settings.values, settings.repeated);
    }

    private void readSection(YAMLParser parser, String prefix) throws IOException {
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String name = prefix + parser.currentName();
            JsonToken value = parser.nextToken();
            if (section.test(name) && value == JsonToken.START_OBJECT) {
                readSection(parser, name + ".");
            } else if (!section.test(name) || value != JsonToken.VALUE_NULL) {
                // A section is empty if all its lines are comments, which is not a mistake.
                add(name, parser);
            }
        }
    }

    private void add(String name, YAMLParser parser) throws IOException {
        if (!found.add(name)) {
            repeated.add(name);
        }
        values.setProperty(name, isValue(parser) ? parser.getText() : "");
        parser.skipChildren();
    }

    /**
     * The text of an alias is only its name.
     */
    private static boolean isValue(YAMLParser parser) {
        return switch (parser.currentToken()) {
            case VALUE_STRING -> !parser.isCurrentAlias();
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT, VALUE_TRUE, VALUE_FALSE -> true;
            default -> false;
        };
    }
}
