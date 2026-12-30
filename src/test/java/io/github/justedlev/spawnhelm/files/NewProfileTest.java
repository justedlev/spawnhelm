package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NewProfileTest {

    @TempDir
    Path directory;

    private Path options;

    @BeforeEach
    void setUp() throws IOException {
        ForgeFilesTest.install(directory, "net/minecraftforge/forge/1.20.1-47.4.32");
        options = directory.resolve("user_jvm_args.txt");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                    "''                                        | 1024 | 2048",
                    "# -Xmx4G                                  | 1024 | 2048",
                    "-Xmx4G                                    | 1024 | 4096",
                    "-Xms3g                                    | 3072 | 3072",
                    "-Xms2500M -XX:+UseG1GC -Xmx6G # -Xmx9G    | 2500 | 6144",
                    "-Xmx2G -Xmx8388608k                       | 1024 | 8192",
                    "\"-Xmx1073741824\" -Xms1G                 | 1024 | 1024",
                    "-XX:InitialHeapSize=1g -XX:MaxHeapSize=3g | 1024 | 3072",
                    "-Xmx100M                                  | 512  | 512",
                    "-Xmx999999999999999T                      | 1024 | 2147483647"}
    )
    void takesOverMemory(String text, int min, int max) throws Exception {
        Files.writeString(options, "# Xmx and Xms\n" + text + "\n");
        ServerProfile profile = NewProfile.create("A", directory.resolve("run.sh"));
        assertMemory(min, max, profile);
        profile.validate();
    }

    @ParameterizedTest
    @ValueSource(strings = {"run.sh", "run.bat"})
    void changesOnlyMemory(String script) throws Exception {
        Files.writeString(options, "-Xms3G -Xmx4G");
        ServerProfile profile = NewProfile.create("A", directory.resolve("other/..").resolve(script));
        ServerProfile expected = new ServerProfile(
                profile.id(),
                "A",
                directory.toString(),
                script,
                3072,
                4096,
                "",
                "",
                "",
                false,
                false,
                false
        );
        assertEquals(expected, profile);
    }

    @Test
    void ignoresOptionsOfForgeForJar() throws Exception {
        Files.writeString(options, "-Xms3G -Xmx4G");
        assertMemory(1024, 2048, NewProfile.create("A", directory.resolve("server.jar")));
    }

    @Test
    void usesDefaultsWithoutOptions() throws Exception {
        Files.delete(options);
        assertMemory(1024, 2048, NewProfile.create("A", directory.resolve("run.sh")));
        // The server can also be missing. Only its start needs the files.
        assertMemory(1024, 2048, NewProfile.create("A", directory.resolve("missing/run.sh")));
    }

    @Test
    void usesDefaultsIfOptionsCannotBeRead() throws Exception {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        assumeFalse("root".equals(System.getProperty("user.name")), "Permissions do not stop root");
        Files.writeString(options, "-Xms3G -Xmx4G");
        Files.setPosixFilePermissions(options, PosixFilePermissions.fromString("-wx------"));
        assertThrows(IOException.class, () -> ForgeFiles.memory(directory));
        assertMemory(1024, 2048, NewProfile.create("A", directory.resolve("run.sh")));
    }

    private static void assertMemory(int min, int max, ServerProfile profile) {
        assertEquals(List.of(min, max), List.of(profile.minRamMb(), profile.maxRamMb()));
    }
}
