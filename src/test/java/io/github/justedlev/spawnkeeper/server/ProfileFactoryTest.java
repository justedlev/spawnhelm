package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.files.TestForge;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ProfileFactoryTest {

    @TempDir
    Path directory;

    @Test
    void describesNewServer() {
        Path folder = directory.toAbsolutePath().normalize();
        ServerProfile profile = ProfileFactory.create("A", directory.resolve("other/../server.jar"));
        assertEquals(
                new ServerProfile(
                        UUID.fromString(profile.id()).toString(), "A", folder.toString(), "server.jar", 1024, 2048,
                        "", "", "", false, false, false
                ), profile
        );
        assertNotEquals(profile.id(), ProfileFactory.create("A", directory.resolve("server.jar")).id());
    }

    @Test
    void usesDefaultMemoryIfFileCannotBeRead() throws Exception {
        Path options = Files.writeString(directory.resolve("user_jvm_args.txt"), "-Xms3G\n-Xmx4G\n");
        assertMemory(3072, 4096);
        assumeTrue(options.toFile().setReadable(false) && !Files.isReadable(options), "Needs file permissions");
        assertMemory(1024, 2048);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|', value = {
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
    void takesOverMemory(String options, int min, int max) throws Exception {
        TestForge.install(directory, "net/minecraftforge/forge/1.20.1-47.4.32");
        Files.writeString(directory.resolve("user_jvm_args.txt"), "# Xmx and Xms\n" + options + "\n");
        ServerProfile profile = ProfileFactory.create("A", directory.resolve("run.sh"));
        assertEquals(List.of(min, max), List.of(profile.minRamMb(), profile.maxRamMb()));
        profile.validate();
        // The file has no meaning for a server that starts from a .jar.
        assertEquals(2048, ProfileFactory.create("A", directory.resolve("server.jar")).maxRamMb());
    }

    private void assertMemory(int min, int max) {
        ServerProfile profile = ProfileFactory.create("A", directory.resolve("run.sh"));
        assertEquals(List.of(min, max), List.of(profile.minRamMb(), profile.maxRamMb()));
    }
}
