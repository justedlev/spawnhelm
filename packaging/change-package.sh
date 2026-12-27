#!/usr/bin/env bash
# Changes the template of a Linux package, so that the package replaces Spawnkeeper, as the application was called up to
# version 1.2.0.
# Usage: packaging/change-package.sh deb|rpm <template of the JDK> <changed file>
set -euo pipefail

case "${1:-}" in
    deb) lines='Conflicts: spawnkeeper\nReplaces: spawnkeeper' ;;
    # Not the version of this package: a build of 1.2.0 with the new name has to replace Spawnkeeper 1.2.0 too.
    rpm) lines='Obsoletes: spawnkeeper < 1.3.0' ;;
    *) echo "Usage: $0 deb|rpm <template of the JDK> <changed file>" >&2; exit 1 ;;
esac

anchor='Provides: APPLICATION_PACKAGE'
if [ "$(grep -cxF "$anchor" "$2")" -ne 1 ]; then
    echo "The template of this JDK is different: $anchor. Check what has changed in $2." >&2
    exit 1
fi
sed "s/^$anchor\$/&\n$lines/" "$2" > "$3"
