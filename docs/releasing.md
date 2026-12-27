# Release guide

## Publish a version

Releases are prepared by [release-please](https://github.com/googleapis/release-please), which runs as the
`justedlev[bot]` GitHub App.

1. Open each pull request into `develop`, and give it a title in the
   [Conventional Commits](https://www.conventionalcommits.org) format. The title becomes the line in the changelog:

   | Title | Next version after 1.0.0 |
   |---|---|
   | `fix: ...`, `build: ...`, `refactor: ...` | 1.0.0 → 1.0.1 |
   | `feat: ...` | 1.0.0 → 1.1.0 |
   | `feat!: ...` | 1.0.0 → 2.0.0 |
   | `docs: ...`, `test: ...`, `ci: ...`, `chore: ...`, `style: ...` | No release |

   A scope is optional, for example `build(deps): ...`. The **PR Title** workflow rejects other types and formats, and
   checks again when you edit the title.

2. Approve the pull request, and it is merged with a squash. If you merge by hand, also choose **Squash and merge**:
   with a merge commit, the changelog lists the change twice. If you correct the title after approving, Auto Merge uses
   the new one. Wait for its run to finish before you merge by hand.
3. To release the changes, open a pull request from `develop` into `main` and approve it. It is merged with a merge
   commit. If you merge by hand, choose **Create a merge commit**: a squash splits the histories of the two branches, and
   later merges between them conflict.
4. The bot opens a pull request into `main` named `chore: release v...` and keeps it up
   to date. It contains the new version and the changelog.
5. Approve that pull request. It merges automatically and creates the release.
6. The workflow builds the installers and the portable archives and adds them to the release after a few minutes.
7. The bot also opens a pull request from `main` into `develop`, which brings the new version and the changelog there.
   Approve it before the next release. It is also merged with a merge commit.

To correct a changelog line after merging, add this to the description of the merged pull request, and run the
**Release** workflow again:

```text
BEGIN_COMMIT_OVERRIDE
feat: the corrected line
END_COMMIT_OVERRIDE
```

### Choose the version yourself

To publish another version than the one in the table, add this to the description of a pull request before you merge it
into `develop`:

```text
BEGIN_COMMIT_OVERRIDE
chore: release 2.0.0

Release-As: 2.0.0
END_COMMIT_OVERRIDE
```

Versions below 1.0.0 were betas, and GitHub shows them as **Pre-release**.

Do not add a suffix such as `-beta` to a version, because the Windows installer accepts only numbers.

### Problems

If the pull request from `main` into `develop` has conflicts, close it. Create a branch from `develop`, merge `main` into
it, and open a pull request from that branch. Approve it while it is a draft, because Auto Merge would squash it, then
mark it as ready and choose **Create a merge commit**.

If an installer fails to build, open the failed run in **Actions** and click **Re-run failed jobs**.

If the application does not start after it is installed, the run also fails, and no installers are added to the release.
Running the job again helps only if the cause was temporary, such as a failed download. Otherwise, fix the problem and
release a new version.

## Workflows

| Workflow | When it runs | What it does |
|---|---|---|
| Build | Pull requests, `develop`, and `main` | Builds and tests on Linux and Windows with JDK 25 |
| PR Title | Pull requests, also when the title is edited | Checks that the title follows the Conventional Commits format, with a type from the table above, and that a waiting squash uses this title |
| CodeQL | Pull requests, `develop`, `main`, and every week | Looks for security problems in the code |
| Installers | Releases, and pull requests that change packaging, `pom.xml`, or the workflow itself | Builds the installers and portable archives, then installs and starts each of them |
| Release | `main` | Maintains the release pull request, publishes the release with its installers, and opens the pull request that merges it back into `develop` |
| Auto Merge | An approving review, or an edited title | After an approval, merges the pull request once all requirements are met: with a merge commit between `develop` and `main`, and with a squash otherwise. An edited title only updates a squash that is already waiting |
| Auto Assign Assignee | A new pull request | Assigns it to the repository owner |
| PR Auto Labeler | Pull requests | Adds labels based on the changed files, using the rules in `.github/labeler.yml` |

Dependabot opens pull requests into `develop` for new versions of libraries and actions every week. GitHub always opens
its security updates into the default branch, `main`.

## Set up the bot

The Release and Auto Merge workflows need the GitHub App to be installed in the repository with write access to
contents, issues, pull requests, and workflows. They also need two repository secrets:

| Secret | Value |
|---|---|
| `GH_APP_CLIENT_ID` | Client ID from the settings page of the app |
| `GH_APP_PRIVATE_KEY` | Complete contents of a private key (`.pem`) created there |

## Test the installers without a release

On GitHub, open **Actions**, choose **Installers**, and click **Run workflow**. The installers are attached to the
finished run. An installer that does not pass its test is not attached.

Each installer and portable archive must stay open for 20 seconds:

| Type | Where it is tested |
|---|---|
| `exe` | On the Windows runner, installed silently over version 1.0.0. The old files must be gone, the included Java must work, the main window must be open, the files in `.spawnkeeper` must be moved, and that folder must be gone. Then a second installer with a higher version updates it, in the default folder and in another one. The settings must stay after the update, and be gone after uninstalling, but the list of servers must not |
| `deb` | On the Ubuntu runner, on a virtual display |
| `rpm` | In a container with the latest Fedora, on a virtual display. Only the dependencies the package names are installed before it, so a missing one is noticed |
| `zip`, `tar.gz` | On the runner that built it. All data must stay in the folder of the application |

## Build an installer on your computer

An installer or portable archive can only be built on the system it is for. You need JDK 25, with `JAVA_HOME` pointing to it, and the
tools for the package type:

| Type | System | Tools |
|---|---|---|
| `deb` | Ubuntu, Debian | `fakeroot` |
| `rpm` | Fedora and similar | `rpm-build` |
| `exe` | Windows, in Git Bash | WiX Toolset 3 |
| `tar.gz` (portable) | Linux | None |
| `zip` (portable) | Windows, in Git Bash | None |

```bash
packaging/build-installer.sh deb
```

The result is saved in `target/installer`.

## Good to know

- **Java runtime.** The installers include Java 25, which also runs the Minecraft servers by default. If a future
  Minecraft version needs a newer Java, change `java-version` in `.github/workflows/installers.yml`, and in
  `build.yml` and `codeql.yml`.
- **Linux compatibility.** The Linux packages are built on the oldest Ubuntu version GitHub offers, because they depend
  on the library versions of the build system. A package built on a new system may not install on an older one.
- **Windows upgrades.** Never change `--win-upgrade-uuid` in `packaging/build-installer.sh`. Windows uses it to replace
  the previous version.
- **Updates from inside the application.** Installed copies look for the file of their package type by its name, and
  check it with the SHA-256 checksum that GitHub shows for it. Do not rename the files of a release, or older versions
  no longer offer the update. If a name must change, change `PackageType` too, and expect that users of older versions have
  to update by hand. The files are not signed, so the update is only as safe as the GitHub account and the workflows
  that publish it. See the [development guide](development.md#updates-of-spawnkeeper).
- **Failed updates on Windows.** The installer of jpackage removes the previous version before its transaction begins,
  so a failure would leave no version. `packaging/change-installer.sh` changes the template `main.wxs` of the JDK, so
  that Windows brings the previous version back. If a new JDK has another template, the build stops with an error. Then
  compare the template and adapt the script.
- **Settings on Windows.** The settings of the user are in the installation folder. The installer of jpackage deletes that
  whole folder when a version is removed, also during an update. `packaging/change-installer.sh` turns this off for
  updates: it clears the property with the folder if `UPGRADINGPRODUCTCODE` is set, and the installer then removes only its
  own files. Uninstalling still deletes the folder with the settings. This rule is in the installer of the version that is
  removed, so a mistake in it only shows in the update after the next one, and cannot be corrected anymore. The test
  with a second installer covers it. Never release if that test fails.
- **Installation folder on Windows.** jpackage does not remember a folder that the user has chosen. The changed template
  saves it in the registry, in `HKCU\Software\justedlev\Spawnkeeper`, so that updates use it again.
- **Third-party licenses.** The packages include `NOTICE` and the `licenses` folder. When you add, remove, or replace a
  dependency, update both. Include the libraries, fonts, and icons that the dependency brings with it.
- **Signing.** The Windows installer and portable version are not signed. Signing needs a code signing certificate.
