# Development guide

## Set up

You need JDK 25 or later, because JavaFX 27 does not support older versions.

The project includes the Maven Wrapper, which downloads the right Maven version on the first build. On Windows, use
`mvnw.cmd` instead of `./mvnw`.

<!-- x-release-please-start-version -->
```bash
./mvnw package
java -jar target/spawnhelm-1.3.0.jar
```
<!-- x-release-please-end -->

`./mvnw package` also copies the dependencies to `target/lib`. JavaFX libraries contain native code, so a build only runs
on the operating system it was made on.

To start the application from an IDE, run `SpawnhelmLauncher`, not `SpawnhelmApplication`. JavaFX refuses to start
an `Application` class from the class path.

IntelliJ IDEA finds the shared run configuration `Spawnhelm` in `.idea/runConfigurations`. It uses `target/test-home`
as the home folder, so it does not touch your own servers. `./mvnw clean` deletes that folder, including the servers in
it. The path is relative to the working directory, because IntelliJ IDEA on Windows does not translate a project path
inside a Java option when the project and its JDK are in WSL.

To keep test data away from your own servers, use another home folder:

<!-- x-release-please-start-version -->
```bash
java -Duser.home=/tmp/spawnhelm-test -jar target/spawnhelm-1.3.0.jar
```
<!-- x-release-please-end -->

## Structure

All packages are inside `io.github.justedlev.spawnhelm`:

| Package | Responsibility |
|---|---|
| The package itself | The start and end of the application with `Startup` and `ServerRuntime`, `Configuration`, and `UserException` |
| `model` | `ServerProfile`: the saved settings of a server and their validation. `Arguments` splits custom arguments, and `NeoForgeVersion` derives the Minecraft version of NeoForge |
| `server` | Server processes, the command and the scripts that start them, log parsing, the list of servers, the threads for slow work, backups of running servers, exporting and importing servers, creating them from a client, and copying mods to them |
| `files` | Reading and writing files: application data, `server.properties`, `eula.txt`, backups, exported servers, and deleting a server. `LocalSystem` tells the operating system and the Java of this application |
| `download` | Version lists, server downloads, new versions of the application, and running the installers of Quilt, Forge, and NeoForge |
| `update` | Installing a new version of the application: the packages, the portable version, and the process that starts it again |
| `mods.catalog` | Finding mods on Modrinth and CurseForge, installing them on a server, and copying them to a client |
| `mods.local` | Reading mod files of clients and servers, and comparing them |
| `worlds` | Reading single-player worlds of a client |
| `ui` | JavaFX controllers and dialogs |

Only `ui` and `SpawnhelmApplication` use JavaFX. The layouts and styles are in `src/main/resources/gui`,
and the texts are in `src/main/resources/i18n`.

### Dependencies between packages

`ArchitectureTest` checks the compiled classes with [ArchUnit](https://www.archunit.org) in every `./mvnw verify`. To
run only these checks, use `./mvnw test "-Dtest=Architecture*Test"`. The rules are in `ArchitectureRules`:

1. Only `ui` and `SpawnhelmApplication` use JavaFX and MaterialFX.
2. Packages have no cycles. There are no exceptions.

The root package counts as two parts, because its classes have different roles: other packages use `UserException`, and
all other classes are the start of the application. A new class in the root package belongs to the start.

In a cycle, the order of the parts decides which dependency is wrong. A part should only use those before it:

`UserException`, `model`, `files`, `download`, `update`, `mods.local`, `worlds`, `server`, `mods.catalog`, `ui`, start

The compiled classes follow this order without exceptions. It is not a rule of its own: a dependency against it is only
an error if it closes a cycle. The start uses `ui`, and `ui` uses the other packages, so a package that uses one of these
two closes a cycle. A new package needs a place in `ArchitectureRules.ORDER`.

**A failure** lists the dependencies of the cycle, for example:

```text
These dependencies are part of a cycle between packages:
  download -> files
  files.StorageUse -> server.ServerPorts
  mods.local -> files
  server -> download
  server -> files
  server -> mods.local
  server -> worlds
  worlds -> download
  worlds -> files
  worlds -> mods.local
```

Here `StorageUse` must not use `ServerPorts`, because `server` already uses `files`. Move the needed code to the lower
package, or pass the value in from a higher one. The lines with packages, such as `server -> files`, go in the right
direction. They only lead back to the wrong dependency and disappear with it. The test writes every pair of classes in
the cycle to `target/package-cycles.txt`. Change the order only if the responsibilities of the packages really changed.

**ArchUnit cannot see everything**, because it reads compiled classes:

- The compiler copies the value of a constant. `AppStorage` and `OldData` use `Configuration.FILE` this way, so they are
  not in the report. `jdeps -v target/classes` from the JDK shows such dependencies.
- Names in texts and resources are not checked, such as the controllers in the FXML files.

## Technical settings

`Configuration` contains the technical settings, such as time limits and the addresses of the services. The defaults and
the explanation of each value are in `src/main/resources/spawnhelm.properties`. A file with the same name in the data
folder can change single values. It is only read, never written.

The file is read once at the start. `Configuration` then contains the immutable values of this run, in one group for each
package that uses them:

| Group | Used by |
|---|---|
| `download.DownloadSettings` | The version lists and server downloads, `ReleaseCheck`, and `ModCatalog`: the addresses of the services and the time limits of requests |
| `server.ServerSettings` | `ServerManager`, `Server`, `ServerProcess`, `WorldBackup`, `BackupScheduler`, `UsageMonitor`, and the console and overview in `ui` |
| `files.LogSettings` | `LogSystem` |

The time limit for opening a folder is a single value, because only `ui` uses it. Only the start of the application uses
`Configuration` itself. All other classes receive their group, or single values of it, through their constructor. The
controllers find them in `UiContext`.

A wrong value or an unknown name must not prevent the start: the default is used, and the log gets a warning. The
warning does not contain the value, because an address can include a password and log files are shared. Unknown names
are only counted, because a line without a separator becomes a name with everything in it.

To add a setting:

1. Add it with its default and an explanation to `src/main/resources/spawnhelm.properties`. No class repeats the default.
2. Add it to the group of the package that uses it. Read it with its limits in the method of `Configuration` that creates
   this group. Add a new group only if several settings belong to a package that has none.
3. Add it to `SETTINGS` and to the test of the defaults in `ConfigurationTest`.
4. Add it to the table in the [user guide](user-guide.md#technical-settings).

Do not make a value configurable if changing it can lose data or weaken a check. For example, these stay in the code:
the number of backups to keep if the saved number is damaged, the host that mod files may come from, checksums, limits
for archives, and the `User-Agent`.

## Start and end of the application

`ServerRuntime` owns everything of one run that does not need a window: `Startup` with the lock of the data and the log
files, the list of servers, `BackupScheduler`, `UsageMonitor`, and the `Workers` of `Background`. It does not use
JavaFX, so tests create and close it without a window. `SpawnhelmApplication` owns the window, and replaces its content
when the language changes. The runtime stays the same, so servers keep running and `UsageHistory` is kept.

**Start.** `main` lets `Startup` take the lock and start the log before JavaFX, and `ServerRuntime.start` loads the
servers. Only then does the timer for automatic backups start. If the start fails, it logs the reason, ends the threads,
closes the log files, and releases the lock.

**Exit from the window.** `ExitSteps` asks the user, and then calls `ServerManager.beginClosing`. From then on, no
server is added or started, also not after a crash, and no work with the files of a server begins. Work that has already
begun ends first, and then its server stops. When everything has ended, JavaFX ends. This has no time limit: the window
stays open, and closing it again offers to force the servers to stop. Nothing else ever forces a server, because that
can lose changes of the world.

**Shutdown.** It runs at every end, also if something else has ended JavaFX, in this order:

1. Refuse new work in the background and new work with servers, and stop the timer for automatic backups. A backup that
   is running continues. Heavy work that still waits for its turn is canceled. This waits until a list that is being
   saved is complete.
2. Ask the servers to stop that are not being backed up. Wait for backups, restores, deletions, and all other work that
   has reserved a server, and ask each server to stop after its backup. After 4 minutes, ask all of them to stop, which
   discards unfinished backups.
3. Wait for all servers and that work until 5 minutes have passed since the beginning.
4. End the measurements. Give the other work in the background 1 second to finish, for example a console that is being
   saved to a file, and a check for automatic backups. Then interrupt it, and wait up to 5 seconds. Only work that reads
   or downloads, or that undoes its changes after a failure, is left here, so a server or a drive that does not answer
   cannot hold up the exit.
5. Only in `ServerRuntime.close`: close the log files, and release the lock last. `main` calls it after JavaFX has
   ended, because an open window saves settings.

So an exit takes up to 5 minutes and 6 seconds after the window has closed, and usually much less than a second. If
anything is left then, the log files and the lock stay until the process ends, which follows at once. The limits are in
the code, because a short one could damage a world.

Work that changes a world or a server must therefore reserve it, with `Server.whileStopped` or `WorldBackup`. Everything
else must be safe to interrupt.

**Shutdown hook.** Java runs it for a signal, such as Ctrl+C in a terminal or `SIGTERM`, and at the end of `main`. One
thread does the shutdown for all callers, and they share its time limit, so `main` and the hook never wait one after the
other. The hook does not release the lock, because the window may still be open. It is only best effort: the operating
system can end the process earlier, and after a crash, `SIGKILL`, or **End task** on Windows it does not run at all. The
servers can then continue without Spawnhelm.

## Code style

IntelliJ IDEA finds the shared formatting settings in `.idea/codeStyles` and uses them for this project.

The code uses a functional style where it makes the code clearer, not everywhere. `AGENTS.md` has the short form of
these rules, so update both together.

**Optional.** A method returns `Optional` if it may find nothing. Fields, parameters, and record components do not use
it: they can be null, and their comment says so. Use the result as one chain of methods, from the source to the final
value: `filter` and `map` for the steps, then `orElse`, `orElseThrow`, or `ifPresentOrElse`. Do not store it in a
variable only to call `isPresent` and `get`, unless the next step throws a checked exception. Never create or read
an `Optional` with a ternary: use `filter`, `map`, and `orElse`, or an `if` with an early return. `OptionalInt`,
`OptionalLong`, and `OptionalDouble` have no `map`, so continue with their `stream`. For a simple condition without an
`Optional`, use `if`.

**Streams.** They replace loops that only filter, map, or collect. Keep a loop if its body throws a checked exception,
stops early to report a problem, or tracks several values. Close streams over files, such as those of `Files.list`.
`Collectors.toMap` fails if a key appears twice, for example when a server has two copies of the same mod.

**Chains.** A chain that does not fit on one line has every operation on its own line. The source, such as
`mods.stream()`, stays on the first one. Calls around a lambda with a block, such as `.map(entry -> {`, may stay
together.

**Records.** If the header of a record does not fit on one line, every component has its own line:

```java
public record CopyPlan(
        List<ModFile> selected,
        List<ModFile> dependencies,
        Map<String, Set<String>> missing,
        Set<String> conflicts
) {
```

**Layout.** The code is formatted with IntelliJ IDEA. Lines have up to 120 characters. If the arguments of a call, the
parameters of a method, or the resources of a `try` do not fit, each of them has its own line, and so does the closing
parenthesis:

```java
return new Loaded(
        defaults(),
        List.of(FILE + " cannot be read, so the defaults are used: " + e.getClass().getSimpleName())
);
```

If they fit, they stay on one line. IntelliJ IDEA only wraps lines that are too long. It does not correct a list that is
already wrapped: neither if it would fit on one line, nor if it has several arguments on one line. Correct it yourself.

Javadoc comments always have several lines, also for a single sentence. Imports never use wildcards. Their order is all
others, then `java` and `javax`, then static ones, with a blank line between these groups.

**Lombok.** `@NoArgsConstructor(access = AccessLevel.PRIVATE)` is for classes with only static methods, and
`@RequiredArgsConstructor` for constructors that only assign fields. `@Getter` creates accessors with names like those
of records, such as `title()`, because of `lombok.config`. That file also forbids `@SneakyThrows`. Do not use
`@UtilityClass`: Lombok advises against it, because it breaks static imports. Data classes are records. `@With` creates
the methods that copy a record with one changed value, such as `withTheme`. Put it on the components that need it, or on
the record if all do. Lombok is only needed to compile, so it is not part of the application. It prints a warning about
`sun.misc.Unsafe` during the build. IntelliJ IDEA supports it without a plugin, and other editors may need one.

**Vavr.** Only `Try` is used, and only to replace one type of exception with a default value. Write it as a chain of
methods with one operation per line, except inside a lambda. `of` contains only the first call that can fail. Every
further step is a `map`, or a `mapTry` if it throws a checked exception:

```java
return Try.of(() -> Path.of(path))
        .map(Files::isRegularFile)
        .recover(InvalidPathException.class, e -> false)
        .get();
```

If the result may be missing, turn it into an `Optional` inside the chain and continue with its methods:

```java
return Try.of(() -> KeyCombination.valueOf(name))
        .map(Optional::of)
        .recover(IllegalArgumentException.class, e -> Optional.empty())
        .get();
```

`recover` names the expected exception, and `get` throws every other one again, as `catch (IOException e)` would. Do not
use `getOrElse`, `getOrNull`, `toJavaOptional`, or `toJavaStream`, which hide all of them. Only `BackupSchedule` does,
because the application must start even if these settings are damaged. `Try.withResources` closes what it opens. The
compiler does not check the exceptions inside a `Try`, so use `try`/`catch` for several types of exceptions, and if the
caller has to handle an error.

**Exceptions to this style.** Saving, copying, deleting, backing up, and restoring files must stop at the first error or
undo their work, so this code has plain loops and `try`/`catch`. The same applies to classes that several threads use,
such as `ServerProcess`.

## Forge and NeoForge servers

Since Minecraft 1.17, these servers start from argument files in `libraries`. The profile
contains the name of the installer's `run` script as `jarName`. `ForgeFiles` reads the installed version from it at every
start, because an update replaces the script but keeps the files of the old version. `LaunchCommand` then starts Java
directly with `user_jvm_args.txt`, the settings of the application, and the argument file, in this order, because Java
uses the last value of a repeated option. The script itself never runs: **Force stop** would end only the script.

For the same reason, the memory limits in `user_jvm_args.txt` have no effect. `NewProfile` in `files` takes them over
once, when a server is added from a file, a download, or a client. If they cannot be read, the server gets the default
memory. `ServerProfile.create` knows only the defaults, because `model` does not read the files of a server. A server
imported from an exported file keeps the memory saved in it.

## How it works

**Ports.** `ServerProcess` remembers the `ServerAddress` it was started with, because `server.properties` may change
while the server runs. `ServerPorts` compares it with the file of the server that is about to start. A conflict is
only a warning: programs such as proxies do not use `server.properties`, so the port in it can be wrong. Automatic
restarts are not checked.

**Addresses for players.** `LocalNetwork` lists the addresses of the computer, and its comment on `sort` explains which
one comes first. To learn the default connection, it asks the system for a route, which sends nothing. `PlayerAddress`
combines the list with the `ServerAddress` and writes the text that players enter. Listing the adapters can be slow, so
`OverviewController` repeats it in the background every few seconds while the dashboard is visible.

**Processes.** `ServerProcess` starts a server and reads its output on a separate thread. The state changes when known
lines appear in the log, such as `Done (4.1s)! For help`. `LogEvents` contains these patterns. They must not match chat
messages, or players could fake them.

`ServerProcess` keeps the lock, the threads, the reservation, and the order of the steps. Two classes make its decisions.
They have no process, thread, or lock, so their tests need none either:

- `ServerSession` is one launch, from the request until the end of its process. It decides which state follows from a
  request, a log line, or an exit code, and knows the players, a confirmed save, and a requested restart. Each launch
  gets a new instance, and the thread that reads a process only changes the session of that process.
- `RestartPolicy` counts the crashes in a row and decides whether another automatic restart is allowed. It gets the
  uptime as a value and reads no clock.

A session can only begin after the previous one has ended. The thread that reads the output reports the end as its last
step, and it is the last thing that a launch starts, so a failed launch leaves no thread that could report anything.

**Blocked servers and drives.** Launching a process, writing to its input, and reading files can block for any time. All
of this is in `ProcessIO`, and `ServerProcess` calls it without holding its lock. Reading the state, sending commands,
stopping, and killing only change the state, so they are quick and also possible on the JavaFX thread:

- **Launch.** `ServerProcess.start` first changes the state to `STARTING`, so a second start, a backup, or other work
  with the files is refused. It then reads the files and creates the process on the calling thread. If the server is
  stopped or the application begins to close before the process exists, none is created. If that comes while the system
  creates the process, the new process is stopped as soon as it exists. A failure restores the state from before.
- **Restart.** The thread that ends the previous process or the reservation also launches the new process.
- **Commands.** `ServerInput` keeps the commands of one process and writes them in their order on the thread
  `server-input`, which ends with the process. A restarted server gets a new instance, so it never receives commands for
  the previous process. At most 128 commands wait. More are refused, except those that stop the server or belong to a
  backup that has already begun, so that a full queue never leaves saving switched off.
- **Lost commands.** `ServerProcess.send` fails if the command cannot wait, and the text stays in the field. Commands
  that were accepted but not written appear in the console as `Not delivered`. Nothing about commands is in the log of
  Spawnhelm. A command that is in the pipe counts as delivered, even if the server never reads it.
- **Saving.** `ServerProcess.save` only accepts a confirmation after `save-all flush` has left the queue. An earlier one
  belongs to another command.
- **Killing.** `ServerProcess.kill` uses the `ProcessHandle`. `Process.destroyForcibly` also closes the input, and waits
  for a command that is being written.

`ServerStart` connects a start with its questions: `prepare` and `launch` run in the background, and `StartSteps` in
`ui` asks about the port and the EULA in between. `StartSteps` also waits for the saving of a form, checks before a
restart whether the server still runs, and ignores another click until the start or the question of the restart has
ended. It gets the questions, the errors, and the refresh of the window as functions, so its tests need no window.

When a result arrives, the user may have selected another server, removed this one, changed the language, or decided to
exit. So `MainController` compares the server of the result with the shown one before it opens the console, and a
controller ignores `refresh` after `dispose`. Each window has its own `StartSteps`. After a change of language, the
steps of the old one go on, with their questions. Errors are always shown, except when a start is refused because the
application closes: that message would only delay the exit.

Some work with files is still on the JavaFX thread: saving the settings of Spawnhelm, its list of servers with the launch
settings, which also looks for the file of Java, and the schedules for backups. These small files are in the data folder
of the user, not in the folder of a server. Their methods return the result or the error at once, and the window and
`ServerManager` rely on that order. Dialogs of the system read folders themselves.

Minecraft 1.6 and earlier use a different format, `2013-10-01 12:00:00 [INFO] `, and partly different messages. They do
not log players who are kicked or banned before 1.6, so these stay in the list until they join and leave again.

Before Minecraft 1.5.2, a server confirms a save while it may still be writing. CraftBukkit for 1.6 and earlier logs the
same message, and nothing shows that its writing has ended. `LogEvents` ignores these confirmations, so a backup of such
a running server fails instead of being incomplete.

**Window updates.** Server threads never touch the interface. `MainController` reads the state of the servers five
times a second, so a server that logs a lot cannot slow the window down.

**Dashboard and tabs.** The dashboard, `overview.fxml`, and the tabs are in the same place, and only one of them is
visible. A tab stays selected while the dashboard hides it, so `MainController` opens tabs with `openTab` and checks them
with `isOpen` instead of using the selection of the `TabPane` directly.

**Resource usage.** `UsageMonitor` measures all running servers regularly, by default once a second, on its own thread,
so the charts have no gaps after switching to another server. The results are in the `UsageHistory` of each server, which
keeps one hour in memory, and the window only reads them. The monitor belongs to `ServerRuntime`, not to the
window, so the history survives a change of the language. `UsageReader` gets the counters from
[OSHI](https://github.com/oshi/oshi), and
`UsageSample` calculates usage from two samples. Java can read the processor time of another process but not its memory,
and on Windows that needs native code, so a library is simpler than code for each system. Neither system has a simple
counter for the network traffic of one process, so the traffic is that of the whole computer and must be labeled that
way. Only physical adapters count, because the traffic of virtual ones also passes a physical one.

**Charts.** `UsageChart` draws its own lines, because the charts of JavaFX create several objects for each value. An hour
has more measurements than a chart has pixels, so `ChartLines` combines those that are close and keeps the highest one.
Charts are only updated while the dashboard is visible.

**Details on the dashboard.** `DetailsController` shows the groups of `details.fxml`, which is a part of `overview.fxml`.
What comes from files is read by `LatestValue` in the background: when the dashboard opens, after the server was busy, and
one minute after the previous reading has ended. It stops while the dashboard is hidden or the server is busy, because
Windows cannot delete files and folders that are being read. For the same reason, `FileTree.size` keeps only one folder
open at a time.

- `StorageUse` measures a server without following links. The size of a world that is a link is unknown, not zero.
- `ServerSoftware` adds the servers with plugins to what `ServerSetup.detectCertain` knows. To support another one based
  on Paper, add the name that its file has in `META-INF/versions.list`.
- `JavaVersion` reads the file `release` of a Java installation. It does not run the program, because opening the
  dashboard must not start anything.
- `ServerProcess` counts crashes and restarts only in memory.

Ticks per second (TPS) and the time per tick (MSPT) are missing on purpose. Only commands such as `tps` or `tick query`
tell them, and servers write each answer to the console and to `logs/latest.log`. Asking regularly would fill both.

**Slow work.** Everything slow runs through `Background`, which returns results on the JavaFX thread. Its threads are
`Workers`, which belong to `ServerRuntime`. Choose the method for new work:

| Method | At once | Can wait | Used for |
|---|---|---|---|
| `runHeavy` | 4 | 100 | Creating, restoring, and deleting backups, exports, imports, new servers with their installers, and changes of mods |
| `run` | 32 | 1000 | Everything else: reading for the window, requests to services, saving a console or `server.properties`, and starting and deleting servers |

- **Limits.** Heavy work shares one disk and one connection, so more at once would only make each task slower. Four let
  small tasks pass a large one, and a download that hangs does not stop the others. The limits are constants in
  `Workers`, because users have no reason to change them.
- **Light work never waits for heavy work.** It has its own threads. In practice it has no limit: each view reads only a
  few things at once. The limit is for drives that do not answer, because each reading of them can keep a thread.
- **Automatic backups have their own thread.** `BackupScheduler` makes one at a time, so at most one is added to the
  heavy work. They never wait for work that a user has begun, and do not take a place from it.
- **Waiting.** Work above the limit waits in its order. It has not reserved its server and must not look like it is
  running, so show `work.waiting` until it begins. What the user has agreed to can be outdated by then:
  `ServerBackups.Restore` refuses a restore if the server was started or got another folder meanwhile. It checks this
  again after the server was reserved, because reserving can wait for a slow drive.
- **Full queue.** The work fails with `error.background.full`. This takes more than 100 waiting tasks, which users begin
  one by one, so it does not happen in ordinary use. Work never runs on the thread that has submitted it.
- **No deadlocks.** Work must never wait for other work in `Background`. Begin the next step in the action for the result.

Exactly one action follows on the JavaFX thread:

| The work | What runs |
|---|---|
| Succeeds | The action for the result |
| Fails, also with an `Error`, or is refused because the queue is full | The action for the error |
| Is canceled while it waits | The action for the cancellation. The work never begins |
| Is canceled while it runs, or before its result has arrived | The action for the cancellation, once the work has ended |
| Is given or ends after the [shutdown](#start-and-end-of-the-application) has begun | None, because the window closes |

`Task.cancel` interrupts the thread, so use it only for work that undoes its changes then. `Task.cancelWaiting` never
interrupts. The threads clear the interrupt status before the next work, so an interruption cannot reach it.

`MainController.dispose` cancels the reading of a window that is replaced after a change of the language. What the user
has begun goes on, and its errors are still shown.

The threads are platform threads. There are only a few, and virtual threads would need the same limits. Reading files
and compressing also keep the threads that carry virtual ones busy, so heavy work could hold up light work again.

**Server sources.** Each service that provides servers has its own class, which implements `ServerSource`. `versions`
lists the versions of Minecraft, `builds` lists the loader versions or builds for one of them, and `download` installs
exactly the given build. If the service does not have the build anymore, `Builds.request` turns the answer into an error
for the user. Never fall back to another build. Exactly one build is recommended, which is what the dialogs choose at
first. It does not have to be stable.

- `VersionCatalog` uses Mojang's version manifest and checks the SHA-1 checksum.
- `PaperCatalog` uses the [PaperMC downloads service](https://docs.papermc.io/misc/downloads-service/) for Paper and
  Folia, which are two projects there, and checks the SHA-256 checksum. The service rejects requests whose `User-Agent`
  does not name the application and a contact address.
- `PurpurCatalog` uses the [Purpur downloads API](https://api.purpurmc.org/v2/purpur) and checks the MD5 checksum, the
  only one it provides. The version list only tells which version is current, so newer versions count as experimental.
  The experimental marks of the builds are only known for the chosen version, because they take a request for each one.
  Therefore, a few old versions that only have experimental builds, such as 1.18, count as stable. The newest successful
  build is recommended even if it is experimental, like the latest one of the service. The needed Java version comes
  from `VersionCatalog`.
- `FabricCatalog` uses [Fabric Meta](https://github.com/FabricMC/fabric-meta). The file is a launcher that starts with
  `java -jar` like the other servers, and downloads Minecraft into `.fabric/server` on the first start. Fabric publishes
  no checksum for it, so the class checks the archive and the versions of Minecraft and the loader inside. The service
  lists all loaders for every version, but only marks the newest stable one, so the older ones count as stable too. It
  creates no servers with loaders before 0.12, and answers with 400 instead of 404 if it does not know a version. The
  needed Java version comes from `VersionCatalog`.
- `QuiltCatalog` uses [Quilt Meta](https://meta.quiltmc.org) for the Minecraft versions and the newest stable installer,
  whose SHA-256 checksum it checks. The installer takes the loader version as the argument after the Minecraft version.
  The loaders for a version of Minecraft have no order, so the order comes from the list of all loaders, which the
  installer would also use to choose one. After the installation, the folder of the chosen loader must exist, because
  the exit code tells nothing. The installer could also download Minecraft, but it does not check that file, so `VersionCatalog` downloads `server.jar` instead. The server starts with
  `quilt-server-launch.jar`, which contains only the paths of the libraries and starts `server.jar`.
- `ForgeCatalog` uses the Maven repository of Forge and its list of recommended builds. It offers Minecraft 1.17 and
  later, because older installers create no run scripts. Forge marks only one build for each version, so older ones count
  as stable, and newer ones do not. The needed Java version also comes from `VersionCatalog`.
- `NeoForgeCatalog` uses the Maven repository of NeoForge. `NeoForgeVersion` derives the Minecraft version from the
  number of a build, so builds for snapshots are left out. Minecraft 1.20.1 is not offered: NeoForge for it is another
  artifact, `net.neoforged:forge`, with other version numbers, and it runs the same mods as Forge. The needed Java
  version also comes from `VersionCatalog`.

Forge and NeoForge list all builds of all versions in one file, so `Version.builds` already contains them. The others need
a request for each version of Minecraft, so `BuildChoice` in `ui` loads them only for the chosen one. Both dialogs use it.
It ignores answers for an earlier choice, and nothing is chosen while the list does not fit.

**Installers.** `Installation` runs an installer with the Java of the application, and cleans up after it.
`QuiltCatalog` uses it directly. `ForgeCatalog` and `NeoForgeCatalog` use it through `MavenInstallers`, which reads the
versions of an artifact from `maven-metadata.xml` and checks the SHA-256 checksum of an installer, with different
repositories and artifacts.

- The installer does not report its progress, so `ServerSource.Progress.installing` only tells that it runs.
- Its temporary files are in the server's folder, because not every installer deletes them.
- Its output goes to a file. Reading it from the process would block, and then canceling would not stop the installer.
- An installation counts as successful only if the file that starts the server is there. For Forge and NeoForge,
  `ForgeFiles.installedServer` finds the run script and its argument file. The installer of Quilt ends with the exit
  code 0 even after a failure, but creates `quilt-server-launch.jar` only after it has downloaded all libraries.
- The installers of Forge and NeoForge run programs that can need the same Java as the server, so `MavenInstallers`
  refuses versions that need a newer Java. The installer of Quilt only downloads files and works with any of them.
- After a failure or a cancellation, everything in the server's folder is deleted. Therefore, the installation refuses
  a folder that is not empty. The deletion is repeated for a few seconds, because Windows can keep the files of an ended
  process in use for a moment.
- The end of the output is shown to the user but never logged, because it can contain private paths.

In tests, `FakeInstaller` imitates the installers.

**Downloads.** All sources and `ModCatalog` share `Downloader`. It stops a download when no data arrives for 30
seconds. It does not limit the total time, because slow connections are valid. Interrupting the thread cancels the
download, and an unfinished file is deleted. The [decision record](decisions/0001-http-transport.md) explains why it uses
the HTTP client of the JDK.

**What the user does with backups.** `ServerBackups` has one method for each action, and `snapshot` returns what the
window polls as one immutable record. `BackupsController` and `DetailsController` use only this service for backups, so
the whole workflow can be tested without a window. The service only connects the parts: `WorldBackup` reserves the server
and coordinates saving, `Backups` works with the files, and `ServerManager` saves the schedules. `ServerRuntime` creates
it, and the controllers find it in `UiContext`.

The other controllers still work with `Server`, `ServerManager`, and the packages for files directly. Move one workflow
at a time in the same way, without an interface for each service: the lifecycle of a server and the state that
`MainController` and `ServerCell` poll, its settings and removal (`SettingsController`), `server.properties`
(`PropertiesController`), mods (`ModsController`), the other details of the dashboard, and the dialogs that create,
import, and export servers.

**Backups of a running server.** `WorldBackup` turns automatic saving off, asks the server to save, and waits for its
confirmation before it copies files. It turns saving on again even if the backup fails. If the server stops while files
are copied, the backup is discarded.

Folia has `save-off` and `save-on`, but leaves out `save-all` in all versions, and only writes everything when it stops.
Therefore, `WorldBackup` refuses to back up a running Folia server before it sends any command, `BackupScheduler` skips
it, and the interface says why. Do not wait for a fixed time instead, because the copied world could be half-written.
`ServerSoftware.savesOnRequest` recognizes Folia by the content of its file. `ServerProcess` remembers this at the start,
because the file can be replaced while the server runs. A server of an unknown type is treated like all others.

**Links in worlds.** `Backups` follows links when it creates a backup, so nothing is missing from the archive, and refuses
broken links and loops. A restore moves links without following them, because their targets are outside the server's
folder and may be used by something else. The restored world is therefore a normal folder.

**Overwriting the world.** `Backups.restoreAndDeleteCurrent` restores a backup in the same way: it extracts the backup,
moves the current world away, and puts the restored one in its place. Only then does it delete the old world, so a failure
before that brings the old world back. Keep this order. Because nothing can undo it, it also refuses archives that are
damaged or contain anything but the current world and its dimensions. `ZipInputStream` ends without an error at a
damaged entry, so the number of extracted entries is compared with the list at the end of the archive. Files that cannot
be deleted are returned and not thrown, because the restore was successful.

See [the comparison of libraries](decisions/0002-archive-nbt-installer-libraries.md) for the reasons to read archives, NBT
files, and installers without additional ones.

**Space for a restore.** A backup can come from somebody else, inside an imported server, so the sizes in it can be wrong.
`Backups` refuses a backup that does not fit according to its own list, and also counts what it really extracts. More
than the list says is only extracted while the reserve that an import leaves stays free.

**Deleting backups.** `Backups.delete` accepts only what `Backups.list` shows: `.zip` files and `before-restore-...`
folders directly in the server's `backups` folder. It never follows links, including Windows junctions, which Java
reports as directories. It refuses a folder that contains the current world. `WorldBackup.delete` reserves the server
meanwhile. Listing measures whole folders, so it also runs through `Background`.

**Automatic backups.** `BackupScheduler` checks which running servers are due, on the thread `backup-schedule`. The
first check comes 10 seconds after `ServerRuntime` has loaded the servers, and each further one 10 seconds after the
previous one has ended, so checks do not pile up during a long backup. The interface only reads the results, so a change
of the language does not affect the timer. While the application is closing, no check begins. An unexpected failure,
also an `Error`, is logged. It affects neither the other servers nor the next check.

The time of the last backup comes from the file names, so it survives a restart of the application. The name is also the
mark: only names that match `auto-<date>_<time>.zip` exactly may be deleted automatically, so never give such a name to
anything else. `AutomaticBackups` holds the settings and the last result of a server, which the window polls instead of
opening dialogs. The settings are in `backups.json`, not in `servers.json`, because an older version would remove them
there.

`AutomaticBackups.next` returns when the next backup is planned, and is quick enough for the interface thread. A time
that has passed means that the backup is made as soon as the server runs. `BackupSchedule.nextAfter` calculates the set
times: the first one after the last backup, so several missed ones lead to a single backup. `since`, the time when the
user chose the set time, is saved too. Without it, choosing a time that has already passed today would count as a missed
backup. `BackupSchedule` replaces damaged values when it is read, because one bad value must not keep the application
from starting. A replacement never keeps fewer backups than the default, and never turns some days into every day.

**Reserved worlds.** During a backup or restore, `ServerProcess` is reserved. The server cannot be started or removed
from the list, and restarts wait until the work ends. Closing the window also waits, because an interrupted restore could
leave the server without its world.

**One server per folder.** Two servers in one folder would damage the same world. `ServerFolder` decides whether two
paths lead to the same folder, and `ServerManager` is the only place that uses it:

- **Comparison.** If both folders are available, the file system decides, so links, `..`, and different cases are
  recognized. If one is missing or its drive is not connected, only equal paths count. `Server.checkFolder` compares
  the folders before each start, backup, and operation on a stopped server. Restarts do not compare again.
- **Adding and changing.** `add` always compares, and `update` only if the folder changes. A lock for folders covers the
  comparison and the registration. It is separate from the lock for saving, so a slow drive does not block the window.
- **Saved lists.** The list can already contain a folder twice. Such servers are loaded and saved unchanged.
  `findSharedFolders` finds them in the background after the start, and the window tells the user. `Server.start`,
  `Server.whileStopped`, and `WorldBackup` refuse to work with them until all but one are removed from the list.

Comparing reads the folders of all servers, so do it in the background. A link can change between operations, so a
successful comparison is never cached. `ServerStart` compares before it asks the user, and `Server.start` again
right before the launch. The application cannot exit during a launch and leave a server running: the server already
counts as active, so the exit waits for it.

**Deleting a server.** `ServerFiles` deletes only names it knows, because an added server can be in a folder with other
things. Add names there if servers begin to use new ones; anything unknown stays. Most names only count next to
`server.properties`, which is therefore deleted last. `ServerManager` refuses folders that contain another server or
that `AppStorage` protects, and checks everything again after the user has confirmed. The files do not go to the system
trash: Java does not support it on Linux, and on Windows it silently deletes what does not fit there, so the application
could not promise that a deletion can be undone. The deletion runs through `Background`, and the server is reserved
meanwhile, as during a backup.

**Errors.** Throw a `UserException` with a text key for problems the user can solve. Other exceptions are shown with
their technical message.

**Application log.** It is set up as in Spring Boot. Classes with `@Slf4j` get the field `LOG` from Lombok. SLF4J passes
the messages to [Logback](https://logback.qos.ch/). `logback.xml` contains the patterns of the lines and sends the
messages to the standard error stream. Logback loads it by itself. When the data folder is locked, `LogSystem` adds
`latest.log` in the log folder, with the values of `spawnhelm.properties`. Before that, another copy may be writing the
file. `LogSystem` sets the path in Java, because Logback would replace variables such as `${name}` in its own
configuration. Logback has no shutdown hook here, so that stopping the servers at the end is still logged. Messages of
libraries only go to the standard error stream. If the file cannot be opened, `LogSystem` logs the error that Logback
has collected. Do not print the status messages of Logback, because they contain the path.

**Log archives.** `LogArchives` is the rolling policy of Logback's `RollingFileAppender`. It moves a full file to a name
such as `spawnhelm-2026-01-15-1.log`, and compresses it in the background into an archive with the same name and `.gz`.

- **Why not a policy of Logback.** This was checked with Logback 1.6.10. If the process ends before the archive exists,
  `SizeAndTimeBasedRollingPolicy` can use the same number again and replace the full file on Linux. It misses archives
  that are more than about a month older than the limit, for example after the user has chosen a shorter time. Its
  deletions can run at the same time, although they share a calendar that is not thread-safe.
- **Interruptions.** An archive gets its name only when it is complete, and then the full file is deleted. Nothing waits
  for this when the process ends. The next start compresses the files that are left. After a failed start, closing the
  log waits for the archives, because another copy can then use the folder.
- **Limits.** They are checked at the start and after each new archive. The newest archive can be larger than
  `logging.total-size-mb`, or it would be deleted at once.
- **Files of the user.** Only regular files with exactly these names are compressed or deleted. A text file next to its
  archive stays, because the user has extracted it. Files with a number after the name, such as `latest.log.1` from
  builds between versions 1.2.1 and 1.3.0, also stay, because they could belong to the user.

- **Colors.** The standard error stream and the file have separate patterns, `colored` or `plain` and always `plain`.
  They differ only in the colors of the level and the logger. `LogSystem` chooses `colored` only if the stream is a
  terminal, which Linux shows as the target of `/proc/self/fd/2`, if `TERM` is set and not `dumb`, and if `NO_COLOR` is
  not set. Java cannot tell whether this stream is a terminal, only whether input and output are, so there are no colors
  on Windows, and none for a file or a pipe.
- **Servers.** Do not write the server into a message. Open a `LogScope` for the work instead, with
  `try (var _ = LogScope.of(server.profile()))`. It sets the MDC of SLF4J, and both patterns put `Server 3f2a9c1e: `
  before every message of this thread. The end of the scope brings back the previous value, because threads are used
  again. Another thread does not inherit the server, so its work opens its own scope, as the thread `server-output`
  does. Java closes a scope before the `catch` and `finally` of the same `try`, so messages there need their own. Do not
  keep a scope open while a dialog waits, because the interface thread does other work meanwhile. `Dialogs.error` with a
  server takes care of this.
- **Events.** Log the main events with `info`, and failures that Spawnhelm handles with `warn`. Use `debug` for
  details that only help to find an error. The setting `logging.level` decides what is written.
- **Errors.** `LogSystem` logs uncaught exceptions, and `Texts.describe` logs every error it describes, so do not log
  the stack trace of an error that you also show. An error that is not shown needs `error`, or `warn` with a message. A
  `UserException` is logged as its text key, without a stack trace.
- **Private data.** Users attach this file to public reports. Never log passwords, console commands, server output,
  player names, IP addresses, server names, or paths. Use `LogScope` for a server, `ServerProfile.logName` for a message
  about several, and `Backups.logName` for a backup, and only names from the sources for mods. Nothing checks the text
  of a message or a value in the MDC, so check each one that you add. The same rules apply to the standard error stream.
- **Threads.** The log contains only the names of threads that `logback.xml` lists, and `other` for the rest. Add the
  name of a new thread there and to `LogSystemTest`.
- **Messages of exceptions.** `SafeThrowableConverter` leaves them out, also those of causes and suppressed exceptions.
  The type, the stack trace, known text keys, codes such as `HTTP 503` or `error=2`, and a list of fixed messages of the
  system stay. Do not allow the messages of a whole type, such as `NullPointerException`, because any code can create one
  with its own text. The window still shows the full message.

**Names of the log files.** The user can change `latest.log` with `logging.file-name`. `LogFileName` accepts only names
that work on Windows and Linux and that nothing else uses. When Spawnhelm begins to use another file in the data folder,
add it to `AppStorage.isDataFile`, or the log could be written into it. Older files have a number after the whole name,
such as `latest.log.1`.

**Log folder.** The log files are in `logs` in the data folder. Only the installed version on Linux keeps them in
`~/.local/state/spawnhelm/logs`, because the XDG Base Directory Specification has a place of its own for them.

`AppStorage.prepareLogDirectory` refuses a link, because the lock does not protect its target. If the folder cannot be
used, `Startup` logs a warning, and the application starts without a log file. `LogArchives` lists only the log folder,
and in it only names that it creates itself, so other files there stay.

Log files with the names from before (`spawnhelm.N.log` in version 1.2.1, and `spawnkeeper.N.log` until 1.2.0) stay
untouched. They can still be needed to report a problem from before the update, and they do not grow any more. The same
applies to log files that a development version before 1.3.0 wrote directly to the data folder.

**Export and import.** `ServerTransfer` exports a stopped server and imports it. `ServerArchive` contains the format: a
zip file with `spawnhelm-server.json`, always first, and the folder of the server as `server/`.

- **Format.** The JSON file has the number of the format. If older versions cannot import new files correctly, increase
  `ServerArchive.FORMAT` and keep reading the older ones. The name of the JSON file, its place, and the field `format`
  must never change, because older versions need them to refuse a newer file with a clear message. The name has changed
  once, with the name of the application. Files with the old one, `ServerArchive.OLD_SETTINGS`, can still be imported.
- **Settings.** `ServerArchive.Settings` is separate from `ServerProfile`, so that a new field of the profile does not
  get into the file by itself. It has no folder and no Java program: they do not fit another computer, and their paths
  often contain the name of the user.
- **Untrusted files.** The settings are read once, shown to the user, and then used for the import, so nothing else can
  take their place. `ZipFolders.extract` refuses paths out of the folder and never creates links: an entry that is
  marked as one becomes a file. The import counts what it really extracts, because the sizes in an archive can be wrong,
  and leaves some disk space free.
- **All or nothing.** The export writes to a temporary file next to the chosen one. `NewFolder` deletes the new folder
  again if any step fails, also if the list of servers cannot be saved. `Installation` uses it too.
- **Canceling.** `TransferProgress` is called for every small part of the work and throws an exception to cancel it.
  `TransferDialog` stays open until everything is undone, because the application could otherwise end before that.

Backups use `ZipFolders` too, so check them when you change it.

**Files.** `SafeFiles` writes to a temporary file with a unique name in the same folder and then replaces the original in
one atomic step, so an interrupted write does not damage or remove it. If the file system does not support this, the
write fails and the original stays. The content is sent to the disk before the replacement. Whether the newest change
survives a power failure still depends on the file system and the disk. Otherwise, the previous version is there.

`SafeFiles` does not protect against two threads that read, change, and write the same file. `ServerManager` therefore
saves the servers and the backup schedules only in synchronized methods. The settings and the properties of the servers
in the list have only one writer at a time: the settings are only saved on the JavaFX thread, and `PropertiesController`
does not begin to save a form before the previous saving has ended.

**One copy per data folder.** `AppStorage.lock` locks `spawnhelm.lock` in the data folder before any data is read or
changed and before a log file is opened. A second copy with the same folder shows a message and exits, without changing
the data or the log files of the first one. The operating system releases the lock after a crash, so the file is never
deleted.

- **Start.** `Startup` holds the storage and the settings of one start, which are loaded only once. `main` lets it take
  the lock and start the log before JavaFX, so that a failure of JavaFX is logged too. `SpawnhelmApplication` shows the
  reason if the data cannot be used. Tests create the application without `main`, so it takes the lock itself and
  starts no log.
- **Release.** `Startup.close` closes the log files and then releases the lock. If the saved data cannot be read, this
  happens at once, so the user can try again while the message is still open. Otherwise, it is the last step of the
  [shutdown](#start-and-end-of-the-application). Do not do it earlier, because servers are still stopped and logged.
- **Drives without locks.** Some network drives do not support locks. Refusing to start there would lock users out of
  their servers, so the application starts without this protection. It logs a warning, and the main window shows one.
  Only this case is allowed: a lock file that cannot be created is an error.

**Place of the data.** The installed version keeps its data in `~/.config/spawnhelm` on Linux and in
`AppData/Local/Spawnhelm` on Windows, and creates new servers in `~/Spawnhelm`. On Windows, the application is in
`AppData/Local/Programs/Spawnhelm`. Up to version 1.2.1, it was in the folder that now has the data; see the
[release guide](releasing.md#good-to-know) for how the installer protects it.

**Data of older versions.** Version 1.2.1 used `~/.spawnhelm`, and up to version 1.2.0, when the application was called
Spawnkeeper, it was `~/.spawnkeeper`. `OldData` moves the files in `Startup.reserve`, after the lock is taken and before
anything is loaded or logged. Losing the list of servers is the worst that can happen, so keep these rules:

- **Order.** Copy, compare the copy, and only then delete the original. The list of servers comes last. An interruption
  leaves the original or two equal files, and the next start continues.
- **Errors.** If a file cannot be read, written, or deleted, the application does not start. A file that may exist counts
  as existing. Never treat a failure as "not there", or the list would be empty.
- **Conflicts.** Two different lists stop the start before anything has changed. Different settings do not: the current
  ones count, the old ones stay, and the log says so. A list of Spawnkeeper is ignored if there is a newer one, as in
  version 1.2.1.
- **Lock.** Older versions only know the lock in their own folder, so it is held during the move.
- **Links.** One folder or file can be a link to the other. The same file is never moved, because deleting the original
  would delete the only one.

In the portable version, only the file with the technical settings gets its new name.

**Portable version.** The launcher of the portable version sets `spawnhelm.portable` to the application folder.
`AppStorage` then saves data there instead of the home folder, and saves paths inside that folder as relative paths. The
rest of the application only sees absolute paths. To try it from source, add
`-Dspawnhelm.portable=/tmp/spawnhelm-portable` to the `java` command.

**Opening folders.** `FolderOpener` starts the file manager: `explorer.exe` on Windows, and `xdg-open` or `gio` on
Linux. Use `UiContext.openDocument` only for web links, because on Windows JavaFX opens every address in the browser.

**Shortcuts.** Menu items in `main.fxml` have an `id` and, if needed, a default `accelerator`. `Shortcuts` applies the
user's changes, which are saved in `settings.json` by item `id`, so do not rename one. Each `id` needs a description:
`shortcut.<id>` in the text files.

**Console.** Each line is a cell of a `ListView`. Wrapped lines have different heights, which the list only estimates
until it shows them, so its position is not exact. `ConsoleScroll` corrects it after the layouts that follow a change. It
also remembers whether the console follows new lines. Call `beforeChange` before changing the lines or their heights, and
do not read the scroll bar to find out whether the end is shown. `ConsoleController` keeps all lines, and the list has
only those that the filter shows. `ConsoleLine.look` decides to which level a line belongs, so a stack trace follows its
warning or error. Commands have no level and are always shown. Found texts are marked behind the text of a cell, so
marking does not change the height of a line.

`ConsoleLine` also finds the time, the source, and the level at the start of a line. `ConsoleText` shows these parts in
different colors, and `ConsoleLineSkin` puts it into the cell. The style class of the cell, such as `error`, decides the
colors in `style.css`. To support another format, add it to the patterns in `ConsoleLine`, which must never look behind
the start of a line. `LogEvents.clean` removes color codes (ANSI) before a line reaches the console.

**Checked settings.** `PropertyRules` contains the allowed ranges for known numbers in `server.properties`. The ranges
follow the Minecraft server's own code. `PropertiesController` checks only the settings that the user changed.

**Unsaved changes.** Pass an action that loads another server into the forms or closes them to `UnsavedChanges.leave`. The
server in the forms is `selected()`, not the selection in the list, which changes before the user has answered.

- **Saving can end later.** The action begins only after it has succeeded. A failure cancels the action, and the user
  stays in the form. If the user changes something during the saving, the question appears again.
- **One action waits at a time.** Others are refused with a message, so none runs twice or before the first one. Only an
  exit offers to end without waiting, because a drive may never answer. The saving then continues until the shutdown
  interrupts it, which leaves the old or the new file, but never a part of it.
- **Other actions.** Starting, restarting, and deleting a server do not need the form, but must not overtake its saving.
  They use `UnsavedChanges.afterSaving`.

**Form for `server.properties`.** `PropertiesController` reads and saves the file through `PropertiesIO` as light work.

- **Reading.** Only one reading runs at a time. Showing another server or replacing the window cancels it, so a late
  result changes nothing. The file never replaces what the user has typed meanwhile. The dashboard gets the values too,
  and shows no limit of players until they are known.
- **Saving.** While changes are being saved, the form already counts them as its original values. Everything that the user
  types then is a new change. If saving fails, the changes become unsaved again.
- **Tests.** `PropertiesGate` blocks one reading or saving, or lets it fail.

**List of servers.** `MainController.showServers` switches between the full list and the narrow bar. It sets the
pseudo-class `collapsed` of the sidebar, which decides the widths in `style.css`, and `ServerCell` shows its other
content. The rows and the parts above and below the list must keep their heights, so the list does not move. To add a
button below the list, give it an icon and pass it to `showText`, which hides the text in the bar and shows it as a
tooltip. A new state of a server needs an icon in `ServerCell.badgeIcon`, because colors alone are not enough.

**Types of servers.** `ServerTypes` remembers the type of each server in the list. `ServerSoftware.detect` reads files,
so it runs through `Background`. `MainController` polls `refresh`, and `ServerCell` only calls `get`, which never reads
anything.

- **When it reads.** For a new server, for another folder or server file, after other work with the server has ended,
  when it starts, and when the user selects it or saves its settings. Nothing else begins a reading, also not after a
  failure. A file that something else replaces is only noticed at the next of these moments.
- **Late results.** Each reading has an identity. The result for a previous file or a removed server is ignored.
- **Slow drives.** At most `AT_ONCE` readings run for all servers together, also counting those whose result is not
  needed anymore. Drives that do not answer therefore never take the threads of other work, but other servers can have to wait
  for their icons.
- **Icons.** `ServerType.icon` names a general symbol from Font Awesome for each type, and `ServerTypeCell` shows it in
  the dialogs. Do not use the logos of the projects: they belong to them, and each has its own rules. A new type needs a
  symbol with a different shape that is clear at 10 pixels, and a row in the user guide.

**Menu of a server.** `ServerContextMenu` repeats the items of the **Server** menu in `main.fxml`, so add a new action
only there. If it is not always possible, add its rule to `MainController.rules`, which both menus use. The actions work
on the shown server. The context menu therefore shows the clicked server first, and stops if the user cancels. The
copies keep the style classes. Use `danger` for an action that cannot be undone.

**Third-party software.** Maven writes the runtime dependencies and their versions to `third-party.txt`. If you add a
library from a new group, add its license to `ThirdParty` and `NOTICE`. `ThirdPartyTest` fails until you do.

**New versions.** `ReleaseCheck`, in the package `download`, reads the list of releases from GitHub's public API. It
does not use the address of the latest release, because that one ignores prereleases, and beta versions are prereleases.
Only tags such as `v1.2.3` count. The request must not contain anything about the user or the computer. `ReleaseNotice`
checks once per start and ignores errors. A build that is not packaged has no version and does not check.

**Update.** The user starts it, confirms the download, and confirms the installation. `UpdateSteps` leads through this,
and `Updater` does the work. The rules:

- **Which file.** `build-installer.sh` sets `spawnhelm.package` to the type of the package, and jpackage sets
  `jpackage.app-path` to the launcher. `InstalledCopy` needs both. Without them, or if the release has no matching file
  with a checksum, the window only shows the link.
- **Download.** `ReleaseDownload` builds the address from a fixed beginning, the version, and the expected file name.
  Nothing in the answer of the API can change it, and it is not a technical setting, because the file is executed. The
  file must have the size and the SHA-256 checksum (`digest`) from the API. This finds damaged files, but does not
  protect against a changed release, because both come from GitHub.
- **Nothing is interrupted.** The update is refused while a server runs or heavy work is not finished. This is checked
  before the download, before the installation, and once more before the application ends.
- **Steps.** `PreparedUpdate.begin` does everything that can fail while the window is open, `finish` is the last step
  before the application ends, and `discard` undoes the preparation.
- **Canceling.** After the user has canceled `begin`, the application never ends by itself, also if `begin` succeeds.
  `cancel` closes the question of `pkexec`, but a package manager that already has administrator rights finishes its
  work. `isInstalled` then tells that the next start uses the new version.
- **No commands from data.** The scripts in `Relaunch` are constants. Paths and versions are arguments on Linux and
  environment variables on Windows. Programs that get administrator rights come from `/usr/bin`, not from `PATH`.

| Package | How it is installed |
|---|---|
| `exe` | A PowerShell process waits until no program from the installation folder is running, runs the installer with `/passive`, and starts the launcher. After a failure, it adds `--update-failed <version>`, and the application explains it |
| `deb`, `rpm` | `pkexec` runs `apt-get`, `dnf`, or `rpm` while the window is open, so a refusal can be explained at once. The file is in a folder that only this user can open, and its checksum is compared again immediately before. A shell then waits for the end of the application and starts the new version |
| `zip`, `tar.gz` | See below |

**Update of the portable version.** The files of a new version go to `versions/<version>`, next to `data` and `servers`,
and never replace files in use. `PortableUpdate` extracts them, starts their Java once with `--version`, and then
replaces `Spawnhelm.cfg`, the settings of the launcher. This single atomic step switches the version, so an interruption
leaves either the old or the new one. `LauncherConfig` changes the paths in the settings, and refuses settings that it
does not know. The launcher itself stays the one that the user has extracted.

A version that was never used has the file `unfinished-update`. The next start deletes such folders, and the files of
older versions that are listed in their `portable-files.txt`. Everything else belongs to the user and stays. A version
also stays while a server or another program uses its Java.

## Title bar

The main window and the dialogs draw their own title bar, so that it has the colors of the application. They use the
JavaFX style `StageStyle.EXTENDED`: the system still provides the window buttons, the shadow, resizing, and the snap
layouts of Windows 11. `TitleBars` sets this up.

- The title bar of the main window is a `HeaderBar` in `main.fxml`. It contains the icon and the name of the application,
  and the button of the application menu.
- `HeaderBar` keeps space for the window buttons, which can be on either side. Do not use fixed distances for them.
- Only the background of a `HeaderBar` moves the window by default. Set the drag type of other parts that users can move
  it by, but not of controls, which could no longer be clicked.
- Dialogs get theirs from `Dialogs.style`, so every dialog must go through it. JavaFX shows no title text in this style,
  so the title bar contains a label.
- The window buttons do not follow the stylesheet. `Themes` tells `TitleBars` whether they are on a light or a dark title
  bar.
- Where the system does not support the style, windows keep the title bar of the system.

## Themes

`style.css` contains the shapes and sizes, but no colors. It uses variables, which each theme defines in its own file:
`theme-dark.css` and `theme-light.css`. `Themes` adds the file of the chosen theme to every window and replaces it when
the choice or the colors of the system change. Dialogs get it from `Dialogs.style`.

- Never write a fixed color in `style.css`. Add a variable to every theme instead. `ThemesTest` checks this, and that
  texts have enough contrast in each theme. If you write a text on a new background, add the pair to the test.
- Name a variable after its purpose, not its color. Buttons have variables of their own (`-sk-button`, `-sk-primary`, and
  so on), so a theme can change them without changing other areas.
- To add a theme, add its file, a value in `Theme` with a text `theme.<NAME>`, and its case in `Themes`. The name is
  saved in `settings.json`. A version that does not know it uses the dark theme.
- Popups, such as menus, get the stylesheets from the content of their window, not from its scene.

## Buttons

The buttons are [a design by Voxybuns](https://uiverse.io/Voxybuns/lucky-fireant-71), adapted to JavaFX. Keep the credit
in `style.css`. A button has two parts:

- **The base** is the control itself, with `-sk-button-base` as its color. It never moves, so nothing around it moves.
- **The face** is a `ButtonFace` with the style class `button-face`. `style.css` moves it with `-fx-translate-y`, and the
  text and the icon follow it. The space for its highest position is part of the button, so a container cannot cut it
  off.

`RaisedButtonSkin` adds the face. `style.css` sets this skin with `-fx-skin` for every `MFXButton` and for the standard
buttons of dialogs, so new buttons need no extra code. It replaces the skin of MaterialFX and therefore also its ripple
effect. `RaisedToggleButtonSkin` does the same for the toggle buttons of the console, which stay down while they are
selected.

Add the style class `primary` or `danger` to change the color of the face. The base is black in the light theme, as in
the original, but light in the dark theme, where black cannot be seen. `ButtonFaceTest` checks the positions and that
the layout stays in place.

## Memory slider

`RangeSlider` is a control of our own, because neither JavaFX nor MaterialFX has a slider with two handles. The one of
ControlsFX moves values outside its range to the end, but the saved memory of a server must never change by itself. In
`SettingsController`, the two text fields contain the values of the form. The slider follows them, and writes to them
only if the user moves a handle. `MemorySize` therefore never rounds what it writes.

## MaterialFX

Most controls come from [MaterialFX](https://github.com/palexdev/MaterialFX), with three exceptions to its usual setup:

- `style.css` imports the MaterialFX stylesheet directly. `UserAgentBuilder` unpacks themes into a shared temporary
  folder, which crashed the application when two copies started together.
- Dropdowns are the standard JavaFX `ComboBox`. `MFXComboBox` 11.17.0 opens almost empty on the first click.
- The settings in `PropertiesController` use the standard `TextField` with the style class `mfx-text-field`, so it looks
  the same. Creating one `MFXTextField` takes more than 10 ms, which made the form with dozens of settings open slowly.
  The few password fields are still `MFXPasswordField`, because it has a button that shows the password.

## Mods from the catalog

**Mods.** `ModTarget` is the loader and the Minecraft version that mods must fit. It uses `ServerSetup.detectCertain`,
which reads only the chosen server file and what it starts, and fails if they are not certain. `ServerSetup.detect` also
guesses from other files in the folder, which is only good enough for warnings. To support another loader, `ServerSetup`
must recognize it, and `ModTarget.SUPPORTED` must contain it. Its name in `Loader` must be the one that Modrinth uses,
and `CurseForgeCatalog` needs its number there.

**Quilt** also loads mods for Fabric. `ModTarget.loaderIds` therefore has two loaders for it, and versions made for
Quilt come first. An installed version for Quilt is only updated to another one for Quilt. Quilted Fabric API contains
Fabric API under the same id, and the loader refuses to start if both files are there. It also has no version for
Minecraft 26.1 and later. So the planner installs the library that a mod names, unless the server has the one of Quilt
already, and replaces the one of Fabric if a mod needs the one of Quilt. `QuiltLibraries` contains these pairs. Quilt
starts the official server from `server.jar` or the file named in `quilt-server-launcher.properties`, so `ServerSetup`
reads the Minecraft version there.

**Sources.** `ModSource` lists the places where mods come from, and each has its own `SourceCatalog`: `ModrinthCatalog`
and `CurseForgeCatalog`. `ModCatalog` is in front of them. It asks only the ones that the user has turned on, which are
in `ModSources`, and collects failures in `SourceFailures`, so that one source can fail without the others. To add a
source, add it to `ModSource`, implement `SourceCatalog`, and add its texts `sources.sent.*`.

Each catalog treats the answers as untrusted: it checks ids, accepts files only from the file servers of its source and
with a checksum, and checks again that a version fits the server. Modrinth has SHA-512. CurseForge only has SHA-1 and
MD5, so SHA-1 is used there.

A `ModId` is the source and the id there, so ids of different sources never match by accident. The same mod can be in
both. `ModProject.isSame` decides this by the title and the address of the source code, because one repository can have
several mods. This is not certain, so `DuplicateMods` compares the ids inside the `.jar` files before the server
changes.

**CurseForge** needs a key of the user, and its terms do not allow an application to ship one in its source code.
`KeyFile` saves it, readable only by the owner where the file system supports that. The key must not get into logs or to
other servers. The HTTP client of Java would send the header along with a redirect, so `Downloader.Access` decides for
each address and the redirects are followed one by one. CurseForge recognizes files by a fingerprint without whitespace
(`Fingerprint`), which is no proof, so the SHA-1 checksum must match too. A file without a download address can only be
downloaded from its page, which `PageOnlyException` tells the interface.

`InstallPlanner` adds dependencies without changing anything, so the interface can show the plan first. `ServerMods`
downloads to a temporary folder and reserves the server only for the final change. `ModFolder` makes that change, checks
the file names, and restores the previous files if a step fails.

There is no list of installed mods. They are recognized by their checksums, so files that the user adds or removes by
hand cannot get out of step. Modrinth requires a `User-Agent` that identifies the application, so ours is `Spawnhelm`.
It contains nothing about the user. In tests, `FakeModrinth` and `FakeCurseForge` imitate the sources on local web
servers.

**Client sync.** `ClientSync` compares the mods of a server with a client folder and makes a plan. The interface lets
the user choose from it, and never selects a replacement by itself. Files that the server has are copied from there, so
both sides get the same version. Mods needed only in the game come from their source.

## Mods from a client

`ClientScan` reads the mods of a client and compares them with the server, `CopyPlan` adds
required dependencies to the user's selection, and `ModCopy` copies the files. Everything works offline.

- Mods are untrusted. `ModReader` only reads their descriptions, never loads their code, and limits how much it unpacks,
  also for libraries packed inside a mod.
- Forge and NeoForge have no field for the side of a mod. `ModMetadata` uses the few clear hints, and all other mods are
  shown as unknown. Do not add guesses: a wrong one is worse than asking the user.
- `ServerSetup` and `ClientFolder` detect the mod loader and the Minecraft version. If one is not certain, it stays
  unknown and the user sees a warning.
- For Forge and NeoForge, `ServerSetup` first asks `ForgeFiles` for the version in the `run` script, also if the
  server's file is a `.jar` next to it. Without such a script, it uses the folders in `libraries`, but only if they
  contain a single version. The Minecraft version of NeoForge follows from its
  [version number](https://docs.neoforged.net/docs/gettingstarted/versioning), except for snapshots.
  `NeoForgeVersion` contains this rule.
- `ModCopy` runs inside `Server.whileStopped`, which reserves the server as during a restore. Use `whileStopped` for any
  other change to the files of a stopped server.
- `ModCopy` is in the package `server`, so that other packages can only copy mods with this reservation. Copying into the
  folder of a new server needs none, and only `ClientImport` in the same package can use it.
- `ModCopy` gives the files their final names only after all of them are copied, and removes them again if something
  fails. It never replaces a file.

`mods.toml` files are read with the TOML module of Jackson, which the application already uses for JSON. They contain
nested tables and multi-line texts, which are easy to get wrong in a parser of our own.

## Servers from a client

`ClientContent` reads what a client has: its version, mod loader, mods, and worlds. `ClientImportDialog` suggests a server
that fits, and `ClientImport` creates it: it downloads the server, copies the world and the mods, and writes the settings.

- **Never change the client.** This includes `session.lock`: `WorldLock` only looks whether Minecraft has locked it. On
  Linux, it reads `/proc/locks`. On Windows, a locked file cannot be read. Even a short lock of our own could make
  Minecraft refuse the world. The tests compare the client before and after, with the times of the files.
- **Changed worlds.** Minecraft before 1.16 does not lock a world, so `WorldFiles` compares the files before and after the
  copy.
- **Reading worlds.** `NbtReader` keeps only the wanted values and limits the size and the nesting, because worlds are
  often downloaded. It is small enough that a library is not worth it.
- **Versions.** `WorldVersion` offers a server only if it is certainly not older than the world. The names of snapshots
  do not always tell this, so a snapshot fits only itself and later releases. If the version is not known, the user has
  to choose. Do not guess it.
- **Loader versions.** `ClientFolder` reads the loader version from the same files as the loader: `version` of the
  component in `mmc-pack.json`, `baseModLoader.name` in `minecraftinstance.json`, or the log. These files are untrusted,
  so the version is only compared with those that the service offers, and never used in an address or a command.
- **Player data.** A server reads only the files of the players, never the copy of the owner's data in `level.dat`, and
  Minecraft 26.1 has removed that copy. `ClientWorld.Owner` tells whether the owner would lose the inventory.
- **Settings.** The server takes the difficulty and the game mode from `server.properties`, but hardcore from the world.
  Servers before 1.14 only understand numbers for them.
- **Mods.** Only mods that say that a server needs them are copied, and those they depend on. The user decides about the
  others in `ClientModsDialog` when the server exists.
- **Canceling.** Downloads and installers only stop when their thread is interrupted, but an interrupted copy could fail
  in confusing ways. `ClientImport.Steps` tells the dialog when interrupting is allowed.

## Tests

```bash
./mvnw test
```

To run one class, use `./mvnw test -Dtest=ServerProcessTest`.

The tests need no internet connection and no Minecraft server. `FakeServer` imitates a server console and runs as a real
process, and `VersionCatalogTest` uses a local web server.

### Interface tests

`InterfaceTest` starts the real application with its data in a temporary home folder. It opens the dashboard and
every tab in English and Russian, selects a server, saves settings, and starts and stops a server. It does not check how
the window looks or most dialogs, so check changes to those by hand in both languages.

The windows only exist in memory, through the headless platform of JavaFX. The tests need no display, and you can keep
working while they run. To watch them, or to test with the window system of your computer, open real windows:

```bash
./mvnw test -Dtests.visible=true
```

The build workflow does this on Windows and, with Xvfb, on Linux. This finds problems that only real windows have. On
Linux, real windows need a display, and the tests fail without one.

JavaFX writes a copy of the icon font for each icon, so the tests need about 700 MB in the temporary folder. They delete
the copies at the end, but not if you stop them early. If icons fail to load, delete old `+JXF*` files there.

`TestWindow` finds controls by their `fx:id` and only while they are shown. When you add tests:

- Check behavior, not the layout or the text of buttons.
- Wait for a condition with the `await` methods. Never use a fixed delay.
- Open the window in a `try` block. Closing it stops the servers and fails the test if the interface threw an exception.

The helper uses only JavaFX and JUnit. [TestFX](https://github.com/TestFX/TestFX) adds mouse and keyboard control, but
these tests do not need it, and it would be another dependency to keep compatible with JavaFX and JUnit.

## Change texts

Add each text to every `messages*.properties` file. `TextsTest` fails if a key or a placeholder
such as `%s` is missing in one of them.

To add a language:

1. Copy `messages.properties` to `messages_<code>.properties` and translate it.
2. Run `./mvnw test`. `TextsTest` checks every language that has a file.

The language then appears in the menu by itself, and is selected on the first start if the system uses it.
