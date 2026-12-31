package io.github.justedlev.spawnhelm.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PackageTypeTest {

    /**
     * The names of the files that jpackage and {@code packaging/build-installer.sh} have created for version 1.2.1.
     */
    @ParameterizedTest
    @CsvSource({
            "exe, Spawnhelm-1.2.1.exe",
            "deb, spawnhelm_1.2.1_amd64.deb",
            "rpm, spawnhelm-1.2.1-1.x86_64.rpm",
            "zip, Spawnhelm-1.2.1-portable-windows.zip",
            "tar.gz, Spawnhelm-1.2.1-portable-linux.tar.gz"
    })
    void namesFileOfRelease(String code, String name) {
        assertEquals(name, PackageType.of(code).orElseThrow().fileName("1.2.1"));
    }

    @Test
    void ignoresUnknownPackages() {
        assertEquals(Optional.empty(), PackageType.of("msi"));
    }

    /**
     * Tests run like a development build, which only gets a link.
     */
    @Test
    void developmentBuildIsNotInstalled() {
        assertEquals(Optional.empty(), InstalledCopy.current());
    }
}
