# Rename Spawnkeeper to Spawnhelm

Status: approved on December 27, 2026.

## Why

An iOS application with the name Spawnkeeper manages game servers through AMP. It was released on November 5, 2026,
before our first release on December 24, and its owner uses spawnkeeper.com. Two server managers with one name would be
confused. Few people use ours so far, and `develop` contains only the code of v1.2.0, so renaming is cheapest now.

## Goals

- The application, its packages, its documentation, and its code use only the new name, except where the old one is
  needed for compatibility.
- A user of v1.2.0 or earlier installs the new version and finds the same servers, settings, and backups.
- The new version replaces the installed old one.

## Not in this change

- Other places for the data (#216), the update from inside the application (#210), and other work on v1.3.0.
- A new icon.
- Changes to `backup/v1.3.0-work` or to other worktrees.
- Moving server folders. They can be large, and start scripts and other programs can refer to them.

A failure would be: an empty list of servers after the update, or a changed or deleted world.

## Approaches

1. **Rename everything now, from the clean `develop`.** Chosen by the user. There is one name everywhere, and only the
   data of v1.2.0 and earlier has to be moved. Work from `backup/v1.3.0-work` will conflict when it is brought back.
2. **Rename only what users see.** No data to move, but the old name stays in the code and in home folders for good.
3. **Rename after v1.3.0.** The updater of that version would look for files with the old name in every later release.

## Names

| What | Old | New |
|---|---|---|
| Application, window, launcher | `Spawnkeeper` | `Spawnhelm` |
| Java package | `io.github.justedlev.spawnkeeper` | `io.github.justedlev.spawnhelm` |
| Main classes | `SpawnkeeperLauncher`, `SpawnkeeperApplication` | `SpawnhelmLauncher`, `SpawnhelmApplication` |
| Maven artifact, Linux package | `spawnkeeper` | `spawnhelm` |
| Data of the installed version | `~/.spawnkeeper` | `~/.spawnhelm` |
| Default folder for new servers | `~/Spawnkeeper` | `~/Spawnhelm` |
| Technical settings | `spawnkeeper.properties` | `spawnhelm.properties` |
| Lock and log files | `spawnkeeper.lock`, `spawnkeeper.N.log` | `spawnhelm.lock`, `spawnhelm.N.log` |
| Settings in an exported server | `spawnkeeper-server.json` | `spawnhelm-server.json` |
| Repository | `justedlev/spawnkeeper` | `justedlev/spawnhelm` |

System properties, temporary files, user agents, and texts in both languages follow the same pattern.

These keep the old name: `CHANGELOG.md`, which release-please owns, links to old pull requests, and the compatibility
code below. `--win-upgrade-uuid` does not change.

## Data of older versions

The move runs once at the start, before the configuration is read and before the log opens, because both use the data
folder. The error, if there is one, is shown in the window later, as other start errors are.

- **Only the old folder exists:** check through its lock that no old version is running, then rename the folder in one
  step. Nothing is copied, so an interruption cannot leave half of the data. On Windows, the lock has to be released
  before the rename, because an open file blocks it.
- **Both exist, and the new one has `servers.json`:** use the new one and leave the old one alone.
- **Both exist, and only the old one has `servers.json`:** stop with an error that names both folders.
- **The old version is running, or the rename fails:** stop with an error. Never show an empty list.
- **`spawnkeeper.properties` in the data folder:** rename it if `spawnhelm.properties` does not exist. This is a separate
  step that also runs on later starts, so an interruption is harmless. It also covers the portable version, whose users
  move the `data` folder to the new version themselves.
- **Old log and lock files** stay in the folder. They are harmless.

Servers in `~/Spawnkeeper` stay there, because their full paths are in `servers.json`. That folder stays in the list of
protected folders, so it can never be deleted as a server.

Exported servers with `spawnkeeper-server.json` can still be imported. New exports use the new name, so v1.2.0 cannot
import them. Unfinished `.spawnkeeper-*` files that an old version left in server folders are still recognized wherever
the current code cleans them up.

## Installers

- **Windows:** the same upgrade UUID, so the new version replaces the old one. It is installed in the folder `Spawnhelm`.
- **`.deb`:** a changed `control` template with `Conflicts: spawnkeeper` and `Replaces: spawnkeeper`.
- **`.rpm`:** a changed `spec` template with `Obsoletes: spawnkeeper` below the version of this release.

The included Java moves with the installation folder. Start scripts that users created contain its full path, so they
have to be created again. The same applies to a server for which the user has chosen that Java by hand. The user guide
says so, and the pull request text does too.

## Checks

- Unit tests for each case in "Data of older versions", for the import of an old archive, and for the protected folder.
- `./mvnw -B verify` on Linux and Windows.
- CI installs v1.2.0 for `.exe`, `.deb`, and `.rpm`, creates data in `~/.spawnkeeper`, installs the new version over it,
  and checks that the old package is gone, that the application starts, and that the list was moved.
- A search for `spawnkeeper` in any case finds only the exceptions named above.
- By hand: the window, the About dialog, and the error of the move in English and Russian, and new screenshots for the
  documentation.

## Order

1. One pull request into `develop` with everything except the repository name. Its links already use the new address, so
   it is merged directly before or after step 2.
2. Rename the repository on GitHub, only after separate approval by the owner. GitHub redirects the old address, and the
   release check of v1.2.0 follows redirects. Nobody may create a new `justedlev/spawnkeeper`, because that would end
   the redirect.
3. Check that the old release address still answers, and update the git remotes of the local copies.

The pull request title is `feat: rename Spawnkeeper to Spawnhelm`.

## Left to the implementer

Names of new classes and text keys, the split into commits, and how the changed package templates are created, as long as
the build stops if a new JDK changes them.
