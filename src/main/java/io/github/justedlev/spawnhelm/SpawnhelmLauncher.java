package io.github.justedlev.spawnhelm;

/**
 * Entry point. JavaFX on the class path cannot be started from an {@code Application} subclass directly.
 */
public class SpawnhelmLauncher {

    /**
     * Prints the version and ends. The update of the portable version uses it to find out whether a new version can run
     * on this computer, so it must keep working and must not touch any data.
     */
    private static final String VERSION = "--version";

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals(VERSION)) {
            System.out.println(SpawnhelmLauncher.class.getPackage().getImplementationVersion());
            return;
        }
        SpawnhelmApplication.main(args);
    }
}
