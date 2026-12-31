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
| Installers | Releases, and pull requests that change packaging, the package `update`, `pom.xml`, or the workflow itself | Builds the installers and portable archives, then installs, starts, and updates each of them |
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

The `exe`, `deb`, and `rpm` files are installed over a version from the time when the application was called
Spawnkeeper. They must remove it, and the first start must take over its data. For the Linux packages,
`packaging/change-package.sh` adds the necessary lines to the templates of jpackage. If a new JDK changes these
templates, the build stops. The version in `Obsoletes` is fixed, because 1.2.0 is the last version with the old name.

The workflow also builds the same application as version 99.0.0, which is not attached to the run. For `exe`, it checks
that the data and the log files stay when this version is installed as an update, when it is uninstalled, and when it
replaces version 1.2.1.

`packaging/test-update.sh` then updates each type to version 99.0.0 from inside the application. The real launcher starts
the class `InstalledUpdate`, which does the same as the **Update** button but gets the file from a local web server. The
new version must start by itself, and the data must stay. The other cases are:

| Type | What is tested too |
|---|---|
| `exe` | An installer that fails, after which the current version starts again, and an installation folder that the user has chosen |
| `deb` | The refusal of `pkexec`, and then the real `pkexec` with a rule that allows it without a password |
| `rpm` | Nothing else. The container has no service for `pkexec`, so a small script replaces it |
| `zip`, `tar.gz` | The old version is deleted, but not the files that the user has added |

The tests do not cover the window that asks for a password, and the windows of the installer.

Each installer and portable archive must stay open for 20 seconds:

| Type | Where it is tested |
|---|---|
| `exe` | On the Windows runner, installed silently. The main window must be open |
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
- **Update from inside the application.** Installed versions look for the names that the files of a release have now, so
  renaming the files hides the **Update** button in all of them. The portable version reads the archive and
  `Spawnhelm.cfg` in the format of jpackage. If a new JDK changes it, `packaging/test-update.sh` fails, and versions that
  are already installed can only be updated by hand. An update does not replace the launcher of the portable version.
- **Installation folder on Windows.** `packaging/keep-data.sh` saves the chosen folder in the registry, in
  `HKCU\Software\justedlev\Spawnhelm`. The next installer uses it, because an update from inside does not ask for it.
- **Data on Windows.** When the installer of jpackage removes a version, also during an update, it deletes the
  installation folder with everything in it. `packaging/keep-data.sh` changes the template `main.wxs`, so that only
  installed files are removed. It also stops version 1.2.1 from deleting its folder, `AppData/Local/Spawnhelm`, where
  newer versions keep their data. This works only during an update, not if the user uninstalls version 1.2.1. If a new
  JDK changes the template or the name of the property, the build stops.
- **Third-party licenses.** The packages include `NOTICE` and the `licenses` folder. When you add, remove, or replace a
  dependency, update both. Include the libraries, fonts, and icons that the dependency brings with it.
- **Signing.** The Windows installer and portable version are not signed. Signing needs a code signing certificate.
