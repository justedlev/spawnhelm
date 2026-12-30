package io.github.justedlev.spawnhelm.architecture.sample.files;

import io.github.justedlev.spawnhelm.architecture.sample.model.Profile;
import io.github.justedlev.spawnhelm.architecture.sample.server.Server;

public record Storage(Profile profile, Server server) {
}
