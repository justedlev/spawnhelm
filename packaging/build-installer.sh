#!/usr/bin/env bash
# Builds an installer or a portable archive for the current operating system with the Java runtime included.
# Usage: packaging/build-installer.sh deb|rpm|exe|zip|tar.gz
# The portable archives are zip for Windows and tar.gz for Linux.
set -euo pipefail

type="${1:?Usage: $0 deb|rpm|exe|zip|tar.gz}"
case "$type" in
    deb | rpm | exe | zip | tar.gz) ;;
    *) echo "Unknown type: $type" >&2; exit 1 ;;
esac
cd "$(dirname "$0")/.."

./mvnw -B clean package
version="$(sed -n 's:^    <version>\(.*\)</version>.*:\1:p' pom.xml | head -n 1 | tr -d '\r')"

input=target/installer-input
mkdir -p "$input"
cp "target/spawnhelm-$version.jar" LICENSE NOTICE "$input"
cp -r licenses "$input/licenses"
cp -r target/lib "$input/lib"

# The runtime also starts the Minecraft servers. It therefore contains more modules than Spawnhelm needs, and
# keeps the "java" program, which jpackage removes unless --jlink-options is set.
modules=java.se,jdk.accessibility,jdk.attach,jdk.charsets,jdk.crypto.cryptoki,jdk.dynalink,jdk.httpserver
modules+=,jdk.incubator.vector,jdk.jfr,jdk.localedata,jdk.management,jdk.management.agent,jdk.naming.dns,jdk.net
modules+=,jdk.nio.mapmode,jdk.security.auth,jdk.unsupported,jdk.unsupported.desktop,jdk.xml.dom,jdk.zipfs

options=(
    --name Spawnhelm
    --app-version "$version"
    --description "Minecraft server manager"
    --vendor justedlev
    --input "$input"
    --main-jar "spawnhelm-$version.jar"
    --main-class io.github.justedlev.spawnhelm.SpawnhelmLauncher
    --java-options --enable-native-access=ALL-UNNAMED
    # Tells Spawnhelm which file of a release it can install as an update.
    --java-options "-Dspawnhelm.package=$type"
    --add-modules "$modules"
    --jlink-options "--strip-java-debug-attributes --no-man-pages --no-header-files"
)
case "$type" in
    exe | zip) options+=(--icon packaging/icon.ico) ;;
    *) options+=(--icon src/main/resources/gui/assets/icon.png) ;;
esac

if [ "$type" = zip ] || [ "$type" = tar.gz ]; then
    # The launcher replaces $ROOTDIR with the folder it is in. Without the other options, JavaFX and
    # JNA unpack their native libraries outside this folder.
    # shellcheck disable=SC2016
    options+=(
        --type app-image
        --dest target/portable
        --java-options '-Dspawnhelm.portable=$ROOTDIR'
        --java-options '-Djavafx.cachedir=$ROOTDIR/cache'
        --java-options '-Djna.tmpdir=$ROOTDIR/cache'
    )
elif [ "$type" = exe ]; then
    # jpackage uses the files in this folder instead of its own templates, if they have the right names.
    resources=target/installer-resources
    "$JAVA_HOME/bin/jimage" extract --dir "$resources/jdk" --include "**/main.wxs" "$JAVA_HOME/lib/modules"
    find "$resources/jdk" -name main.wxs -exec packaging/keep-data.sh {} "$resources/main.wxs" \;
    test -s "$resources/main.wxs"
    # The usual place for applications of one user. The data is in AppData/Local/Spawnhelm.
    # Without --verbose, jpackage does not show why WiX has failed.
    # The upgrade UUID must never change: Windows uses it to replace the previous version.
    options+=(
        --type exe
        --verbose
        --dest target/installer
        --resource-dir "$resources"
        --install-dir Programs/Spawnhelm
        --license-file LICENSE
        --win-per-user-install
        --win-dir-chooser
        --win-menu
        --win-shortcut
        --win-upgrade-uuid 9fd666f0-7cad-4c17-86ef-6852fea565d0
    )
else
    # JavaFX loads GTK at run time from inside its jar files, where jpackage does not look for dependencies.
    [ "$type" = rpm ] && gtk=gtk3 || gtk=libgtk-3-0
    # jpackage uses the files in this folder instead of its own templates, if they have the right names.
    resources=target/installer-resources
    [ "$type" = rpm ] && template=template.spec changed=spawnhelm.spec || template=template.control changed=control
    "$JAVA_HOME/bin/jimage" extract --dir "$resources/jdk" --include "**/$template" "$JAVA_HOME/lib/modules"
    find "$resources/jdk" -name "$template" \
        -exec packaging/change-package.sh "$type" {} "$resources/$changed" \;
    test -s "$resources/$changed"
    options+=(
        --type "$type"
        --dest target/installer
        --resource-dir "$resources"
        --license-file LICENSE
        --linux-package-name spawnhelm
        --linux-package-deps "$gtk"
        --linux-menu-group Game
        --linux-shortcut
    )
fi

"${JAVA_HOME:?Set JAVA_HOME to a JDK 25}/bin/jpackage" "${options[@]}"

# Puts a portable version into an archive.
# Usage: archive <folder with the application> <folder for the archive> <version>
archive() {
    mkdir -p "$2"
    # An update deletes the files in this list when the version is not used anymore, and nothing else.
    local app=app
    [ "$type" = tar.gz ] && app=lib/app
    : > "$1/Spawnhelm/$app/portable-files.txt"
    (cd "$1/Spawnhelm" && find . ! -type d | sed 's:^\./::' | sort) > "$1/files.txt"
    mv "$1/files.txt" "$1/Spawnhelm/$app/portable-files.txt"
    case "$type" in
        # The jar program creates zip files, and Git Bash has no zip program.
        zip) "$JAVA_HOME/bin/jar" --create --no-manifest \
            --file "$2/Spawnhelm-$3-portable-windows.zip" -C "$1" Spawnhelm ;;
        # USB drives often have a file system without links, so tar replaces the links in the runtime with copies.
        # PortableArchive reads this format.
        tar.gz) tar --format=gnu -czhf "$2/Spawnhelm-$3-portable-linux.tar.gz" --owner=0 --group=0 \
            -C "$1" Spawnhelm ;;
    esac
}

case "$type" in
    zip | tar.gz) archive target/portable target/installer "$version" ;;
esac

# Only for the test of an update: the same application as a newer version.
if [ -n "${UPDATE_TEST_VERSION:-}" ]; then
    packages=target/update-test
    case "$type" in
        zip | tar.gz) packages=target/update-test-portable ;;
    esac
    # Spawnhelm reads its own version from its jar file.
    printf 'Implementation-Version: %s\n' "$UPDATE_TEST_VERSION" > target/update-test.mf
    "$JAVA_HOME/bin/jar" --update --file "$input/spawnhelm-$version.jar" --manifest target/update-test.mf
    for i in "${!options[@]}"; do
        case "${options[i]}" in
            --app-version) options[i + 1]="$UPDATE_TEST_VERSION" ;;
            --dest) options[i + 1]="$packages" ;;
        esac
    done
    "$JAVA_HOME/bin/jpackage" "${options[@]}"
    case "$type" in
        zip | tar.gz) archive "$packages" target/update-test "$UPDATE_TEST_VERSION" ;;
    esac
fi
ls -l target/installer
