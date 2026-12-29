package io.github.justedlev.spawnhelm.download;

import java.net.URI;
import java.time.Duration;

/**
 * Technical settings for requests to the services that provide servers, mods, and new versions of Spawnhelm. Do not log
 * this record, because an address can contain a password.
 *
 * @param mojang              the list of all Minecraft versions
 * @param forgePromotions     tells which builds of Forge are recommended
 * @param releases            the versions of Spawnhelm
 * @param stallTimeout        how long a download may receive no data
 * @param releaseCheckTimeout how long the search for a new version of Spawnhelm may take
 */
public record DownloadSettings(
        URI mojang,
        URI paper,
        URI purpur,
        URI fabric,
        URI quilt,
        URI forge,
        URI forgePromotions,
        URI neoForge,
        URI modrinth,
        URI releases,
        Duration stallTimeout,
        Duration releaseCheckTimeout
) {
}
