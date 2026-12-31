package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The file that tells the launcher of the portable version which Java and which libraries to start. Replacing this one
 * file changes the version, so there is no moment without a version that starts.
 *
 * <p>The launcher itself is not replaced. It is the one of the first version in the folder, and jpackage has not
 * changed the format for years. A file with something unknown in it is refused.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class LauncherConfig {

    private static final String ROOT = "$ROOTDIR";
    private static final String APPLICATION = "[Application]";
    private static final String RUNTIME = "app.runtime=";
    private static final String CLASS_PATH = "app.classpath=";
    private static final String MAIN_CLASS = "app.mainclass=";
    private static final String JAVA_OPTION = "java-options=";
    private static final Pattern KNOWN = Pattern.compile(
            "|\\[(Application|JavaOptions|ArgOptions)]|(app\\.(classpath|mainclass|runtime)|java-options)=.+"
    );

    private final List<String> lines;

    /**
     * Changes the file of a new version, so that the launcher in the root folder starts it.
     *
     * @param text    the file from the archive
     * @param version the folder of the new version, relative to the root folder
     * @param app     the folder of the libraries in it, such as {@code lib/app}
     * @param runtime the folder of the Java runtime in it, such as {@code lib/runtime}
     */
    static LauncherConfig relocate(String text, Path version, Path app, Path runtime) throws UserException {
        List<String> original = text.lines().map(String::strip).toList();
        boolean complete = original.contains(APPLICATION)
                && Stream.of(CLASS_PATH, MAIN_CLASS)
                .allMatch(key -> original.stream().anyMatch(line -> line.startsWith(key)));
        if (!complete || !original.stream().allMatch(line -> KNOWN.matcher(line).matches())
                || text.contains("$BINDIR")) {
            throw new UserException("error.update.format");
        }
        String newApp = ROOT + File.separator + version.resolve(app);
        List<String> lines = new ArrayList<>();
        for (String line : original) {
            if (!line.startsWith(RUNTIME)) {
                lines.add(line.replace("$APPDIR", newApp));
            }
            if (line.equals(APPLICATION)) {
                lines.add(RUNTIME + ROOT + File.separator + version.resolve(runtime));
            }
        }
        return new LauncherConfig(lines);
    }

    String text() {
        return String.join("\n", lines) + "\n";
    }

    /**
     * The command that the launcher would run, with the {@code java} program instead of its library.
     */
    List<String> command(Path root, String argument) {
        String program = File.separatorChar == '\\' ? "java.exe" : "java";
        Path java = Path.of(expanded(RUNTIME, root).getFirst(), "bin", program);
        return Stream.of(
                List.of(java.toString()),
                expanded(JAVA_OPTION, root),
                List.of(
                        "-classpath",
                        String.join(File.pathSeparator, expanded(CLASS_PATH, root)),
                        expanded(MAIN_CLASS, root).getFirst(),
                        argument
                )
        ).flatMap(List::stream).toList();
    }

    /**
     * The libraries that must exist.
     */
    List<Path> libraries(Path root) {
        return expanded(CLASS_PATH, root).stream().map(Path::of).toList();
    }

    private List<String> expanded(String key, Path root) {
        return lines.stream()
                .filter(line -> line.startsWith(key))
                .map(line -> line.substring(key.length()).replace(ROOT, root.toString()))
                .toList();
    }
}
