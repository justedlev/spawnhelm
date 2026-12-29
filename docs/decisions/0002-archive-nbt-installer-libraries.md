# Keep the present code for archives, NBT, and installers

Decisions for [#233](https://github.com/justedlev/spawnhelm/issues/233), based on develop at `9c8d02d`. Library versions
and facts were checked on 2026-12-28.

| Area | Decision | Closest candidates | Main reason |
|---|---|---|---|
| [Archives](#archives) | Keep `java.util.zip` | Zip4j, Commons Compress | None does the work around the extraction, and each one changes a safeguard |
| [NBT](#nbt) | Keep `NbtReader` | BlueNBT | It passes all tests, but removes 27 lines and none of the limits |
| [Installers](#installers) | Keep `ProcessBuilder` | zt-exec | None stops the programs that an installer has started |

No production dependency, installer, or license file changes. No migration is planned, so there is no follow-up work.

The evidence is marked as follows:

- **Measured**: seen in an experiment with throwaway prototypes that are not in this repository, on Linux with
  JDK 25.0.5.1.
- **Source**: read in the published source of the library.
- **Inference**: a conclusion from the two above.

## Candidates

| Library | Latest version | Last commit | License | Java | Jars added to `lib` |
|---|---|---|---|---|---|
| [Commons Compress](https://github.com/apache/commons-compress) | [1.28.0](https://repo1.maven.org/maven2/org/apache/commons/commons-compress/), 2025-07 | 2026-12 | Apache 2.0 | 8 | 4, 2,758,860 bytes, with Commons Codec, IO, and Lang |
| [Zip4j](https://github.com/srikanth-lingala/zip4j) | [2.12.0](https://repo1.maven.org/maven2/net/lingala/zip4j/zip4j/), 2026-12 | 2026-12 | Apache 2.0 | 8 | 1, 212,698 bytes |
| [zt-zip](https://github.com/zeroturnaround/zt-zip) | [1.18.4](https://repo1.maven.org/maven2/org/zeroturnaround/zt-zip/), 2026-12 | 2026-12 | Apache 2.0 | 8 | 1, 121,799 bytes. SLF4J is already there |
| [BlueNBT](https://github.com/BlueMap-Minecraft/BlueNBT) | [3.5.2](https://repo.bluecolored.de/releases/de/bluecolored/bluenbt/maven-metadata.xml), 2026-11 | 2026-11 | MIT | 21 | 1, 98,912 bytes |
| [Adventure NBT](https://github.com/PaperMC/adventure) | [5.2.0](https://repo1.maven.org/maven2/net/kyori/adventure-nbt/), 2026-06 | 2026-07 | MIT | 21 | 2, 130,333 bytes, with JetBrains Annotations. JSpecify is already there |
| [Querz NBT](https://github.com/Querz/NBT) | [6.1](https://github.com/Querz/NBT/releases/tag/6.1), 2021-04 | 2023-05 | MIT | 8 | 1, 90,063 bytes |
| [Commons Exec](https://github.com/apache/commons-exec) | [1.6.0](https://repo1.maven.org/maven2/org/apache/commons/commons-exec/), 2025-12 | 2026-12 | Apache 2.0 | 8 | 1, 69,316 bytes |
| [zt-exec](https://github.com/zeroturnaround/zt-exec) | [1.13.0](https://repo1.maven.org/maven2/org/zeroturnaround/zt-exec/), 2026-07 | 2026-10 | Apache 2.0 | 8 | 1, 61,593 bytes. SLF4J is already there |

"Last commit" is the one on the default branch. "Java" is the class file version of the jar. All eight libraries ran on
JDK 25. For comparison, `target/lib` has 29 jars with 33,623,454 bytes.

BlueNBT is not on Maven Central under its coordinates, only in the repository of its author, and Querz NBT is built by
[JitPack](https://jitpack.io/#Querz/NBT). Either one would add a repository that every build has to trust and reach.

`packaging/build-installer.sh` copies all of `target/lib`, and the runtime already contains the modules `java.se` and
`jdk.zipfs`, so no candidate needs a change of the script. `NOTICE` would need an entry for each new component. The jars
of Apache Commons contain their license and notices. The other six contain none: the Apache license is already in
`LICENSE`, but BlueNBT, Adventure NBT, and Querz NBT would each need their MIT text in `licenses`.

## Archives

### What the present code does

`ZipFolders`, `Backups`, and `ServerArchive` have 171, 375, and 223 lines of code. Lines of code here are those without
blank lines, comments, imports, and the package. Most of them are not about the zip format: they name, list, and delete
backups, check links before an export, swap worlds and undo that, and read the settings of an exported server. Only
`ZipFolders.extract` and `ZipFolders.resolve`, about 40 lines, do what a library offers as "extract all".

### Commons Compress

Measured: with the classes of `java.util.zip` replaced by those of Compress and nothing else changed, 5 of 102 tests
failed, and no line of code went away.

- `ZipArchiveInputStream` does not report a file with changed content. An import and a restore accepted such a file.
  Source: it calculates the checksum, but does not compare it with the one in the archive. `ZipFile` with the ready-made
  `Expander` accepted it too.
- An archive without the list at its end ends with an `EOFException`. `Backups.restore` can restore such a backup today.
- Damage causes other types of exceptions, so the user would not see the right message without more `catch` blocks.

The missing check of the content could be added with an own checksum, which is new code for something that the JDK does.
The other formats of Compress have no use here.

### Ready-made extraction

Measured with small archives made for this purpose, for `Expander` of Compress, `extractAll` of Zip4j, and `unpack` of
zt-zip:

| Case | Present code | Compress | Zip4j | zt-zip |
|---|---|---|---|---|
| Path with `..` | Refused | Refused | Refused | Refused |
| Absolute path | Refused | Refused | Written inside of the target | Written inside of the target |
| Symbolic link | Becomes a normal file | Becomes a normal file | Link to the outside refused. If links are turned off, the entry is left out | Becomes a normal file |
| Changed content | Refused | **Accepted** | Refused | **Accepted** from a file, refused from a stream |
| Damaged header of an entry | Import and overwriting refuse it | Refused from a stream, read through the list from a file | Refused | Refused from a file, **ends early without an error** from a stream |
| No list at the end | Restored, but not for overwriting | Refused | Refused | Restored from a stream only |
| File larger than listed | Import counts the written bytes | **Accepted** | Refused | **Accepted** |
| 20,000 empty files | Import counts 4 KB for each entry | **Accepted** | Limit on the number, if it is set | **Accepted** |
| Interrupted thread | Import stops through its progress | Stops from a file, finishes from a stream | Finishes | Finishes |
| Files after a failure | Deleted by the callers | Left | Left | Left |

Zip4j is the strictest. Source: it creates links by default if they stay inside of the target, and it has limits for the
total size, the number of entries, and the compression. It can be canceled through its `ProgressMonitor`, which was not
tried. But its limits are fixed numbers, while the import compares what it writes with the free space and keeps a
reserve, and Zip4j needs the list at the end of the archive.

None of the libraries undoes anything. Inference: with any of them, the checks before the export, the counting, the
comparison of the number of entries, the temporary folder, and the swap of the worlds all stay. The 40 lines would be
replaced by an adapter for progress, limits, and errors of about the same size.

**Decision: keep `java.util.zip`.** Look at this again if Spawnhelm has to read or write another format than zip,
encrypted archives, or Unix permissions, or if a bug of the JDK affects real backups. Zip4j is the first one to try for
encryption, and Compress for other formats.

## NBT

### What the present code does

`NbtReader` has 170 lines of code. It returns up to 17 values of `level.dat` without keeping anything else, unpacks at
most 64 MB, allows 512 levels, and cuts off lists of texts after 64 items. Damage always causes an `IOException`, on
which `ClientWorld` relies.

### Comparison

Measured: each prototype replaced `NbtReader`, and the tests of the package `worlds` ran against it.

| | Present code | BlueNBT | Adventure NBT | Querz NBT |
|---|---|---|---|---|
| Lines of code | 170 | 143 | 24, written compactly | 22, written compactly |
| Tests | 36 of 36 | 36 of 36 | 33 of 36 | Ran out of memory |
| Keeps only the wanted values | Yes | Yes | No, builds the whole tree | No, builds the whole tree |
| Limit of the size | 64 MB | Own code | Built in, estimated | None |
| Limit of the depth | 512 | Own code | Built in, one level more | Built in, one level more |
| 6 million small compounds, 36 MB unpacked, 512 MB of memory | Read | Read | `OutOfMemoryError` | Not tried |
| Array of 2 GB announced in 31 bytes | `IOException` | `IOException` | `IOException` | `OutOfMemoryError` |
| Negative length of a list | `IOException` | Read as empty | `IllegalArgumentException` | Read as empty |
| Negative length of an array | `IOException` | `IOException` | `NegativeArraySizeException` | `NegativeArraySizeException` |
| Unknown type | `IOException` | `NoSuchElementException`, converted by own code | `IllegalArgumentException` | `IOException` |

- **BlueNBT** is a streaming reader and fits best. Source: it has no limit for the size or the depth. The prototype
  therefore kept the limited stream, the counting of levels, the choice of values, and the conversion of exceptions.
  What goes away is the handling of the single types.
- **Adventure NBT** would remove the most code. Its limit counts the bytes of the content and not the memory of the
  tree, so a file of 52 KB used up the memory. A lower limit would help, but could refuse worlds of clients with many
  mods. One of its three failed tests only compares the text of the message.
- **Querz NBT** has had no release since 2021 and no limit of the size.

**Decision: keep `NbtReader`.** Look at this again if Spawnhelm has to write NBT, edit whole files, or read regions.
Then BlueNBT is the first one to try, behind the same limits, and Adventure NBT for files that Spawnhelm wrote itself.

## Installers

### What the present code does

`Installation` has 79 lines of code. The process part is about 15 of them: it writes the output to a file, waits, and
always stops the installer together with the programs that it has started, and waits until the installer has ended. The
rest chooses the arguments, decides whether the installation was successful, shows the last messages, and deletes files.
`NewFolder` deletes the unfinished server.

### Comparison

Measured: each prototype replaced the process part, and the tests of the Forge, NeoForge, and Quilt catalogs ran against
it.

| | Present code | Commons Exec | zt-exec |
|---|---|---|---|
| Lines of code | 79 | 71 | 67 |
| Tests | 22 of 22 | 18 of 22 | 20 of 22. All 21 in an earlier run, before the new case below |
| Interrupted thread | `InterruptedException` | Interrupt is lost, looks like a failed installation | `InterruptedException` |
| Installer after a cancellation | Has ended | Asked to end | Asked to end, was still running in one of two runs |
| Program started by the installer | Stopped | **Keeps running**, and the cancellation waits for it | **Keeps running**, and the cancellation waits for it |
| Output and errors | In their order | Two streams, order can change | In their order |

Source: both libraries call `Process.destroy` for the installer only and do not look at its descendants. Commons Exec
catches the `InterruptedException` and clears the interrupt. Its watchdog limits the time, which Spawnhelm does not
want: installers download files, and a slow connection is valid.

Both libraries pass the output through a pipe, which a program of the installer keeps open. In the test, the
cancellation had therefore not returned after 30 seconds. Inference: such a program can also still write into the folder
of the server, and Windows does not delete files that are in use. Both libraries give access to the process, so the
present `stop` could be kept next to them, but then they replace only the call of `ProcessBuilder`.

**Decision: keep `ProcessBuilder`.** Look at this again if the output of an installer must be processed while it runs,
and not only after it. Then zt-exec is the first one to try, together with the present `stop`. `ServerProcess` is not
part of this decision.

## Tests

The comparison needed three guarantees that no test covered. These tests of the present code were added:

- `ForgeCatalogTest.stopsInstallerWhenCanceled` also covers a program that the installer has started.
- `BackupOverwritingTest.restoresBackupWithoutTheListAtItsEnd`.
- `NbtReaderTest.readsNestingUpToTheLimit`, for lists and compounds.

The numbers above come from these suites. For the present code, they can be repeated with:

```bash
./mvnw -B test '-Dtest=ServerArchiveTest,BackupLinksTest,BackupOverwritingTest,BackupDeletionTest,FilesTest,ServerTransferTest'
./mvnw -B test '-Dtest=NbtReaderTest,ClientContentTest,WorldVersionTest'
./mvnw -B test '-Dtest=ForgeCatalogTest,NeoForgeCatalogTest,QuiltCatalogTest'
```

They have 102, 36, and 22 tests. On Linux, one of the 102 is skipped, because it needs Windows.

## Not checked

- Windows. All experiments ran on Linux, so junctions, files in use, and `Process.destroy` on Windows were not compared.
- Real worlds, backups, and installers. All files were made for the tests.
- Archives above 4 GB, the speed of the libraries, and the size of finished installers with one of them.
- Known vulnerabilities of the candidates. This would be the first step before adopting one.
- Other libraries than the eight above.
