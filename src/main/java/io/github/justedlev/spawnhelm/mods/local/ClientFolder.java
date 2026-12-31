package io.github.justedlev.spawnhelm.mods.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.UserException;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds Minecraft clients and reads which game they run. Never changes them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ClientFolder {

    private static final String MODS = "mods";
    private static final String WORLDS = "saves";
    /**
     * Some launchers keep the game in a folder inside the one of the instance.
     */
    private static final List<String> GAME = List.of(".minecraft", "minecraft");
    /**
     * Folders of launchers that have one folder for each instance of the game.
     */
    private static final List<String> INSTANCES = List.of(
            "PrismLauncher/instances",
            "multimc/instances",
            "ModrinthApp/profiles",
            "com.modrinth.theseus/profiles"
    );

    private static final int MAX_LOG_SIZE = 256 * 1024;
    private static final int MAX_INSTANCE_FILE_SIZE = 16 * 1024 * 1024;
    private static final Pattern FABRIC_LOG = Pattern.compile(
            "Loading Minecraft (\\S+) with (Fabric|Quilt) Loader(?: (\\S+))?");
    private static final Pattern FORGE_LOG = Pattern.compile("--fml\\.(neoForge|forge)Version, ([^,\\]\\s]*)");
    private static final Pattern FORGE_LOG_MINECRAFT = Pattern.compile("--fml\\.mcVersion, ([^,\\]\\s]+)");

    /**
     * The clients with mods in the usual places.
     */
    public static List<Path> suggestions() {
        return suggestions(Path.of(System.getProperty("user.home")), System.getenv());
    }

    static List<Path> suggestions(Path home, Map<String, String> environment) {
        return clients(home, environment)
                .filter(folder -> findMods(folder).isPresent())
                .toList();
    }

    /**
     * The clients in the usual places that have mods or single-player worlds.
     */
    public static List<Path> suggestionsForServer() {
        return suggestionsForServer(Path.of(System.getProperty("user.home")), System.getenv());
    }

    static List<Path> suggestionsForServer(Path home, Map<String, String> environment) {
        return clients(home, environment)
                .filter(folder -> findMods(folder).isPresent()
                        || findWorlds(folder).filter(worlds -> !children(worlds).isEmpty()).isPresent())
                .toList();
    }

    /**
     * The usual places of clients, whether they exist or not.
     */
    private static Stream<Path> clients(Path home, Map<String, String> environment) {
        List<Path> data = Stream.of(
                        folder(environment.get("APPDATA")),
                        folder(environment.get("XDG_DATA_HOME")),
                        Optional.of(home.resolve(".local/share")),
                        Optional.of(home.resolve(".var/app/org.prismlauncher.PrismLauncher/data"))
                )
                .flatMap(Optional::stream)
                .toList();
        return Stream.of(
                        data.stream().map(folder -> folder.resolve(".minecraft")),
                        Stream.of(".minecraft", ".var/app/com.mojang.Minecraft/.minecraft").map(home::resolve),
                        data.stream()
                                .flatMap(folder -> INSTANCES.stream().map(folder::resolve))
                                .flatMap(instances -> children(instances).stream()),
                        Stream.of("curseforge/minecraft/Instances", "Documents/curseforge/minecraft/Instances")
                                .flatMap(instances -> children(home.resolve(instances)).stream())
                )
                .flatMap(Function.identity())
                .distinct();
    }

    private static Optional<Path> folder(String path) {
        try {
            return Optional.ofNullable(path).filter(text -> !text.isBlank()).map(Path::of).filter(Path::isAbsolute);
        } catch (InvalidPathException e) {
            // Only a suggestion is lost.
            return Optional.empty();
        }
    }

    private static List<Path> children(Path folder) {
        List<Path> children = new ArrayList<>();
        if (Files.isDirectory(folder)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder, Files::isDirectory)) {
                stream.forEach(children::add);
            } catch (IOException | DirectoryIteratorException e) {
                // Only suggestions are lost.
            }
        }
        children.sort(null);
        return children;
    }

    /**
     * Accepts the game folder, the folder of a launcher instance around it, or the mods folder itself.
     */
    static Path modsDirectory(Path chosen) throws UserException {
        return findMods(chosen).orElseThrow(() -> new UserException("error.mods.folder", chosen));
    }

    /**
     * Like {@link #modsDirectory}, but if there is no mods folder yet, returns where it belongs.
     */
    public static Path expectedMods(Path chosen) {
        return findMods(chosen).orElseGet(() -> GAME.stream()
                .map(chosen::resolve)
                .filter(Files::isDirectory)
                .findFirst()
                .orElse(chosen)
                .resolve(MODS));
    }

    /**
     * Whether the client has a folder for mods. Accepts the same folders as {@link #modsDirectory}.
     */
    public static boolean hasMods(Path chosen) {
        return findMods(chosen).isPresent();
    }

    /**
     * Returns the folder with the single-player worlds, if there is one. Accepts the same folders as
     * {@link #modsDirectory}, or the folder with the worlds itself.
     */
    public static Optional<Path> findWorlds(Path chosen) {
        return find(gameOf(chosen), WORLDS);
    }

    /**
     * Returns the folder around the one with the mods or worlds, or the given folder if it is something else.
     */
    public static Path gameOf(Path chosen) {
        Path absolute = chosen.toAbsolutePath().normalize();
        return Optional.ofNullable(absolute.getFileName())
                .map(Path::toString)
                .filter(name -> name.equalsIgnoreCase(MODS) || name.equalsIgnoreCase(WORLDS))
                .map(name -> absolute.getParent())
                .orElse(absolute);
    }

    private static Optional<Path> findMods(Path chosen) {
        return find(chosen, MODS);
    }

    private static Optional<Path> find(Path chosen, String folder) {
        Path name = chosen.getFileName();
        if (name != null && name.toString().equalsIgnoreCase(folder) && Files.isDirectory(chosen)) {
            return Optional.of(chosen);
        }
        return Stream.concat(Stream.of(chosen), GAME.stream().map(chosen::resolve))
                .map(game -> game.resolve(folder))
                .filter(Files::isDirectory)
                .findFirst();
    }

    /**
     * Reads the game version from the launcher's own files, or else from the log of the last start.
     *
     * @param directory a folder directly in the game folder, such as the one with the mods
     */
    public static GameSetup setup(Path directory) {
        Path game = directory.toAbsolutePath().normalize().getParent();
        if (game == null) {
            return GameSetup.UNKNOWN;
        }
        GameSetup setup = curseForge(readJson(game.resolve("minecraftinstance.json")));
        if (game.getParent() != null) {
            setup = setup.or(prism(readJson(game.getParent().resolve("mmc-pack.json"))));
        }
        return setup.or(log(game.resolve("logs/latest.log")));
    }

    private static GameSetup curseForge(JsonNode instance) {
        JsonNode loader = instance.path("baseModLoader");
        String name = loader.path("name").asText();
        String gameVersion = instance.path("gameVersion").asText();
        String minecraft = gameVersion.isEmpty() ? loader.path("minecraftVersion").asText() : gameVersion;
        // For example "forge-47.4.0" or, for Fabric and Quilt, also "fabric-0.16.9-1.21.1".
        String version = name.substring(name.indexOf('-') + 1);
        String suffix = "-" + minecraft;
        return new GameSetup(
                name.startsWith("fabric-") ? Loader.FABRIC
                        : name.startsWith("quilt-") ? Loader.QUILT
                        : name.startsWith("neoforge-") ? Loader.NEOFORGE
                        : name.startsWith("forge-") ? Loader.FORGE : Loader.UNKNOWN,
                minecraft,
                version.endsWith(suffix) ? version.substring(0, version.length() - suffix.length()) : version
        );
    }

    /**
     * Prism Launcher and MultiMC.
     */
    private static GameSetup prism(JsonNode instance) {
        Loader loader = Loader.UNKNOWN;
        String minecraft = "";
        String loaderVersion = "";
        for (JsonNode component : instance.path("components")) {
            String version = component.path("version").asText();
            Loader found = switch (component.path("uid").asText()) {
                case "net.fabricmc.fabric-loader" -> Loader.FABRIC;
                case "org.quiltmc.quilt-loader" -> Loader.QUILT;
                case "net.minecraftforge" -> Loader.FORGE;
                case "net.neoforged" -> Loader.NEOFORGE;
                case "net.minecraft" -> {
                    minecraft = version;
                    yield Loader.UNKNOWN;
                }
                default -> Loader.UNKNOWN;
            };
            if (found.isKnown()) {
                loader = found;
                loaderVersion = version;
            }
        }
        return new GameSetup(loader, minecraft, loaderVersion);
    }

    private static GameSetup log(Path file) {
        // The loader writes these lines first, before any chat message could imitate them.
        String text = new String(read(file, MAX_LOG_SIZE), StandardCharsets.UTF_8);
        Matcher fabric = FABRIC_LOG.matcher(text);
        if (fabric.find()) {
            return new GameSetup(
                    fabric.group(2).equals("Quilt") ? Loader.QUILT : Loader.FABRIC,
                    fabric.group(1),
                    Objects.requireNonNullElse(fabric.group(3), "")
            );
        }
        Matcher forge = FORGE_LOG.matcher(text);
        Matcher minecraft = FORGE_LOG_MINECRAFT.matcher(text);
        boolean found = forge.find();
        return new GameSetup(
                !found ? Loader.UNKNOWN
                        : forge.group(1).equals("forge") ? Loader.FORGE : Loader.NEOFORGE,
                minecraft.find() ? minecraft.group(1) : "",
                found ? forge.group(2) : ""
        );
    }

    private static JsonNode readJson(Path file) {
        ObjectMapper mapper = new ObjectMapper();
        // Without this file, the version may still be in the log.
        return Try.of(() -> read(file, MAX_INSTANCE_FILE_SIZE))
                .mapTry(mapper::readTree)
                .recover(IOException.class, e -> mapper.createObjectNode())
                .get();
    }

    /**
     * Returns the start of the file, or nothing if it cannot be read.
     */
    private static byte[] read(Path file, int limit) {
        if (!Files.isRegularFile(file)) {
            return new byte[0];
        }
        return Try.withResources(() -> Files.newInputStream(file))
                .of(input -> input.readNBytes(limit))
                .recover(IOException.class, e -> new byte[0])
                .get();
    }
}
