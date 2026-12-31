#!/usr/bin/env bash
# Updates an installed copy of Spawnhelm from inside, as the button in the window does, and checks which version starts
# by itself afterwards. Only for the workflow: it changes the installation and closes the application.
# Usage: packaging/test-update.sh <folder of the application> <file with the new version> <new version>
#            <list of servers> <log file> updated|failed|refused
# - updated: the new version starts.
# - failed: the installer fails after the application has ended, so the current version starts again.
# - refused: nothing is installed, and the application does not end because of the update.
set -euo pipefail

folder="$1" file="$2" version="$3" servers="$4" log="$5" expected="$6"
project="$(cd "$(dirname "$0")/.." && pwd)"
windows=false
if [ "${OS:-}" = Windows_NT ]; then
    windows=true
    folder="$(cygpath -u "$folder")" servers="$(cygpath -u "$servers")" log="$(cygpath -u "$log")"
fi

# Java on Windows does not know the paths of Git Bash.
native() {
    if $windows; then cygpath -m "$1"; else realpath "$1"; fi
}

fail() {
    echo "::error::$1" >&2
    tail -n 50 "$log" >&2 || true
    exit 1
}

# Waits until a command succeeds.
# Usage: await <seconds> <error message> <command>...
await() {
    local end=$((SECONDS + $1)) message="$2"
    shift 2
    until "$@"; do
        [ "$SECONDS" -lt "$end" ] || fail "$message"
        sleep 0.2
    done
}

starts() {
    if [ -e "$log" ]; then grep -c ' started, Java ' "$log" || true; else echo 0; fi
}

has_new_start() {
    [ "$(starts)" -gt "$before" ]
}

# Only programs from the folder of the application.
close() {
    if $windows; then
        FOLDER="$(cygpath -w "$folder")\\" powershell.exe -NoProfile -Command \
            'Get-Process | Where-Object { $_.Path -and $_.Path.StartsWith($env:FOLDER) } | Stop-Process -Force'
    else
        local program
        for program in /proc/[0-9]*; do
            case "$(readlink "$program/exe" || true)" in
                "$folder"/*) kill "${program#/proc/}" || true ;;
            esac
        done
    fi
}

# The package belongs to the administrator on Linux.
change() {
    if [ -w "$folder" ]; then "$@"; else sudo "$@"; fi
}

if $windows; then
    app="$folder/app" launcher="$folder/Spawnhelm.exe"
else
    app="$folder/lib/app" launcher="$folder/bin/Spawnhelm"
fi
before="$(starts)"
list="$(cksum < "$servers")"
current="$(basename "$app"/spawnhelm-*.jar .jar)"
current="${current#spawnhelm-}"
work="$(mktemp -d)"
trap 'close; rm -rf "$work"' EXIT

# The launcher starts another class once, with the same Java and the same settings as the application.
cp "$app/Spawnhelm.cfg" "$work/original.cfg"
sed -e 's/\r$//' -e "s|^app\.mainclass=.*|app.classpath=$(native "$project/target/test-classes")\n\
app.mainclass=io.github.justedlev.spawnhelm.update.InstalledUpdate|" "$work/original.cfg" > "$work/test.cfg"
grep -q InstalledUpdate "$work/test.cfg" || fail 'The settings of the launcher have another format'
change cp "$work/test.cfg" "$app/Spawnhelm.cfg"
"$launcher" "$(native "$file")" "$version" "$(native "$work")" &
await 60 'The launcher did not start the test' test -e "$work/started"
change cp "$work/original.cfg" "$app/Spawnhelm.cfg"
touch "$work/restored"

await 300 'The update did not finish' test -e "$work/result"
result="$(cat "$work/result")"
echo "Result: $result"
if [ "$expected" = refused ]; then
    case "$result" in
        *error.update.refused*) ;;
        *) fail 'The update was not refused' ;;
    esac
    sleep 3
    if has_new_start; then fail 'The application was started again'; fi
else
    [ "$result" = updated ] || fail 'The update failed'
    await 300 'The application did not start again' has_new_start
    [ "$expected" = failed ] && version="$current"
    grep ' started, Java ' "$log" | tail -n 1 | grep -F "Spawnhelm $version started" ||
        fail "The last start was not version $version"
    # Old versions are deleted shortly after the start.
    sleep 10
fi
[ "$(cksum < "$servers")" = "$list" ] || fail 'The update changed the list of servers'
