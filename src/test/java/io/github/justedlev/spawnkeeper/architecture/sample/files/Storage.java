package io.github.justedlev.spawnkeeper.architecture.sample.files;

import io.github.justedlev.spawnkeeper.architecture.sample.model.Profile;
import io.github.justedlev.spawnkeeper.architecture.sample.server.Server;

public record Storage(Profile profile, Server server) {
}
