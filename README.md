# Demo Video 
https://github.com/user-attachments/assets/45ed0f23-488c-4622-98ec-828e55d5d0aa

# Hospital Scheduler

A Java 17 / JavaFX desktop app for planning hospital outpatient appointments. Manage doctors, rooms, patients and requests; generate and compare schedules with seven optimization algorithms; adjust the timetable and save confirmed appointments in PostgreSQL.

## Run after cloning

Install **JDK 17**, **Git**, and **Docker with Compose v2**. Start Docker Desktop on Windows/macOS, or the Docker service on Ubuntu. An internet connection is needed for the first build and container download. Maven and JavaFX are downloaded automatically; no IDE or separate Maven installation is needed.

Clone the repository, then run the command for your system from its root:

```bash
git clone https://github.com/Aym4ne-21/hospital-scheduler.git
cd hospital-scheduler
```

| System | First launch | Later launches |
| --- | --- | --- |
| Windows 10/11, x64 | `launch.cmd --setup-local` | `launch.cmd` |
| Ubuntu desktop, x64 | `bash launch.sh --setup-local` | `bash launch.sh` |
| macOS, Intel or Apple Silicon | `bash launch.sh --setup-local` | `bash launch.sh` |

In Windows PowerShell, prefix the command with `.\`, for example `.\launch.cmd --setup-local`.

On Ubuntu, install the desktop prerequisites with:

```bash
sudo apt update
sudo apt install openjdk-17-jdk libgtk-3-0
```

Install Docker Engine and its Compose plugin using the [Docker Ubuntu instructions](https://docs.docker.com/engine/install/ubuntu/). On Windows/macOS, install [Docker Desktop](https://docs.docker.com/desktop/). Set `JAVA_HOME` to your JDK 17 directory if Java cannot be found. On Apple Silicon, use an ARM64 JDK; on Intel machines, use an x64 JDK.

Before setup, check that `docker compose version` and `docker info` work from your terminal. A Docker socket permission error on Ubuntu requires completing Docker's user-access setup before running the app's setup command. Docker Desktop must use Linux containers for PostgreSQL.

**First setup** builds the app, generates a private database password, starts Docker PostgreSQL, applies migrations, inserts synthetic Atlas hospital data, saves a feasible initial timetable and opens the app. The data contains **12 doctors, 8 rooms, 120 patients and 150 appointment requests** for the current week. The initial dashboard reads this data from PostgreSQL. Running setup again preserves existing records and saved schedules.

The default hospital is **HOSPITAL-ATLAS**. To reopen another week, enter its Monday in the top bar and click **Load**. Setup adds data for the current week; previous weeks remain available. To configure the database without opening a window, use `launch.cmd --setup-only` or `bash launch.sh --setup-only`.

This is a desktop application; Android, iOS and browser execution are outside its scope. Native packages must match the target OS and CPU architecture. Windows/macOS builds require validation on those systems.

## Local database

The configuration is in `scheduler-persistence/compose.yaml`; private settings are generated in `scheduler-persistence/.env`. The default endpoint is `127.0.0.1:55432`, database `hospital_scheduler`, user `scheduler`. The app saves its connection profile under `~/.config/hospital-scheduler/databases.properties` (`%USERPROFILE%\.config\hospital-scheduler\databases.properties` on Windows).

Run these commands from the repository root on any system:

```bash
docker compose -f scheduler-persistence/compose.yaml up -d --wait
docker compose -f scheduler-persistence/compose.yaml ps
docker compose -f scheduler-persistence/compose.yaml logs --tail=50 postgres
docker compose -f scheduler-persistence/compose.yaml stop
```

Start Docker and run `up -d --wait` before launching the app after restarting your computer. The named Docker volume retains records when the container is stopped or removed. `docker compose ... down -v` deletes that database volume.

If port 55432 is occupied, edit `PROJECT15_DB_PORT` in `scheduler-persistence/.env` and rerun `--setup-local`. Keep the password unchanged for an existing volume. To apply migrations manually:

```bash
docker compose -f scheduler-persistence/compose.yaml exec -T postgres bash /workspace/scripts/migrate-database.sh
```

**Existing PostgreSQL / Supabase:** apply the three SQL migrations in `scheduler-persistence/src/main/resources/db/migration/` in numbered order to an empty database, wrapping each script in `BEGIN;` and `COMMIT;`, then launch normally and use **PostgreSQL** to enter its URL, username and password. Supabase uses the database connection from its **Connect** panel and the database password; the app enables SSL. A local Docker database is unnecessary when using a remote database. For an already managed schema, use the migration script rather than reapplying SQL directly.

`JDBC_DATABASE_URL` / `DATABASE_URL`, `PGUSER` and `PGPASSWORD` override the saved startup profile. Remove the URL overrides before running `--setup-local`. If connection fails, check Docker, the port and the selected profile; the app does not substitute in-memory demo records.

## Build desktop installers

Build each installer **on its target operating system** with JDK 17. JavaFX native libraries are selected automatically by Maven. Installers include a Java runtime; end users do not need a JDK. PostgreSQL remains separate: run the repository's local setup once, or connect to an existing local/remote database through **PostgreSQL**.

**Windows `.exe` or `.msi`:** install WiX Toolset **3.x**, with `candle.exe` and `light.exe` on `PATH`. In PowerShell:

Set `JAVA_HOME` to the JDK 17 directory before running the packaging script.

```powershell
powershell -ExecutionPolicy Bypass -File .\scheduler-app\packaging\build-windows-installer.ps1 -Type exe -AppVersion 1.0.0
# Replace exe with msi for an MSI installer, or app-image for a portable folder (no WiX needed).
```

Output: `scheduler-app/target/dist/windows/`. A portable `HospitalScheduler` folder must be distributed in full, including its runtime.

**Ubuntu `.deb`:** install the packaging tools, then build and install:

```bash
sudo apt install fakeroot dpkg-dev
bash scheduler-app/packaging/build-linux-installer.sh deb 1.0.0
sudo apt install ./scheduler-app/target/dist/linux/deb/*.deb
```

Use `app-image` instead of `deb` to create a portable Linux folder. Output: `scheduler-app/target/dist/linux/<type>/`.

**macOS `.dmg`:** use a JDK matching the Mac's architecture:

```bash
bash scheduler-app/packaging/build-macos-installer.sh dmg 1.0.0
```

Open the generated DMG and copy **HospitalScheduler.app** to Applications. Use `pkg` for a PKG installer or `app-image` for an application bundle. Output: `scheduler-app/target/dist/macos/<type>/`. Local builds are unsigned; public distribution requires Apple signing and notarization.

Packaging scripts run tests and quality checks before creating the installer. Move or remove an existing output folder before building the same package again. **Publish installers as GitHub Release assets, not committed binaries.** Build output, passwords and database volumes are excluded from Git.

Platform packaging details: [JDK 17 jpackage](https://docs.oracle.com/en/java/javase/17/docs/specs/man/jpackage.html), [JavaFX Maven setup](https://openjfx.io/openjfx-docs/).

## Publish a release

CircleCI runs the tests, quality checks, PostgreSQL integration suites and seven algorithm benchmarks. Successful `main` builds produce Windows MSI and Ubuntu DEB installers and publish a `latest` prerelease. A `vMAJOR.MINOR.PATCH` tag on a commit merged into `main` publishes a versioned release. macOS packages are built separately on a Mac.

Before publishing, the repository owner must configure a repository-scoped GitHub token with **Contents: Read and write** as **`GH_TOKEN`** in the CircleCI context **`hospital-scheduler-releases`**. Limit context access to trusted release operators and this project. Without that token, application checks and packaging can pass while publishing fails.

After merging into `main` and passing CI, create a new version tag, for example:

```bash
git switch main
git pull --ff-only origin main
git tag -a v1.0.0 -m "Hospital Scheduler 1.0.0"
git push origin v1.0.0
```

Choose an unused version. CI attaches installers, the sample dataset, installation instructions, measured benchmark results and checksums to GitHub Releases. If publication fails, inspect the `publish-release` job, correct the configuration and rerun the failed job. Never commit tokens or installer binaries.

## Verify and project documents

```bash
sh mvnw -B -Pquality clean verify
# Docker must be running for PostgreSQL integration tests:
sh mvnw -B -pl scheduler-persistence -am -Ppersistence-it verify
python3 -m unittest discover -s scripts/tests
```

On Windows, replace `sh mvnw` with `.\mvnw.cmd` and use `python` if `python3` is unavailable. Tests and benchmarks generate reports under ignored build/output directories; CI keeps them as artifacts.

- [Database, Branch and Bound, and Tabu Search report](docs/database-report.md)
- [Experiments guide](docs/experiments.md)
