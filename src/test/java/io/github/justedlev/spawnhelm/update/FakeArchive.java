package io.github.justedlev.spawnhelm.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Creates archives like those of the portable versions, and also damaged and malicious ones.
 */
final class FakeArchive {

    private final Map<String, byte[]> files = new LinkedHashMap<>();

    /**
     * A small version with everything that a real one needs. The Java in it is a script that prints the version, which
     * only works on Linux.
     */
    static FakeArchive version(String version, boolean windows) {
        String prefix = windows ? "" : "lib/";
        String separator = windows ? "\\" : "/";
        FakeArchive archive = new FakeArchive()
                .add(prefix + "app/Spawnhelm.cfg", """
                        [Application]
                        app.classpath=$APPDIR%1$sspawnhelm-%2$s.jar
                        app.mainclass=example.Main
                        app.classpath=$APPDIR%1$slib%1$sshared.jar

                        [JavaOptions]
                        java-options=-Djpackage.app-version=%2$s
                        java-options=-Dspawnhelm.portable=$ROOTDIR
                        """.formatted(separator, version))
                .add(prefix + "app/spawnhelm-" + version + ".jar", "jar " + version)
                .add(prefix + "app/lib/shared.jar", "shared " + version)
                .add(prefix + "runtime/bin/" + (windows ? "java.exe" : "java"), "#!/bin/sh\necho " + version + "\n")
                .add(prefix + "runtime/lib/modules", "modules " + version)
                .add(windows ? "Spawnhelm.exe" : "bin/Spawnhelm", "launcher " + version);
        String list = prefix + "app/" + PortableFolder.LIST;
        return archive.add(
                list,
                archive.files.keySet().stream()
                        .map(name -> name.substring("Spawnhelm/".length()))
                        .collect(Collectors.joining("\n", "", "\n" + list + "\n"))
        );
    }

    FakeArchive add(String name, String content) {
        return addExactly("Spawnhelm/" + name, content);
    }

    FakeArchive addExactly(String name, String content) {
        files.put(name, content.getBytes(StandardCharsets.UTF_8));
        return this;
    }

    FakeArchive remove(String name) {
        files.remove("Spawnhelm/" + name);
        return this;
    }

    /**
     * What a user gets by extracting the archive.
     */
    void extract(Path folder) throws IOException {
        for (var file : files.entrySet()) {
            Path target = folder.resolve(file.getKey().substring("Spawnhelm/".length()));
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
    }

    Path write(Path target, boolean zip) throws IOException {
        try (OutputStream output = Files.newOutputStream(target)) {
            output.write(bytes(zip));
        }
        return target;
    }

    byte[] bytes(boolean zip) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        if (zip) {
            try (ZipOutputStream archive = new ZipOutputStream(content)) {
                for (var file : files.entrySet()) {
                    archive.putNextEntry(new ZipEntry(file.getKey()));
                    archive.write(file.getValue());
                }
            }
        } else {
            try (OutputStream archive = new GZIPOutputStream(content)) {
                archive.write(tar("Spawnhelm/", '5', "", new byte[0]));
                for (var file : files.entrySet()) {
                    archive.write(tar(file.getKey(), '0', "", file.getValue()));
                }
                archive.write(new byte[1024]);
            }
        }
        return content.toByteArray();
    }

    /**
     * One entry of a tar file.
     */
    static byte[] tar(String name, char type, String link, byte[] content) {
        ByteArrayOutputStream entry = new ByteArrayOutputStream();
        byte[] longName = name.getBytes(StandardCharsets.UTF_8);
        if (longName.length > 100) {
            entry.writeBytes(tar("././@LongLink", 'L', "", (name + "\0").getBytes(StandardCharsets.UTF_8)));
        }
        byte[] header = new byte[512];
        put(header, 0, name.substring(0, Math.min(100, name.length())));
        put(header, 100, name.endsWith("/java") ? "0000755" : "0000644");
        put(header, 124, "%011o".formatted(content.length));
        header[156] = (byte) type;
        put(header, 157, link);
        put(header, 257, "ustar  ");
        entry.writeBytes(header);
        entry.writeBytes(content);
        entry.writeBytes(new byte[(512 - content.length % 512) % 512]);
        return entry.toByteArray();
    }

    private static void put(byte[] header, int offset, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, offset, bytes.length);
    }
}
