package io.github.justedlev.spawnkeeper.architecture.sample.files;

import io.github.justedlev.spawnkeeper.architecture.sample.server.Server;

public class NewStorage {

    /**
     * Neither the array nor the nested class may hide the dependency.
     */
    public record Entry(Server[] servers) {
    }
}
