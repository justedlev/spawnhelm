# Development guide

## Set up

You need JDK 25 or later, because JavaFX 27 does not support older versions.

The project includes the Maven Wrapper, which downloads the right Maven version on the first build. On Windows, use
`mvnw.cmd` instead of `./mvnw`.

<!-- x-release-please-start-version -->
```bash
./mvnw package
java -jar target/spawnkeeper-1.2.0.jar
```
<!-- x-release-please-end -->

`./mvnw package` also copies the dependencies to `target/lib`. JavaFX libraries contain native code, so a build only runs
on the operating system it was made on.

To start the application from an IDE, run `SpawnkeeperLauncher`, not `SpawnkeeperApplication`. JavaFX refuses to start
an `Application` class from the class path.

IntelliJ IDEA finds the shared run configuration `Spawnkeeper` in `.idea/runConfigurations`. It uses `target/test-home`
as the home folder, so it does not touch your own servers. `./mvnw clean` deletes that folder, including the servers in
it.

To keep test data away from your own servers, use another home folder:

<!-- x-release-please-start-version -->
```bash
java -Duser.home=/tmp/spawnkeeper-test -jar target/spawnkeeper-1.2.0.jar
```
<!-- x-release-please-end -->

## Structure

All packages are inside `io.github.justedlev.spawnkeeper`:

| Package | Responsibility |
|---|---|
| The package itself | The start and end of the application with `ApplicationRuntime` and `Startup`, `Configuration`, and `UserException` |
| `model` | `ServerProfile`: the saved settings of a server and their validation. `Arguments` splits custom arguments, and `NeoForgeVersion` derives the Minecraft version of NeoForge |
| `server` | Server processes and scripts that start them, log parsing, the list of servers, profiles for new servers, backups of running servers, exporting and importing servers, creating them from a client, and copying mods to a stopped server |
| `files` | Reading and writing files: application data, `server.properties`, `eula.txt`, the run scripts of Forge, backups, exported servers, and deleting a server. `HostSystem` tells the operating system and the Java of the application |
| `download` | Version lists, server downloads, and running the installers of Quilt, Forge, and NeoForge |
| `mods.catalog` | Finding mods on Modrinth, installing them on a server, and copying them to a client |
| `mods.local` | Reading mod files of clients and servers, and copying them to the folder of a server |
| `worlds` | Reading single-player worlds of a client |
| `update` | Installing a new version of Spawnkeeper |
| `ui` | JavaFX controllers and dialogs |

Only `ui` and `SpawnkeeperApplication` use JavaFX. The layouts and styles are in `src/main/resources/gui`,
and the texts are in `src/main/resources/i18n`.

### Dependencies between packages

`ArchitectureTest` checks the compiled classes with [ArchUnit](https://www.archunit.org) in every `./mvnw verify`. To run
only these checks, use `./mvnw test "-Dtest=Architecture*Test"`. The rules are in `ArchitectureRules`:

1. Only `ui` and `SpawnkeeperApplication` use JavaFX and MaterialFX.
2. Only `ui` and the start of the application use `ui`, and only these two and `Configuration` use `Configuration` or
   the start.
3. Packages have no cycles.

The root package counts as three parts, because its classes have opposite roles: every package uses `UserException`,
`Configuration` combines the settings of the packages, and all other classes are the start of the application. A new
class in the root package belongs to the start.

In a cycle, the order of the parts decides which dependency is wrong. A part should only use those before it:

`UserException`, `model`, `files`, `download`, `mods.local`, `worlds`, `server`, `mods.catalog`, `update`,
`Configuration`, `ui`, start

So saved settings know nothing about files, and `server` combines files, downloads, mods, and worlds. The order is not a
rule of its own: a dependency against it is only an error if it closes a cycle. A new package needs a place in
`ArchitectureRules.ORDER`.

**A failure** names the class that depends on another one. For a cycle it looks like this:

```text
These dependencies close a cycle between packages:
  mods.local.ModCopy -> server.Server
```

Here `ModCopy` must not use `Server`, because `server` already uses `mods.local`. There are three ways out:

- Move code that does not need the higher package to the lower one. `HostSystem` is in `files` for this reason, although
  `server` uses it too.
- Pass the value in from the higher package.
- Move the part that combines both to the higher package. `ServerModCopy` in `server` reserves the server and calls
  `ModCopy`, which only knows folders. In the same way, `ProfileFactory` reads files to create a `ServerProfile`.

Do not add exceptions to the test. Change the order only if the responsibilities of the packages really changed.

**ArchUnit cannot see everything**, because it reads compiled classes:

- The compiler copies the value of a constant, so the use of a `static final` text or number leaves no trace that
  ArchUnit reads.
- A class that is only the type of a local variable, without a call to it, is not found.
- Names in texts and resources are not checked, such as the controllers in the FXML files and the class in
  `logback-spawnkeeper-base.xml`.

`jdeps -v target/classes` from the JDK also shows the first two kinds.

### Services for the interface

Controllers should show values, ask questions, and choose texts. What a user can do with a server belongs in a service
without JavaFX, so that rules that protect a world can be tested without a window and cannot be forgotten by a caller.
`ServerBackups` is the first one. A new service is a normal class in the package of its data, is created once in
`ApplicationRuntime`, and reaches the controllers through `UiContext`. A controller that has moved keeps only the parts
of `UiContext` that it uses. `Background`, dialogs, and texts stay in `ui`. Do not add an interface for a single
implementation.

The rest still uses `Server`, `ServerManager`, and files directly. Move one part at a time, in this order:

1. **Starting and restarting.** `MainController` checks the folder, the port, and the EULA, and decides after the
   questions whether a server may start. As with backups, these rules protect the server and are only tested with a
   window.
2. **Adding, removing, and deleting servers.** `MainController` gives a new server its port, and `SettingsController`
   removes servers and deletes their files. `ServerManager` already contains most rules, so less is gained.
3. **Settings and properties.** `SettingsController` and `PropertiesController` read and write files of the server. This
   is mostly work with forms, so move only the reading and saving.
4. **Export, import, and servers from a client.** `ServerTransfer` and `ClientImport` already do the work without a
   window. The dialogs only choose the folder and pass on `ServerManager`.
5. **Details on the dashboard.** `DetailsController` reads backups, sizes, and versions itself. It changes nothing, so
   nothing is at risk.
6. **State of the window in `UiContext`.** The shortcuts and the visible parts of the window with their methods for
   saving are not services. Group them last, when it is clear what the controllers still need.

## Technical settings

`Configuration` contains the technical settings, such as time limits and the addresses of the services. The defaults and
the explanation of each value are in `src/main/resources/spawnkeeper.properties`. A file with the same name in the data
folder can change single values. It is only read, never written.

`Configuration` never changes after it was read, and has groups for values that belong together. Each group is a record
in the package that uses it: `ServiceAddresses` in `download`, `ServerSettings` in `server`, and `LogSettings` in
`files`. All other values are single components. `ApplicationRuntime`, `Startup`, and `SpawnkeeperApplication` pass them
on: services receive only their group or the single values that they use, never the whole `Configuration`. The
controllers find it in `UiContext`.

A wrong value or an unknown name must not prevent the start: the default is used, and the log gets a warning. The
warning does not contain the value, because an address can include a password and log files are shared. For the same
reason, do not log `Configuration` or `ServiceAddresses`. Unknown names are only counted, because any part of the file
can become a name after a mistake in its format. When you remove a setting, add it to `REMOVED`, which contains the old
names that the warning may show.

To add a setting:

1. Add it with its default, its range, and an explanation to `spawnkeeper.properties`.
2. Add a component to the group of the class that uses it, or to `Configuration` if it fits none. Create a group only if
   several values are used together.
3. Read it in `Configuration.Values`, at the same position as in the file, because mistakes are reported in this order.
4. Pass the group or the value to the class that uses it.
5. Add it to `ConfigurationTest`: to the defaults, to `SETTINGS`, to the limits, and to the order of the mistakes.
6. Add it to the table in the [user guide](user-guide.md#technical-settings).

Do not make a value configurable if changing it can lose data or weaken a check. For example, these stay in the code:
the number of backups to keep if the saved number is damaged, the host that mod files may come from, checksums, limits
for archives, and the `User-Agent`.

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
parameters of a method, or the resources of a `try` do not fit, they start on a new line, and the closing parenthesis
has its own line:

```java
return new Loaded(
        defaults(),
        List.of(FILE + " cannot be read, so the defaults are used: " + e.getClass().getSimpleName())
);
```

Javadoc comments always have several lines, also for a single sentence. Imports never use wildcards. Their order is all
others, then `java` and `javax`, then static ones, with a blank line between these groups.

**Lombok.** `@NoArgsConstructor(access = AccessLevel.PRIVATE)` is for classes with only static methods, and
`@RequiredArgsConstructor` for constructors that only assign fields. `@Getter` creates accessors with names like those
of records, such as `title()`, because of `lombok.config`. That file also forbids `@SneakyThrows`. Do not use
`@UtilityClass`: Lombok advises against it, because it breaks static imports. Data classes are records. Lombok is only
needed to compile, so it is not part of the application. It prints a warning about `sun.misc.Unsafe`
during the build. IntelliJ IDEA supports it without a plugin, and other editors may need one.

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

## Start and end of the application

`ApplicationRuntime` owns everything of one run that does not need a window: `Startup` with the lock of the data and the
log files, the list of servers, the automatic backups with their timer, `UsageMonitor`, and the threads of `Background`.
It does not use JavaFX, so tests create and close it without a window. `SpawnkeeperApplication` owns the window, and
replaces its content when the language changes. The runtime stays the same, so servers keep running and `UsageHistory` is
kept.

**Start.** `main` lets `Startup` take the lock and start the log before JavaFX, and `ApplicationRuntime.start` creates
the rest. If any step fails, it logs the reason, ends the threads, closes the log files, and releases the lock.

**Exit from the window.** `ExitSteps` asks the user, and then calls `ServerManager.beginClosing`. From then on, no
server starts, also not after a crash, and no backup or other work with the files of a server begins. Work that has
already begun ends first, and then its server stops. When everything has ended, JavaFX ends, or the installation of a
confirmed update begins. If it cannot begin, `cancelClosing` allows new work again, and the next check for automatic
backups works as before.

A launch in progress counts as a running server. Asking it to stop cancels it, or stops the new process.

This has no time limit: the window stays open, and closing it again offers to force the servers to stop. Nothing else
ever forces a server, because that can lose changes of the world.

**Shutdown.** `ApplicationRuntime.stop` runs at every end, in this order:

1. Refuse new work in the background, new work with servers, and automatic backups. This cannot be canceled. Work that
   waits for its turn in `Background` does not begin anymore, and neither does the next check for automatic backups. A
   check that has begun can finish the backup of one server, but not begin another one.
2. Ask the servers to stop that are not being backed up. Wait up to 5 minutes for backups, restores, and other work that
   has reserved a server, and ask each server to stop after its backup.
3. Ask the remaining servers to stop, which discards their unfinished backups. Wait up to 1 minute for all servers.
4. End the measurements, interrupt the other work in the background, such as downloads, and the timer of the automatic
   backups, and wait up to 10 seconds.
5. Only in `ApplicationRuntime.close`: close the log files, and release the lock last. `main` calls it after JavaFX has
   ended, because the window saves settings and servers.

After an exit from the window, steps 2 and 3 have nothing left to do. That leaves enough time for an update, whose
script waits one minute for the end of the process.

Asking a server to stop never waits for it, so the limits also hold if a server does not read its input.

If a limit passes, the process ends anyway. Servers are not forced: they were asked to stop, and continue by themselves.
If a server or its files are still in use after step 3, step 4 is left out, so that nothing interrupts a restore. If
anything is left after step 3 or 4, `close` keeps the log and the lock, and only the end of the process releases them.
The limits are constants, because a short one could damage a world.

**Shutdown hook.** Java runs it for a signal, such as Ctrl+C in a terminal or `SIGTERM`. It calls the same `stop`. Only
the first call does the work, and every other one waits until it has ended, so the window and the hook cannot stop
something twice or wait for each other. The hook does not call `close`, because the window may still be open. It is only
best effort: the operating system can end the process before the limits pass, and after a crash, `SIGKILL`, or
**End task** on Windows it does not run at all. The servers can then continue without Spawnkeeper.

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

- **Lock.** The lock of `ServerProcess` protects its state, and is held only for short steps in memory and messages to
  the log. Never read files of a server, create a process, or write to one inside it: the window reads the state five
  times a second, and the thread that reads the output and `kill` need the lock too.
- **Who decides what.** `ServerProcess` supervises the process and holds the lock. `ServerState` knows which changes of
  the state are possible, and whether an exit code is a crash. `RestartRule` decides whether a restart follows a crash,
  and counts these restarts. Both only calculate: they have no threads, lock, clock, or log.
- **Session.** Everything about one launch and its process is in a `Session`: the commands, the process, its address,
  the players, and the state of a save. `begin` replaces it as a whole, so nothing has to be reset. What outlives a
  process is in `ServerProcess` itself: the reservation, a restart that is waiting, the counters, and the console. The
  last start, the hint about Java, and `savesOnRequest` stay there too, because they describe the last process until a
  launch knows better.
- **No late events.** The thread that reads the output of a process reports its end only after the last line. The next
  launch cannot begin before, so no output reaches a later session. Other threads can be late: after a wait or in a
  callback, compare or use the `Session` in which the work began, as `save` does. A crash and the beginning of its
  restart are one step, so a thread that only checks `isActive` can miss the end of the process.
- **Launch.** `begin` makes the server `STARTING` while it has no process yet. From then on, another start and the
  reservation of a stopped server are refused, and an exit, a deletion, and an update see an active server. The same
  thread then reads the files and creates the process without the lock. It is the one that called `start` or `release`,
  or the one that saw the old process end. `attach` takes over the process, `failLaunch` returns to the previous state,
  or to `CRASHED` after a failed restart, and `cancelLaunch` ends a launch that was asked to stop before its process
  existed. A process that is created after `kill` ends at once. While a launch hangs, the server stays active, because
  its process could still appear.
- **Commands.** `send`, `stop`, and `save` add a command to `ServerInput` and its echo to the console in the same step,
  so both have the same order. The thread `server-input` of each process writes them one after another. It ends with its
  process, and what is not written by then is dropped, so a command never reaches a later process. If a write fails, the
  console shows the reason. `save` ignores confirmations that arrive before its own command is written.
- **Threads.** `start` and `release` can take long, so call them in the background. `stop`, `restart`, `kill`, and
  `send` only change the state or add a command. The window calls them directly, which also keeps the order of the
  clicks.
- **New rules.** Add a rule for restarts to `RestartRule` and test it in `RestartRuleTest`, with the uptime as a value
  instead of real waiting. A new change of the state belongs in `ServerState.canBecome` and `ServerStateTest`.
  `changeState` checks it with an `assert`, which only runs in tests, so the tests with `FakeServer` fail after an
  unknown change. Test in `ServerProcessTest` only that the rule gets the right values and that its decision is carried
  out.

Minecraft 1.6 and earlier use a different format, `2013-10-01 12:00:00 [INFO] `, and partly different messages. They do
not log players who are kicked or banned before 1.6, so these stay in the list until they join and leave again.

Before Minecraft 1.5.2, a server confirms a save while it may still be writing. CraftBukkit for 1.6 and earlier logs the
same message, and nothing shows that its writing has ended. `LogEvents` ignores these confirmations, so a backup of such
a running server fails instead of being incomplete.

**Window updates.** Server threads never touch the interface. `MainController` reads the state of the servers five
times a second, so a server that logs a lot cannot slow the window down.

**Starting from the window.** `MainController` checks the folder, the port, and the EULA in the background, asks its
questions on the JavaFX thread, and then launches the server in the background. Until this has ended, the server is in
`preparing`, and another click does nothing. **Stop** and **Force stop** remove it, so an earlier **Restart** whose
check ends later does not start the server again. `isShown` tells whether a result still belongs in this window. If the
user has chosen another server or language, the launch goes on, but no tab opens, and an error names its server.

**Dashboard and tabs.** The dashboard, `overview.fxml`, and the tabs are in the same place, and only one of them is
visible. A tab stays selected while the dashboard hides it, so `MainController` opens tabs with `openTab` and checks them
with `isOpen` instead of using the selection of the `TabPane` directly.

**Resource usage.** `UsageMonitor` measures all running servers regularly, by default once a second, on its own thread,
so the charts have no gaps after switching to another server. The results are in the `UsageHistory` of each server, which
keeps one hour in memory, and the window only reads them. The monitor belongs to `ApplicationRuntime`, not to the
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

**Slow work.** Everything slow runs through `Background`, which returns results on the JavaFX thread. Its threads belong
to `ApplicationRuntime`. Choose the `Load` of new work:

| Load | At once | Used for |
|---|---|---|
| `LIGHT` | No limit | Reading for the window, requests to services, and deletions |
| `FILES` | 2 | Creating and restoring backups, exporting, importing, and copying mods from a client |
| `DOWNLOADS` | 2 | New servers with their installers, servers from a client, mods from the catalog, and updates |

- **Limits.** Two let a small server pass a large one, and more would only make one disk or connection slower. They are
  constants, because users have no reason to change them. The limits are separate, so a slow connection does not delay a
  backup. Light work never waits. Views cancel an older reading before they begin the next one.
- **Not limited.** Automatic backups do not run through `Background`, so they never wait for work that the user has
  begun. `BackupScheduler` makes one at a time on its own thread, so at most one is added to the limits. Deletions move
  little data, and one that the user has confirmed must not happen much later.
- **Waiting.** Work above a limit waits in `Background` without a thread and begins in its order. It must not look like
  it is running, so show `work.waiting` while `Task.isWaiting` is true, and let the user cancel it. The tabs of a server
  find its waiting work with `Background.waiting`, also after another server or language was chosen. A restore that has
  waited can be refused, see "Backups from the window" below.
- **No deadlocks.** Work must never wait for other work in `Background`. Begin the next step in the action for the result.
- **Exit.** Work with `FILES` that can run without an open dialog must reserve its server. Then something is reserved
  whenever such work waits, and `ExitSteps` asks before the window closes. If the user agrees, waiting work is canceled.
  After `ApplicationRuntime.stop` has begun, waiting work does not begin either, and has not reserved anything.

What follows on the JavaFX thread:

| The work | What runs |
|---|---|
| Succeeds | The action for the result |
| Fails, also with an `Error` | The action for the error |
| Is canceled before it begins | `Task.onCanceled`, and the work never begins |
| Is canceled while it runs | `Task.onCanceled` once it has ended, also if it has succeeded meanwhile |
| Is refused or still waits after the shutdown has begun | Nothing, and the task counts as canceled |

- **Interruption.** `Task.cancel` interrupts the thread of the work, which should undo its changes and end. It can throw
  any exception, because canceled work reports none. It does not have to restore the interrupt status: `FutureTask` and
  the thread pool make sure that an interruption never reaches the next work. Use `Task.cancelWaiting` for work that must
  not be interrupted, such as a backup or a restore.
- **Closed views.** A dialog cancels its reading when it closes. `MainController.dispose` does the same when the language
  changes. What the user has begun goes on, and an error still opens a dialog, but nothing changes the old window.
- **Platform threads.** Virtual threads would not help here. There are only a few tasks at once, so their threads cost
  little. Compressing and hashing would occupy the few carrier threads, which virtual threads never give up during
  calculations, so on a computer with two cores, two backups could stop all reading for the window. Virtual threads also
  need a limit anyway, and have no name for the log by default.

**Server sources.** Each service that provides servers has its own class, which implements `ServerSource`:

- `VersionCatalog` uses Mojang's version manifest and checks the SHA-1 checksum.
- `PaperCatalog` uses the [PaperMC downloads service](https://docs.papermc.io/misc/downloads-service/) for Paper and
  Folia, which are two projects there, and checks the SHA-256 checksum. The service rejects requests whose `User-Agent`
  does not name the application and a contact address.
- `PurpurCatalog` uses the [Purpur downloads API](https://api.purpurmc.org/v2/purpur) and checks the MD5 checksum, the
  only one it provides. The version list only tells which version is current, so newer versions count as experimental.
  The experimental marks of the builds are not used, because they would take a request for each version. Therefore, a few
  old versions that only have experimental builds, such as 1.18, count as stable. The needed Java version comes from
  `VersionCatalog`.
- `FabricCatalog` uses [Fabric Meta](https://github.com/FabricMC/fabric-meta). The file is a launcher that starts with
  `java -jar` like the other servers, and downloads Minecraft into `.fabric/server` on the first start. Fabric publishes
  no checksum for it, so the class checks the archive and the Minecraft version inside. The needed Java version comes
  from `VersionCatalog`.
- `QuiltCatalog` uses [Quilt Meta](https://meta.quiltmc.org) for the Minecraft versions and the newest stable installer,
  whose SHA-256 checksum it checks. The installer chooses the newest stable Quilt loader itself. It could also download
  Minecraft, but it does not check that file, so `VersionCatalog` downloads `server.jar` instead. The server starts with
  `quilt-server-launch.jar`, which contains only the paths of the libraries and starts `server.jar`.
- `ForgeCatalog` uses the Maven repository of Forge and its list of recommended builds. It offers Minecraft 1.17 and
  later, because older installers create no run scripts. The needed Java version also comes from `VersionCatalog`.
- `NeoForgeCatalog` uses the Maven repository of NeoForge. `NeoForgeVersion` derives the Minecraft version from the
  number of a build, so builds for snapshots are left out. Minecraft 1.20.1 is not offered: NeoForge for it is another
  artifact, `net.neoforged:forge`, with other version numbers, and it runs the same mods as Forge. The needed Java
  version also comes from `VersionCatalog`.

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
download, and an unfinished file is deleted. `Downloader` uses the HTTP client of Java.
[Decision 1](decisions/0001-http-transport.md) explains why, and compares it with Apache HttpClient. In tests,
`FakeService` gives complete answers, and `SocketService` gives slow and incomplete ones. `DownloaderTest` uses it to
check how downloads behave on a bad connection.

**Backups from the window.** `ServerBackups` in `server` is everything that a user can do with the backups of a server:
list, create, restore, and delete them, and change the schedule. It needs no window, and `ApplicationRuntime` creates it
once.

- **Who calls what.** `BackupsController` shows its values, asks the questions, and chooses the texts. It runs the
  methods that block through `Background`, and uses neither `WorldBackup`, `ServerManager`, nor the methods of `Backups`.
  `WorldBackup` stays the only way to back up and restore, and `BackupScheduler` uses it directly.
- **State.** `ServerBackups.snapshot` reads no files, so the window can call it at every refresh. All its values belong to
  the same server.
- **Restoring.** The only way is `agreeToRestore`, which remembers the last start and the folder of the server. Call it
  on the interface thread right after the user has answered the last question. Its result restores the backup later, and
  refuses that if the server was started or got another folder meanwhile, because the user agreed to replace an older
  world.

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

**Deleting backups.** `Backups.delete` accepts only what `Backups.list` shows: `.zip` files and `before-restore-...`
folders directly in the server's `backups` folder. It never follows links, including Windows junctions, which Java
reports as directories. It refuses a folder that contains the current world. `WorldBackup.delete` reserves the server
meanwhile. Listing measures whole folders, so it also runs through `Background`.

**Automatic backups.** `BackupScheduler` checks every 10 seconds which running servers are due, except while the
application is closing. It needs no window: its timer has one thread, which also makes the backups, and belongs to
`ApplicationRuntime`. The time of the last backup comes from the file names, so it survives a restart of the
application. The name is also the mark: only names that match `auto-<date>_<time>.zip` exactly may be deleted
automatically, so never give such a name to anything else. `AutomaticBackups` holds the settings and the last result of
a server, which the window polls instead of opening dialogs. The settings are in `backups.json`, not in `servers.json`,
because an older version would remove them there.

`AutomaticBackups.next` returns when the next backup is planned, and is quick enough for the interface thread. A time
that has passed means that the backup is made as soon as the server runs. `BackupSchedule.nextAfter` calculates the set
times: the first one after the last backup, so several missed ones lead to a single backup. `since`, the time when the
user chose the set time, is saved too. Without it, choosing a time that has already passed today would count as a missed
backup. `BackupSchedule` replaces damaged values when it is read, because one bad value must not keep the application
from starting. A replacement never keeps fewer backups than the default, and never turns some days into every day.

- **Delay, not rate.** The 10 seconds begin at the end of a check. With a fixed rate, the checks that were missed during
  a long backup would all follow at once. The same could happen after the computer was asleep, depending on whether the
  clock of the timer stands still meanwhile. With a fixed delay, only one check follows, at most 10 seconds later. What
  is due depends only on the date and time, so a longer pause between two checks never loses a backup.
- **Errors.** A failed backup is shown in the window and tried again after `backup.retry-delay-minutes`. Any other error
  is logged with its server, and the check goes on with the next server. The same error of a server is logged again only
  after a check without it. `checkRegularly` must never throw anything, because the timer would then silently stop.

**Reserved worlds.** During a backup or restore, `ServerProcess` is reserved. The server cannot be started or removed
from the list, and restarts wait until the work ends. Closing the window also waits, because an interrupted restore could
leave the server without its world.

**One server per folder.** Two servers in one folder would damage the same world. `ServerFolder` decides whether two
paths lead to the same folder, and `ServerManager` is the only place that uses it:

- **Comparison.** If both folders are available, the file system decides, so links, `..`, and different cases are
  recognized. If one is missing or its drive is not connected, only equal paths count. `Server.checkFolder` compares
  such a server again before it is used, until its folder was available once.
- **Adding and changing.** `add` always compares, and `update` only if the folder changes. A lock for folders covers the
  comparison and the registration. It is separate from the lock for saving, so a slow drive does not block the window.
- **Saved lists.** The list can already contain a folder twice. Such servers are loaded and saved unchanged.
  `findSharedFolders` finds them in the background after the start, and the window tells the user. `Server.start`,
  `Server.whileStopped`, and `WorldBackup` refuse to work with them until all but one are removed from the list.

Comparing reads the folders of all servers, so do it in the background. A link that is changed while the application
runs is only noticed at the next start.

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
the messages to [Logback](https://logback.qos.ch/), which writes them to `latest.log` in the log folder and compresses
older files into archives. `logback-spawnkeeper.xml` contains the files, and `logback-spawnkeeper-base.xml` the patterns
of the lines. `LogSystem` passes them the values of `spawnkeeper.properties` as system properties, and starts them.
Until the data folder is locked, `logback.xml`, which Logback loads by itself, sends the messages only to the standard
error stream. Logback has no shutdown hook here, so that stopping the servers at the end is still logged. Messages of
libraries only go to the standard error stream.

The user can change the name of the file with `logging.file-name`. `LogFileName` accepts only names that work on Windows
and Linux and that nothing else uses.

**Folder of the log.** The log continues existing files and deletes old ones by their names, and Minecraft uses similar
names. `LogFolder` therefore accepts `logs` only if it is new or empty, and then marks it with the empty file
`.spawnkeeper-logs`. A folder without this mark, or with a server from the list, belongs to the user, and the log goes to
`spawnkeeper-logs`. Do not guess from the names of the files whose folder it is. If neither can be used, there is no log
file, and Spawnkeeper starts anyway. This does not depend on the logging library.

When a file is full, or with the first message of a new day, it becomes an archive with a name such as
`spawnkeeper-2026-01-15-0.log.gz`. The number starts at 0 each day. Logback renames the file and compresses it in the
background.

- **Limits.** After each new archive, Logback deletes those that are too old or too large together. It looks only for
  exact names, so copies made by the user stay. It checks about one month before the oldest allowed day, so archives
  stay if Spawnkeeper was not used for longer than that.
- **Overlapping deletions.** Logback 1.6.10 deletes in the background, with a calendar that is not thread-safe. If two
  deletions run at the same time, it can delete the wrong archives. Normally, a deletion takes a few milliseconds, and
  the next one starts only when another file is full. Do not turn on `cleanHistoryOnStart`, which would start a second
  one on each new day. Tests that fill several files give Logback only one thread.
- **Interrupted compression.** Nothing waits for the compression when the process ends. The full file, which ends with
  `.log`, then stays next to a damaged archive until both are too old. If the process is killed after the renaming but
  before the archive exists, the next archive of the same day can replace the full file on Linux.
- **Paths.** Logback uses `$`, `%`, and braces for its own purposes. `LogSystem` handles the first two. In a folder with
  only one brace of a pair in its path, there is no log file.

- **Colors.** The standard error stream and the files have separate patterns with the same content. Only the first one
  can color the level and the logger, and only if `LogSystem` finds out that the stream is a terminal. This works on
  Linux. Java cannot tell it for this stream on Windows, so there are no colors. They also stay off if `NO_COLOR` is set
  or `TERM` is missing or `dumb`. Both patterns keep a message in one line and remove control characters, so that no text
  can look like another entry or control the terminal.
- **Servers.** Do not write the server into a message. Open a `LogScope` for the work instead, with
  `try (var _ = LogScope.of(server.profile()))`. Both patterns then put `Server 3f2a9c1e: ` before every message of
  this thread. The scope sets the MDC of SLF4J, and its end brings back the previous value, because threads of
  `Background` are used again. New threads and tasks on another thread do not inherit it, so open one there too. Java
  closes the scope before `catch` and `finally` of the same `try`, so messages in these need their own.
- **Events.** Log the main events with `info`, and failures that Spawnkeeper handles with `warn`. Use `debug` for
  details that only help to find an error. The setting `logging.level` decides what is written.
- **Errors.** `LogSystem` logs uncaught exceptions, and `Texts.describe` logs every error it describes, so do not log
  the stack trace of an error that you also show. If the error is about a server, pass its profile to `Texts.describe`
  or `Dialogs.error`, so that the log names it. An error that is not shown needs `error`, or `warn` with a message. A
  `UserException` is logged as its text key, without a stack trace.
- **Private data.** Users attach this file to public reports. Leave out all text that a user, a file, a server, or a
  library can influence, and write only what is known to be harmless. Never log passwords, console commands, server
  output, player names, IP addresses, server names, or paths.
  - **Allowed.** Fixed texts, numbers, constants of the code, types of errors, text keys, exit codes, HTTP status codes,
    and names that a service has published, such as versions and the files of mods from Modrinth.
  - **Names.** Use `LogScope` for a server, or `ServerProfile.logName` if a message is about several, and
    `Backups.logName` for a backup. They replace names that Spawnkeeper has not created itself.
  - **Exceptions.** Pass the exception to the logger, or use `SafeThrowableConverter.describe`. Never log `getMessage`
    or `toString`. The converter keeps the types and the stack traces, but only messages that it knows, such as those that
    Java writes itself. To allow another one, add a pattern that describes the whole harmless part, or an exact text to
    `SYSTEM`. The type of an exception is not enough, because any code can create it with any message.
  - **Threads.** The name of a thread is written only if it is in `logback-spawnkeeper-base.xml`, and otherwise as
    `other`. Add new threads of Spawnkeeper there, and never put data into their names.
  - **Tests.** `LogSystemTest.leavesArbitraryTextOut` puts a marker into all these places and searches the written files
    for it. Extend it when you add a new kind of text.
  - **Terminal.** The standard error stream also gets the messages of libraries and of Logback itself, which can contain
    private data.

**Export and import.** `ServerTransfer` exports a stopped server and imports it. `ServerArchive` contains the format: a
zip file with `spawnkeeper-server.json`, always first, and the folder of the server as `server/`.

- **Format.** The JSON file has the number of the format. If older versions cannot import new files correctly, increase
  `ServerArchive.FORMAT` and keep reading the older ones. The name of the JSON file, its place, and the field `format`
  must never change, because older versions need them to refuse a newer file with a clear message.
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
in the list are only changed on the JavaFX thread.

**Places of the files.** `AppStorage` is the only class that knows them:

| Files | Installed version | Portable version |
|---|---|---|
| `servers.json`, `backups.json`, `spawnkeeper.lock` | `~/Spawnkeeper` | `data` |
| `settings.json`, `spawnkeeper.properties` | The installation folder if it is writable, otherwise `~/Spawnkeeper` | `data` |
| Log files | `~/Spawnkeeper/logs` | `data/logs` |

The installation folder comes from `jpackage.app-path`. A development build has none. Whether it is writable is tested
at every start by creating a file, because `Files.isWritable` is not reliable for folders on Windows. New servers are
created in `~/Spawnkeeper` too, so `AppStorage.isReserved` refuses the names of these files and of the log folders. If you
add a file there, add it to `AppStorage.FILES`.

**Moving files.** `DataMove` brings the files from `~/.spawnkeeper`, where version 1.2.0 and earlier kept them, and moves
the settings when the installation folder becomes writable or read-only. `Startup` runs it after taking the lock and before
anything is loaded or logged. Losing the list of servers is the worst that can happen, so keep these rules:

- **Order.** Copy with `SafeFiles`, compare the copy with the original, and only then delete the original. After an
  interruption, there is the original or two equal files, and the next start continues.
- **List and backup settings.** If the two places have different content, or a file cannot be read, written, or deleted,
  the application does not start. All conflicts are found before anything is changed. A file that possibly exists counts
  as existing: never treat a failure as "not there", or the list would be empty.
- **Settings.** The file in `~/Spawnkeeper` counts first, because it is only there if the installation folder could not be
  used, or if the user has put it there. Then comes the one in the installation folder, then the one in `~/.spawnkeeper`.
  If the installation folder is read-only, its settings can be those of an administrator and count last. A replaced file
  stays as `.old`, and unused settings of an older version stay where they are, with a note in the log.
- **Lock of the old folder.** Older versions only know the lock there, so it is held during the move and then deleted.
- **Old log files.** `LogFolder` deletes them by their exact names while their folder is locked, also in `data` of the
  portable version. Version 1.2.0 could write `spawnkeeper.0.log` to `spawnkeeper.19.log`, and `spawnkeeper.0.log.lck`
  stays after a crash. A failure is only noted in the log, and the next start tries again.
- **Old folder.** It is deleted after the lock is released, and only if it is empty and not a link.
- **Links.** The old folder can be a link to the new one. The same file is never "moved", because deleting the original
  would delete the only one.

**One copy per data folder.** `AppStorage.lock` locks `spawnkeeper.lock` in the data folder before any data is read or a
log file is opened. A second copy with the same folder shows a message and exits, without changing the data or the log
files of the first one. The operating system releases the lock after a crash, so the file is never deleted.

- **Start.** `Startup` holds the storage and the settings of one start, which are loaded only once. `main` lets it take
  the lock and start the log before JavaFX, so that a failure of JavaFX is logged too. If the lock is refused,
  `SpawnkeeperApplication` shows the reason as soon as JavaFX runs. Tests create the application without `main`. It then
  takes the lock itself and starts no log.
- **Release.** If the start fails, `Startup.close` closes the log files and then releases the lock, so the user can try
  again while the message is still open. After a successful start, this is the
  [last step of the shutdown](#start-and-end-of-the-application). Do not release the lock earlier.
- **File systems without locks.** If the attempt to lock fails with an `IOException`, as on some network drives, the
  application starts without this protection. Refusing would lock users out of their servers. This is the only
  exception: if another copy holds the lock, or the lock file cannot be opened, the application does not start.

**Portable version.** The launcher of the portable version sets `spawnkeeper.portable` to the application folder.
`AppStorage` then saves all files there instead of the home folder, and saves paths inside that folder as relative paths. The
rest of the application only sees absolute paths. To try it from source, add
`-Dspawnkeeper.portable=/tmp/spawnkeeper-portable` to the `java` command.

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

**Unsaved changes.** Call `UnsavedChanges.canLeave` before an action that loads another server into the forms or closes
them. The server in the forms is `selected()`, not the selection in the list, which changes before the user has answered.

**List of servers.** `MainController.showServers` switches between the full list and the narrow bar. It sets the
pseudo-class `collapsed` of the sidebar, which decides the widths in `style.css`, and `ServerCell` shows its other
content. The rows and the parts above and below the list must keep their heights, so the list does not move. To add a
button below the list, give it an icon and pass it to `showText`, which hides the text in the bar and shows it as a
tooltip. A new state of a server needs an icon in `ServerCell.badgeIcon`, because colors alone are not enough.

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

## Updates of Spawnkeeper

`AppUpdater`, in the package `update`, installs a newer version. The user confirms the download in `UpdateDialog`, and
the installation in `MainController`. Never start either of them without a confirmation.

**Which file.** `packaging/build-installer.sh` sets `spawnkeeper.package` to the type of the package, and `PackageType`
knows the name of its file in a release. Without this property there is no **Update** button. `ReleaseCheck` leaves out
files that are still being uploaded or have no SHA-256 checksum, so the button appears only when the right file is
ready.

**When.** `ExitSteps` runs the update in place of the end of the application: after all servers have stopped, no other
work is running, and no dialog is open. Meanwhile, no new work can begin. If the installation cannot begin,
`ExitSteps.cancel` returns to normal. If the operating system ends the application before, nothing is installed.

**Portable version.** `PortableVersions` unpacks the new version into `app/<version>` (`lib/app/<version>` on Linux)
while the old one keeps running. The switch is the replacement of `Spawnkeeper.cfg`, the file that tells the launcher
which Java and which jar files to use. It is a single atomic step, so one of the two versions always starts. The next start
deletes the old files, unless a server uses the Java in them. These points matter if you change it:

- The launcher itself is not replaced, because Windows locks it. If a new JDK needs another launcher, users must update
  by hand.
- `build-installer.sh` decides which files are in `app`. If you add one there, add it to `PortableVersions.ORIGINAL`, or
  it stays after an update.
- Never change or delete anything outside `app` and `runtime`. `data`, `servers`, and the user's own files are next to
  them.

**Installers.** `UpdateHelper` contains a script for PowerShell and one for `sh`. The script waits until the application
has closed, runs the installer, deletes it, and starts the application again. On Linux, `pkexec` asks for the password.
Pass values to the scripts as environment variables or arguments, never as part of their text.

**After the restart,** `SPAWNKEEPER_UPDATE` contains the version that should run now. If it is another one,
`SpawnkeeperApplication` tells the user that the update failed. The log contains the exit code of the installer.

**Try it.** In a copy of the project, set a lower version than that of the latest release in `pom.xml`. Build a portable
version with `packaging/build-installer.sh`, extract it from `target/installer`, and start it. It keeps its data in its
own folder and updates itself to the published release. Versions up to 1.2.0 have no **Update** button, so an update to
one of them ends there.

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
must recognize it, and `ModTarget.SUPPORTED` must contain it. Its name in `Loader` must be the one that Modrinth uses.

**Quilt** also loads mods for Fabric. `ModTarget.loaderIds` therefore has two loaders for it, and versions made for
Quilt come first. An installed version for Quilt is only updated to another one for Quilt. Quilted Fabric API contains
Fabric API under the same id, and the loader refuses to start if both files are there. It also has no version for
Minecraft 26.1 and later. So the planner installs the library that a mod names, unless the server has the one of Quilt
already, and replaces the one of Fabric if a mod needs the one of Quilt. `QuiltLibraries` contains these pairs. Quilt
starts the official server from `server.jar` or the file named in `quilt-server-launcher.properties`, so `ServerSetup`
reads the Minecraft version there.

`ModCatalog` is the only class that talks to Modrinth. It treats the answers as untrusted: it checks ids, accepts files
only from Modrinth's own file server and with a SHA-512 checksum, and checks again that a version fits the server.
`InstallPlanner` adds dependencies without changing anything, so the interface can show the plan first. `ServerMods`
downloads to a temporary folder and reserves the server only for the final change. `ModFolder` makes that change, checks
the file names, and restores the previous files if a step fails.

There is no list of installed mods. They are recognized by their checksums, so files that the user adds or removes by
hand cannot get out of step. Modrinth requires a `User-Agent` that identifies the application, so ours is `Spawnkeeper`.
It contains nothing about the user. In tests, `FakeModrinth` imitates Modrinth on a local web server.

**Client sync.** `ClientSync` compares the mods of a server with a client folder and makes a plan. The interface lets
the user choose from it, and never selects a replacement by itself. Files that the server has are copied from there, so
both sides get the same version. Mods needed only in the game come from Modrinth.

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
- `ServerModCopy` runs `ModCopy` inside `Server.whileStopped`, which reserves the server as during a restore. Use it for
  any other change to the files of a stopped server. Only `ClientImport` calls `ModCopy` directly, because nothing else
  uses the folder of a new server yet.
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
