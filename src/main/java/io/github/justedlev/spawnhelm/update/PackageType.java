package io.github.justedlev.spawnhelm.update;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.Optional;
import java.util.stream.Stream;

/**
 * How Spawnhelm was installed. {@code packaging/build-installer.sh} puts the code into each package.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum PackageType {

    EXE("exe", "Spawnhelm-%s.exe"),
    DEB("deb", "spawnhelm_%s_amd64.deb"),
    RPM("rpm", "spawnhelm-%s-1.x86_64.rpm"),
    PORTABLE_WINDOWS("zip", "Spawnhelm-%s-portable-windows.zip"),
    PORTABLE_LINUX("tar.gz", "Spawnhelm-%s-portable-linux.tar.gz");

    private final String code;
    private final String fileName;

    static Optional<PackageType> of(String code) {
        return Stream.of(values())
                .filter(type -> type.code.equals(code))
                .findFirst();
    }

    /**
     * The name that the file of a version has in its release.
     */
    public String fileName(String version) {
        return fileName.formatted(version);
    }

    boolean isPortable() {
        return this == PORTABLE_WINDOWS || this == PORTABLE_LINUX;
    }

    boolean isWindows() {
        return this == EXE || this == PORTABLE_WINDOWS;
    }
}
