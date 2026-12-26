package io.github.justedlev.spawnkeeper.update;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.Optional;
import java.util.stream.Stream;

/**
 * The files of a release. Each copy of Spawnkeeper is updated with the type it was installed from.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum PackageType {

    EXE("exe", "Spawnkeeper-%s.exe"),
    DEB("deb", "spawnkeeper_%s_amd64.deb"),
    RPM("rpm", "spawnkeeper-%s-1.x86_64.rpm"),
    ZIP("zip", "Spawnkeeper-%s-portable-windows.zip"),
    TAR_GZ("tar.gz", "Spawnkeeper-%s-portable-linux.tar.gz");

    /**
     * The name that {@code packaging/build-installer.sh} uses.
     */
    private final String id;
    private final String fileName;

    static Optional<PackageType> of(String id) {
        return Stream.of(values())
                .filter(type -> type.id.equals(id))
                .findFirst();
    }

    /**
     * The name of the file in the release of this version, which the packaging tools decide.
     */
    public String fileName(String version) {
        return String.format(fileName, version);
    }

    public boolean isPortable() {
        return this == ZIP || this == TAR_GZ;
    }

    boolean isWindows() {
        return this == EXE || this == ZIP;
    }
}
