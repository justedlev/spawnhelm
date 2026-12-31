<div align="center">

<img src="src/main/resources/gui/assets/icon.png" alt="Spawnhelm icon" width="96" height="96">

# Spawnhelm

[![Build](https://github.com/justedlev/spawnhelm/actions/workflows/build.yml/badge.svg?branch=main&event=push)](https://github.com/justedlev/spawnhelm/actions/workflows/build.yml?query=branch%3Amain+event%3Apush)
[![CodeQL](https://github.com/justedlev/spawnhelm/actions/workflows/codeql.yml/badge.svg?branch=main&event=push)](https://github.com/justedlev/spawnhelm/actions/workflows/codeql.yml?query=branch%3Amain+event%3Apush)
[![Latest release](https://img.shields.io/github/v/release/justedlev/spawnhelm?label=release)](https://github.com/justedlev/spawnhelm/releases/latest)
[![License: Apache 2.0](https://img.shields.io/github/license/justedlev/spawnhelm)](LICENSE)
[![JDK 25 or later](https://img.shields.io/badge/JDK-25%2B-blue)](#run-from-source)
[![Platforms: Windows and Linux](https://img.shields.io/badge/platform-Windows%20%7C%20Linux-blue)](#install)

A desktop manager for Minecraft servers, for Windows and Linux.

Spawnhelm was called Spawnkeeper up to version 1.2.0. [What changes for you](docs/user-guide.md#if-you-used-spawnkeeper)

</div>

If something does not work, please [report the problem](https://github.com/justedlev/spawnhelm/issues/new/choose).

![Spawnhelm with a running server, its console, and the players online](docs/images/console.png)

- **Several servers in one list.** Create a Vanilla, Paper, Folia, Purpur, Fabric, Quilt, Forge, or
  NeoForge server, or add one you already have.
- **Live console.** Start, stop, and restart servers, send commands, and restart automatically after a crash.
- **Players.** See who is online, and kick, ban, or promote them.
- **Resource usage.** See the CPU and memory a server uses, and the network traffic of the computer, with charts of the
  last hour.
- **Settings without text files.** Edit `server.properties`, memory limits, and the Java version of each server.
- **Mods.** Find mods on Modrinth and install them on a Fabric, Quilt, Forge, or NeoForge server, with the mods
  they need. Copy the ones that players need to your own game.
- **A server from your client.** Create a server that fits the Minecraft client you play with, with its mods and a copy
  of your single-player world.
- **Mods from your client.** Copy the mods that the server needs too from the Minecraft client you play with.
- **World backups.** Back up while the server is running, and restore a world when you need it.
- **Move a server.** Export a whole server to one file, and import it on another computer.
- **Start scripts.** Create a `.cmd` or `.sh` file that runs a server without Spawnhelm.
- **English and Russian.**

Чтобы изменить язык на русский, откройте меню в правом верхнем углу окна и выберите
**Language** → **Русский**.

## Install

Download the file for your system from the [releases page](https://github.com/justedlev/spawnhelm/releases):

| System | File |
|---|---|
| Windows | `.exe` |
| Ubuntu, Debian | `.deb` |
| Fedora and similar | `.rpm` |
| Windows, without installation | `-portable-windows.zip` |
| Linux, without installation | `-portable-linux.tar.gz` |

Later versions can be [installed from inside Spawnhelm](docs/user-guide.md#update-spawnhelm).

Java is included. The Windows files are not signed, so Windows may show a warning before they start.

The [portable version](docs/user-guide.md#portable-version) keeps its settings and new servers in its own folder, so you
can carry it on a USB drive.

If there is no release for your system yet, run Spawnhelm from source.

## Run from source

You need JDK 25 or later. The first build downloads Maven. On Windows, use `mvnw.cmd` instead of `./mvnw`.

<!-- x-release-please-start-version -->
```bash
./mvnw package
java -jar target/spawnhelm-1.2.1.jar
```
<!-- x-release-please-end -->

## Documentation

- [User guide](docs/user-guide.md): create a server, change its settings, back up worlds, and solve common problems.
- [Development guide](docs/development.md): project structure, tests, and how to add texts or languages.
- [Release guide](docs/releasing.md): build installers and publish a version.

## License

Spawnhelm is available under the [Apache License 2.0](LICENSE). Third-party components are listed in
[NOTICE](NOTICE), with their license texts in [licenses](licenses).

Spawnhelm is not an official Minecraft product, and is not approved by or associated with Mojang or Microsoft.
