package io.github.justedlev.spawnkeeper.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Imitates the portable version, with the same folders as jpackage creates.
 */
public final class TestImage {

    private TestImage() {
    }

    /**
     * Creates the folder of the application, and returns its launcher.
     */
    public static Path create(Path root, String version, boolean windows) throws IOException {
        for (Map.Entry<String, String> file : files(version, windows).entrySet()) {
            Path path = root.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        return root.resolve(windows ? "Spawnkeeper.exe" : "bin/Spawnkeeper");
    }

    /**
     * Creates the archive that a release contains for Windows.
     */
    public static byte[] zip(String version) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(content)) {
            zip.putNextEntry(new ZipEntry("Spawnkeeper/"));
            for (Map.Entry<String, String> file : files(version, true).entrySet()) {
                zip.putNextEntry(new ZipEntry("Spawnkeeper/" + file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return content.toByteArray();
    }

    /**
     * Returns every file with its content, to find out what has changed.
     */
    static Map<String, String> contents(Path root) throws IOException {
        Map<String, String> contents = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                contents.put(root.relativize(file).toString().replace('\\', '/'), Files.readString(file));
            }
        }
        return contents;
    }

    static Map<String, String> files(String version, boolean windows) {
        String parent = windows ? "" : "lib/";
        String separator = windows ? "\\" : "/";
        // The real files have the line endings of their system.
        String configuration = String.join(
                windows ? "\r\n" : "\n", List.of(
                        "[Application]",
                        "app.classpath=$APPDIR" + separator + "spawnkeeper-" + version + ".jar",
                        "app.mainclass=io.github.justedlev.spawnkeeper.SpawnkeeperLauncher",
                        "app.classpath=$APPDIR" + separator + "lib" + separator + "library.jar",
                        "",
                        "[JavaOptions]",
                        "java-options=-Dspawnkeeper.portable=$ROOTDIR",
                        ""
                )
        );
        Map<String, String> files = new TreeMap<>();
        files.put(windows ? "Spawnkeeper.exe" : "bin/Spawnkeeper", "launcher " + version);
        files.put(parent + "app/Spawnkeeper.cfg", configuration);
        files.put(parent + "app/spawnkeeper-" + version + ".jar", "application " + version);
        files.put(parent + "app/lib/library.jar", "library " + version);
        files.put(parent + "app/LICENSE", "license");
        files.put(parent + "runtime/" + (windows ? "bin/jli.dll" : "lib/libjli.so"), "java " + version);
        files.put(parent + "runtime/release", "JAVA_VERSION=" + version);
        return files;
    }
}
