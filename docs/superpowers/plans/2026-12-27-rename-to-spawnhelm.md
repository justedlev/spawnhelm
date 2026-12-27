# Rename Spawnkeeper to Spawnhelm: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The application is called Spawnhelm everywhere, and users of Spawnkeeper 1.2.0 and earlier keep their data.

**Architecture:** A mechanical rename comes first, so later tasks use only new names. A small class, `OldData`, then moves
the data folder before the configuration and the log use it. The package templates of jpackage are changed at build time,
so that the Linux packages replace `spawnkeeper`.

**Tech Stack:** Java 25, JavaFX, JUnit, Maven Wrapper, jpackage, Bash, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-27-rename-to-spawnhelm-design.md`

## Global Constraints

- Follow `AGENTS.md`: Java 25, Windows and Linux, texts in both languages, the layout rules, comments that explain why.
- Base: `develop` at `c7b6677`. The tree of the current branch is identical.
- Never edit `CHANGELOG.md`, version numbers, or `--win-upgrade-uuid 9fd666f0-7cad-4c17-86ef-6852fea565d0`.
- Do not touch `backup/v1.3.0-work` or other worktrees.
- Never show an empty list because a move failed. Never move or change server folders.
- Local runs: `JAVA_HOME=~/.sdkman/candidates/java/25.0.5.1-oracle`, temporary files in `target/tmp`, `-Xmx2000m`, and
  the lock `/tmp/spawnkeeper-verify.lock`, which other sessions share. Below, `MVN` means:

```bash
mkdir -p target/tmp && JAVA_HOME=~/.sdkman/candidates/java/25.0.5.1-oracle flock /tmp/spawnkeeper-verify.lock ./mvnw -B "-DargLine=-Djava.io.tmpdir=$PWD/target/tmp -Xmx2000m"
```

- Commit as `justedlev[bot]` through `gh-app git commit --no-gpg-sign`, with the `Co-Authored-By` line of the session.

## Review Focus

1. The move fails, the user closes the old version and starts again: the second start must succeed. The failed start must
   therefore not create `~/.spawnhelm`, not even for the log. Tested in Task 3.
2. The user starts v1.2.0 again after the move, which creates a new `~/.spawnkeeper`: Spawnhelm keeps using its own list.
   Tested in Task 2.
3. A new user has no old folder: nothing is created or reported by the move. Tested in Task 2.
4. The power fails between the move of the folder and the rename of the configuration file: the next start finishes it.
   Tested in Task 2.
5. The user has both configuration files: the new one is used and the old one is not deleted. Tested in Task 2.

---

### Task 1: Mechanical rename

**Files:** every tracked file with the name, except `CHANGELOG.md` and `docs/superpowers/**`.

**Interfaces:**
- Produces: package `io.github.justedlev.spawnhelm`, classes `SpawnhelmLauncher`, `SpawnhelmApplication`, and
  `SpawnhelmApplicationTest`, resources `spawnhelm.properties` and `log4j2-spawnhelm.xml`,
  `.idea/runConfigurations/Spawnhelm.xml`. All values from the table "Names" in the spec.

- [ ] **Step 1: Move the files** with `git mv`: the two package folders, the three classes, the two resources, and the run
  configuration.
- [ ] **Step 2: Replace the text**

```bash
git ls-files -z -- ':!CHANGELOG.md' ':!docs/superpowers' | xargs -0 grep -IlZi spawnkeeper \
    | xargs -0 sed -i 's/spawnkeeper/spawnhelm/g; s/Spawnkeeper/Spawnhelm/g; s/SPAWNKEEPER/SPAWNHELM/g'
```

- [ ] **Step 3: Correct what a replacement cannot do.** Restore the order of imports where it changed. Join or rewrap
  lines in Markdown only where a paragraph looks broken. In `SpawnhelmApplicationTest`, adjust the padding of the logger
  name to 40 characters. Do the same for the example line in `docs/user-guide.md`.
- [ ] **Step 4: Search for what is left**

Run: `git grep -il spawnkeeper -- ':!CHANGELOG.md' ':!docs/superpowers'`
Expected: no output.

- [ ] **Step 5: Run all tests**

Run: `MVN verify`
Expected: `BUILD SUCCESS`. Compare a failure in `InterfaceTest` with the base commit, because some tests are flaky here.

- [ ] **Step 6: Commit:** `refactor: rename the code and texts to Spawnhelm`

### Task 2: Move the data folder

**Files:**
- Create: `src/main/java/io/github/justedlev/spawnhelm/files/OldData.java`
- Modify: `files/AppStorage.java`, `messages.properties`, `messages_ru.properties` (next to `error.data.read-only`)
- Test: `src/test/java/io/github/justedlev/spawnhelm/files/OldDataTest.java`, `server/ServerDeletionTest.java`

**Interfaces:**
- Produces: `public void AppStorage.moveOldData() throws UserException`. It must be called before `configurationFile`,
  `logDirectory`, and `lock` are used. For the portable version, it only renames the configuration file.
- Produces: package-private `OldData` with `static void moveFolder(Path old, Path current) throws UserException` and
  `static void renameConfiguration(Path directory) throws UserException`.
- Error keys: `error.data.old-open`, `error.data.move` (old folder, new folder), `error.data.twice` (old, new).

- [ ] **Step 1: Write the failing tests** in `OldDataTest`, all through `AppStorage.inHome(home).moveOldData()` unless
  stated otherwise:

| Test | Before | Assertions |
|---|---|---|
| `movesFolder` | old folder with `servers.json`, `settings.json`, `backups.json`, `spawnkeeper.0.log` | all four are in `.spawnhelm` with the same content, `.spawnkeeper` does not exist |
| `doesNothingWithoutOldData` | empty home | the home is still empty |
| `keepsCurrentList` | both folders with different `servers.json` | both files are unchanged |
| `refusesToChooseBetweenFolders` | both folders, only the old one with `servers.json` | `error.data.twice`, nothing has changed |
| `usesNewFolderIfOldOneHasNoList` | both folders, neither with `servers.json` | no error, nothing has changed |
| `waitsForOldVersion` | another process holds a lock on `.spawnkeeper/spawnkeeper.lock` | `error.data.old-open` and no `.spawnhelm`; after the process is killed, the move succeeds |
| `renamesConfiguration` | old folder with `spawnkeeper.properties` | `.spawnhelm/spawnhelm.properties` has its content |
| `finishesInterruptedMove` | only `.spawnhelm/spawnkeeper.properties` | renamed to `spawnhelm.properties` |
| `keepsNewConfiguration` | both files in `.spawnhelm` | both are unchanged |
| `renamesConfigurationOfPortableVersion` | `AppStorage.portable(home)`, `data/spawnkeeper.properties` | `data/spawnhelm.properties` exists, and a folder `.spawnkeeper` in `home` is not touched |

  Start the other process as `AppStorageLockTest` does. Its `main` locks the file with `FileChannel.tryLock`.
- [ ] **Step 2: Add `home/Spawnkeeper` to the values of `ServerDeletionTest.refusesBroadFolders`.**
- [ ] **Step 3: Run** `MVN test -Dtest='OldDataTest,ServerDeletionTest'`. Expected: it fails, because `moveOldData` does
  not exist.
- [ ] **Step 4: Implement.** `moveFolder` returns if the old path is not a folder. Open the old lock file only if it
  exists, call `tryLock`, and close the channel before the move, because Windows cannot rename a folder with an open file.
  A null lock means that the old version is open. An `IOException` from `tryLock` counts as not locked, as in
  `AppStorage.lock`. Move with `StandardCopyOption.ATOMIC_MOVE`. Every other `IOException` becomes `error.data.move`.
  Add `home.resolve("Spawnkeeper")` to `protectedFolders`.
- [ ] **Step 5: Add the texts**

```properties
error.data.old-open=Spawnkeeper, the previous version of Spawnhelm, is still open. Close it, then start Spawnhelm again.
error.data.move=Spawnhelm could not take over the data of Spawnkeeper. Close all programs that use the folder %s, check that you can create files next to it, then start Spawnhelm again. The new place is %s.
error.data.twice=There are two folders with data: %s and %s. Only the first one contains a list of servers. Move the second one to another place, then start Spawnhelm again.
```

```properties
error.data.old-open=Ещё открыт Spawnkeeper — предыдущая версия Spawnhelm. Закройте его и запустите Spawnhelm снова.
error.data.move=Не удалось перенести данные Spawnkeeper. Закройте все программы, которые используют папку %s, проверьте, что рядом с ней можно создавать файлы, и запустите Spawnhelm снова. Новое место: %s.
error.data.twice=Найдены две папки с данными: %s и %s. Список серверов есть только в первой. Переместите вторую в другое место и запустите Spawnhelm снова.
```

- [ ] **Step 6: Run** the command of Step 3 with `TextsTest` added. Expected: PASS.
- [ ] **Step 7: Commit:** `feat: take over the data of Spawnkeeper`

### Task 3: Use the move at the start

**Files:**
- Modify: `SpawnhelmApplication.java` (`main`, `startLog`, `start`)
- Test: `SpawnhelmApplicationTest.java`

**Interfaces:**
- Consumes: `AppStorage.moveOldData()`.
- Produces: `static Optional<UserException> prepare(AppStorage storage)`, called by `main` instead of `startLog`. It moves
  the data and then calls `startLog`. If the move fails, it returns the error and does not start the log file.

- [ ] **Step 1: Write the failing tests**
  - `movesDataBeforeTheLogStarts`: with `.spawnkeeper/servers.json` in the home folder, `prepare` returns nothing,
    `.spawnhelm/servers.json` exists, and `.spawnhelm/spawnhelm.0.log` contains `started`. Use `LogFile` as the existing
    test does.
  - `failedMoveCanBeRepeated`: with an unusable situation (both folders, only the old one with `servers.json`), `prepare`
    returns `error.data.twice` and creates no file in `.spawnhelm`. After `.spawnhelm` is deleted, `prepare` returns
    nothing and the list is there.
- [ ] **Step 2: Run** `MVN test -Dtest=SpawnhelmApplicationTest`. Expected: it fails, because `prepare` does not exist.
- [ ] **Step 3: Implement.** `main` keeps the error in a private static field, because JavaFX creates the application
  itself. `start` throws it as the first statement in its `try`, so the existing `catch (UserException e)` shows it before
  `lock` creates a folder.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit:** `feat: move the data of Spawnkeeper at the first start`

### Task 4: Old archives and unfinished files

**Files:**
- Modify: `files/ServerArchive.java`, `files/Backups.java`, `mods/local/ModCopy.java`
- Test: `ServerArchiveTest.java`, `FilesTest.java`, `ModCopyTest.java`

**Interfaces:**
- Produces: `ServerArchive.OLD_SETTINGS = "spawnkeeper-server.json"`, package-private. `SETTINGS` stays
  `"spawnhelm-server.json"` and is the only name that is written.

- [ ] **Step 1: Write the failing tests**
  - `ServerArchiveTest.importsArchiveOfSpawnkeeper`: an archive whose first entry is `OLD_SETTINGS` with the content of
    `SETTINGS`, and `server/server.jar`, can be read and unpacked. The jar file has its content. The helper `zip` must put
    either name first.
  - `FilesTest.deletesOnlyItsOwnLeftovers`: add `backups/.spawnkeeper-restore-2/world/level.dat`, and assert that it is
    deleted too.
  - `ModCopyTest`: in the test with `.spawnhelm-0.part`, add `.spawnkeeper-1.part`, and assert the same for it.
- [ ] **Step 2: Run** `MVN test -Dtest='ServerArchiveTest,FilesTest,ModCopyTest'`. Expected: these three fail.
- [ ] **Step 3: Implement.** Accept both names in `ServerArchive.isSettings`, and both prefixes in the two
  `deleteLeftovers` methods. Check that `unpack` also skips the old name.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit:** `feat: import servers that Spawnkeeper has exported`

### Task 5: Packages that replace Spawnkeeper

**Files:**
- Create: `packaging/change-package.sh`
- Modify: `packaging/build-installer.sh`, `.github/workflows/installers.yml`

**Interfaces:**
- Produces: `packaging/change-package.sh deb|rpm <template of the JDK> <changed file>`. It exits with 1 and a message if
  the line `Provides: APPLICATION_PACKAGE` is not there exactly once.

- [ ] **Step 1: Write the script.** After the `Provides` line, it adds these lines for `deb`:

```text
Conflicts: spawnkeeper
Replaces: spawnkeeper
```

  and this one for `rpm`. The version is fixed, because 1.2.0 is the last Spawnkeeper, and pull requests still build 1.2.0:

```text
Obsoletes: spawnkeeper < 1.3.0
```

- [ ] **Step 2: Use it in `build-installer.sh`.** Extract `template.control` or `template.spec` from
  `$JAVA_HOME/lib/modules` with `jimage extract`, write the result to `target/installer-resources/control` or
  `target/installer-resources/spawnhelm.spec`, check it with `test -s`, and pass `--resource-dir`.
- [ ] **Step 3: Check the script here.** Run it on both templates of the local JDK, and on an empty file. Expected: the
  lines above in the first two results, and exit code 1 for the third. Run `bash -n` on both scripts.
- [ ] **Step 4: Extend the CI steps.** Each one downloads the old package with `gh release download` (`GH_TOKEN` is
  `github.token`), installs it, writes `[]` to `~/.spawnkeeper/servers.json`, and then installs the new package:
  - `deb`: v1.2.0. Afterwards, `dpkg -s spawnkeeper` does not report `install ok installed`, and `/opt/spawnkeeper` is
    gone.
  - `rpm`: v1.2.0, downloaded before `docker run` and mounted. Afterwards, `rpm -q spawnkeeper` fails.
  - `exe`: v1.1.0, because pull requests build 1.2.0 and an update between equal versions would prove nothing. Afterwards,
    `$env:LOCALAPPDATA\Spawnkeeper` is gone. Move the existing installation code to a function, and use it for both.
  - All three: after the application has run, `~/.spawnhelm/servers.json` contains `[]`, and `~/.spawnkeeper` is gone.
  - Portable versions: neither `~/.spawnhelm` nor `~/.spawnkeeper` exists.
- [ ] **Step 5: Commit:** `build: replace the installed Spawnkeeper`

### Task 6: Documentation

**Files:**
- Modify: `docs/user-guide.md`, `docs/development.md`, `docs/releasing.md`, `AGENTS.md`, `README.md`

- [ ] **Step 1: User guide.** Add the section `## If you used Spawnkeeper` before `## Where your data is`, and link it in
  the table of contents. It says that: Spawnhelm is the new name; the installer replaces Spawnkeeper, and the first start
  takes over the servers and settings; servers in the folder `Spawnkeeper` stay there; for the portable version, `data` and
  `servers` have to be moved as for every update; start scripts have to be created again, and so does the choice of Java
  if it was the one included with Spawnkeeper; v1.2.0 cannot read the data or exports of Spawnhelm.
- [ ] **Step 2: User guide, "Solve problems".** Add an entry for each of the three new errors, with the folder to look at.
- [ ] **Step 3: Development guide.** Describe `OldData`, its order at the start, and why a failed move must not create the
  new folder. Mention `OLD_SETTINGS`. In the release guide, describe `change-package.sh` and why `Obsoletes` has a fixed
  version. In `AGENTS.md`, add to "Do not change" the old names in `OldData`, `ServerArchive`, `Backups`, `ModCopy`, and
  `change-package.sh`.
- [ ] **Step 4: README.** Add one sentence below the description: "Spawnhelm was called Spawnkeeper up to version 1.2.0.",
  with a link to the new section.
- [ ] **Step 5: Commit:** `docs: explain the change from Spawnkeeper to Spawnhelm`

### Task 7: Final checks

- [ ] **Step 1: Search again.** `git grep -in spawnkeeper -- ':!CHANGELOG.md' ':!docs/superpowers'` finds only what Tasks
  2 to 6 have added.
- [ ] **Step 2: Run** `MVN verify`. Expected: `BUILD SUCCESS`.
- [ ] **Step 3: Check the window by hand,** after asking the user, because it opens on their desktop. Use a separate home
  folder with data from v1.2.0. Look at the main window, the About dialog, and `error.data.twice` in English and Russian.
  Replace the five images in `docs/images` in the same run. If this is not possible, say so in the pull request.
- [ ] **Step 4: Open the pull request** into `develop` as `justedlev[bot]`, with the title
  `feat: rename Spawnkeeper to Spawnhelm` and the filled-in template. Name the start scripts, the included Java, and the
  one-way move of the data. All five installer jobs must pass.
- [ ] **Step 5: Ask the user** to approve the rename of the repository. Do not rename it, and do not merge, without that.
- [ ] **Step 6: After the rename,** check that `https://api.github.com/repos/justedlev/spawnkeeper/releases` redirects and
  answers with 200, and update the remote of the local copies with `git remote set-url`.
