package io.github.justedlev.spawnkeeper.download;

import java.net.URI;

/**
 * Where the services are that provide servers, mods, and new versions of Spawnkeeper. Do not log this record: an
 * address can contain a password.
 *
 * @param mojang          the version manifest
 * @param forgePromotions tells which builds of Forge are recommended
 * @param releases        the versions of Spawnkeeper
 */
public record ServiceAddresses(
        URI mojang,
        URI paper,
        URI purpur,
        URI fabric,
        URI quilt,
        URI forge,
        URI forgePromotions,
        URI neoForge,
        URI modrinth,
        URI releases
) {
}
