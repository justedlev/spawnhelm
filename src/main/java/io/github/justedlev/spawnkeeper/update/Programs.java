package io.github.justedlev.spawnkeeper.update;

import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds installed and running programs.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Programs {

    /**
     * @param folders the value of the environment variable {@code PATH}, or null
     */
    static Optional<Path> find(String name, String folders) {
        return Stream.ofNullable(folders)
                .flatMap(Pattern.compile(File.pathSeparator, Pattern.LITERAL)::splitAsStream)
                .filter(folder -> !folder.isEmpty())
                .flatMap(folder -> path(folder).stream())
                .map(folder -> folder.resolve(name))
                .filter(Files::isExecutable)
                .findFirst();
    }

    /**
     * Whether a program in this folder is running that does not belong to this copy of Spawnkeeper, for example the
     * Java of a server that was started with a script. Programs of other users are only noticed if the system tells.
     */
    static boolean isUsedByOthers(Path folder) {
        ProcessHandle current = ProcessHandle.current();
        // On Windows, the launcher waits for the application in a process of its own.
        Set<ProcessHandle> own = Stream.of(Stream.of(current), current.parent().stream(), current.descendants())
                .flatMap(processes -> processes)
                .collect(Collectors.toSet());
        return ProcessHandle.allProcesses()
                .filter(process -> !own.contains(process))
                .flatMap(process -> process.info().command().stream())
                .flatMap(command -> path(command).stream())
                .anyMatch(command -> command.startsWith(folder));
    }

    static Optional<Path> path(String text) {
        return Try.of(() -> Path.of(text))
                .map(Optional::of)
                .recover(InvalidPathException.class, e -> Optional.empty())
                .get();
    }
}
