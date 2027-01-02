<div align="center">

<img src="src/main/resources/gui/assets/icon.png" alt="Spawnhelm icon" width="96" height="96">

# Spawnhelm

**Run a Minecraft server on your own PC, with the mods and the world you already play with.**

Free and open source, for Windows and Linux.

[![Latest release](https://img.shields.io/github/v/release/justedlev/spawnhelm?label=release)](https://github.com/justedlev/spawnhelm/releases/latest)
[![Platforms: Windows and Linux](https://img.shields.io/badge/platform-Windows%20%7C%20Linux-blue)](#install)
[![License: Apache 2.0](https://img.shields.io/github/license/justedlev/spawnhelm)](LICENSE)

### [Download Spawnhelm](https://github.com/justedlev/spawnhelm/releases/latest)

[Which file do I need?](#install) · [User guide](docs/user-guide.md) · [По-русски](#по-русски)

</div>

![Spawnhelm with a running server, its console, and the players online](docs/images/console.png)

Spawnhelm is a Minecraft server manager with a normal window instead of a command line. Java is included.

## Turn your game into a server

Do you play with mods, or have a single-player world that you want to share? Click **Import from client**, and Spawnhelm
creates a server that fits:

- the same Minecraft version and mod loader, and the same loader version if it is available,
- the mods that the server needs. If mods do not clearly say so, Spawnhelm asks you,
- a copy of your world. The original stays as it is.

It finds the usual folders of the official launcher, Prism Launcher, MultiMC, the Modrinth App, and CurseForge.
[How it works, and what is not copied](docs/user-guide.md#import-from-a-minecraft-client)

![Import from client: the world, the version, and the mods are filled in, and a new Fabric server is created](docs/images/import.gif)

## What else it does

- **Eight server types.** Create a Vanilla, Paper, Folia, Purpur, Fabric, Quilt, Forge, or NeoForge server, or add
  one you already have.
- **World backups.** Back up while the server is running, also on a schedule, and restore a world when you need it.
- **Mods.** Find mods on Modrinth and CurseForge and install them on a Fabric, Quilt, Forge, or NeoForge server, with the mods
  they need. Copy the ones that players need to your own game.
- **Live console.** Start, stop, and restart servers, send commands, and restart automatically after a crash.
- **Players.** See who is online, and kick, ban, or promote them.
- **Settings without text files.** Edit `server.properties`, memory limits, and the Java version of each server.
- **Resource usage.** See the CPU and memory a server uses, and the network traffic of the computer, with charts of the
  last hour.
- **Move a server.** Export a whole server to one file, and import it on another computer.
- **Start scripts.** Create a `.cmd` or `.sh` file that runs a server without Spawnhelm.
- **English and Russian.**

![The dashboard with the address for players, memory, storage, backups, and charts](docs/images/dashboard.png)

**Playing with friends:** in the same network, copy the address from the dashboard and send it to them. For players in
other places, you need to [set up port forwarding](docs/user-guide.md#play-over-the-internet) in your router.

## По-русски

Spawnhelm создаёт сервер Minecraft на вашем компьютере и управляет им в обычном окне, без командной строки. Нажмите
**Импорт из клиента**, и программа создаст сервер с вашей версией игры, нужными ему модами и копией вашего мира.

Чтобы изменить язык на русский, откройте меню в правом верхнем углу окна и выберите **Language** → **Русский**.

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

The Windows files are not signed, so Windows may show a warning before they start.

The [portable version](docs/user-guide.md#portable-version) keeps its settings and new servers in its own folder, so you
can carry it on a USB drive.

Spawnhelm was called Spawnkeeper up to version 1.2.0. [What changes for you](docs/user-guide.md#if-you-used-spawnkeeper)

If there is no release for your system yet, run Spawnhelm from source.

## Run from source

[![Build](https://github.com/justedlev/spawnhelm/actions/workflows/build.yml/badge.svg?branch=main&event=push)](https://github.com/justedlev/spawnhelm/actions/workflows/build.yml?query=branch%3Amain+event%3Apush)
[![CodeQL](https://github.com/justedlev/spawnhelm/actions/workflows/codeql.yml/badge.svg?branch=main&event=push)](https://github.com/justedlev/spawnhelm/actions/workflows/codeql.yml?query=branch%3Amain+event%3Apush)

You need JDK 25 or later. The first build downloads Maven. On Windows, use `mvnw.cmd` instead of `./mvnw`.

<!-- x-release-please-start-version -->
```bash
./mvnw package
java -jar target/spawnhelm-1.3.0.jar
```
<!-- x-release-please-end -->

## Help and documentation

If something does not work, or you miss something, please
[tell us](https://github.com/justedlev/spawnhelm/issues/new/choose).

- [User guide](docs/user-guide.md): create a server, change its settings, back up worlds, and solve common problems.
- [Development guide](docs/development.md): project structure, tests, and how to add texts or languages.
- [Release guide](docs/releasing.md): build installers and publish a version.

## License

Spawnhelm is available under the [Apache License 2.0](LICENSE). Third-party components are listed in
[NOTICE](NOTICE), with their license texts in [licenses](licenses).

Spawnhelm is not an official Minecraft product, and is not approved by or associated with Mojang or Microsoft.
