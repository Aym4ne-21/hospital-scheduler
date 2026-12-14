# Build, validation and delivery

## Workflow

The Java 17 / Maven 3.9.9 Wrapper reactor contains core, test support, optimizers,
persistence, experiments and the JavaFX app. Delivery preserves those boundaries.

Every branch runs build/unit tests, PMD, authenticated PostgreSQL JDBC suites,
genuine Testcontainers suites, and seven parallel algorithm benchmarks. Delivery
unit tests run without credentials or network writes. PostgreSQL remains
`postgres:18.7-bookworm`. Existing checks reject missing, failed, errored or
skipped required integration suites. Maven caching, JUnit/PMD reports and
benchmark artifacts are preserved.

## Maven caches and reports

The cache manifest hashes the root POM, all current `scheduler-*/pom.xml` files,
Wrapper properties and both Wrapper scripts in a stable C-locale order. Keys
include the format version, executor/Java-17 scope, architecture and manifest
checksum. Unit, quality, JDBC and Testcontainers jobs use distinct scopes.
New modules outside `scheduler-*` require updating the manifest; toolchain/image
family changes require updating the scope or cache-format version.

Only `~/.m2/repository` and `~/.m2/wrapper/dists` are cached. Project classes,
target directories, database data, test outcomes, Maven settings and credentials
are excluded. There is no broad fallback restore key. Saves follow successful
verification. CircleCI caches are immutable; unchanged keys reuse existing
contents. A cache miss is normal and a cache hit is not evidence of a test run.

Surefire and Failsafe `TEST-*.xml` files are collected recursively, preserving
module/report-directory paths under `/tmp/test-results` to avoid collisions.
Raw XML is uploaded as test results and artifacts. PMD XML and PostgreSQL
connection evidence are diagnostics. Collection uses `when: always`; reporting
does not turn a failed build into success. Cancellation/timeouts can prevent
collection, and compilation failures may produce no test reports. PMD checks
production correctness rules; it is not a complete security audit.

## Benchmark and reproducibility evidence

The existing ValidationCli checks same-seed canonical schedules using two
100-iteration runs on the six-request reference. Its seven isolated benchmark
jobs each run three inputs sequentially: exact uses sizes 6/8/10, other engines
use 6/30/150. Measured runs use up to 10000 iterations and one second of active
time, reject remaining hard violations, and compare soft cost with matching
algorithm/instance rows in the previous stable release or committed bootstrap.
Results, convergence history and plots remain CircleCI artifacts.

Keep seed, instance, complete initial schedule, locks, evaluator weights,
algorithm settings and deterministic quota identical for reproducibility.
Exclude timestamps/run IDs from canonical schedule hashes. Same seed with a
time limit does not guarantee identical schedules. Report active and wall time
separately; paused waits are excluded from active time. Record JVM warm-up,
seed preparation and included initialization costs consistently.

Preserve the original regression methodology: compare compatible instances,
configurations, evaluator versions, objective units, budgets and machine classes;
version reference changes, retain failures/timeouts, and keep tuning seeds
separate from evaluation seeds. The current five-column CSV does not enforce
all of this metadata compatibility, so do not claim that it does. Larger
experiments, statistics and exact-method proof statuses remain separate from
the three-input CI check; no exact-150 optimum is implied by heuristic results.

## Delivery triggers and gates

| Trigger | Validation | Delivery after all gates succeed |
| --- | --- | --- |
| Feature branch / develop | Existing complete CI workflow | No packaging or publication |
| main | Same gates | Windows MSI, Linux DEB, mutable latest prerelease |
| vMAJOR.MINOR.PATCH tag | Same gates, explicit tag filters on every prerequisite | Windows MSI, Linux DEB, immutable version release |

Both native packaging jobs require every benchmark and Testcontainers job.
Benchmarks require PMD and JDBC checks; PMD requires build/tests. Workspaces
transfer installers and measured CSVs to the publisher. Windows artifacts also
include its SHA-256 file, synthetic dataset and installation guide.

Publication validates exactly one MSI and DEB and all seven benchmark CSVs,
checks the source commit against GitHub, uploads to a draft, then publishes only
after every upload completes. Assets: installers, `benchmark-results.csv`,
`demo-6.json`, `INSTALLATION.md`, `release-manifest.json` and `SHA256SUMS`.
The manifest identifies the source commit and asset hashes. Credentials, private
plans and local connection profiles are not release inputs.

## CircleCI and GitHub setup

1. Enable this project with Linux Docker/machine executors and Windows
   `windows.medium` (`windows-server-2022-gui:current`). Confirm Windows access
   and sufficient execution credits.
2. Create the organization context **hospital-scheduler-releases**. Add
   **GH_TOKEN**, a GitHub token restricted to this repository with **Contents:
   write**, authorized for its organization as required. Only publisher jobs
   attach the context. Do not put this write token in project-wide variables or
   expose it to feature/fork builds. Restrict context access to trusted release
   operators, this project and main/version-tag pipelines using available
   security groups and expression restrictions.
3. Require CI gates in branch protection. Integrate reviewed PRs into develop,
   then main. A version release must reference a commit integrated into remote
   main; stale main pipelines cannot replace latest.
4. Review the first hosted branch, main and version-tag executions before
   declaring CD operational. Local validation cannot certify hosted images,
   context permissions, authentication or actual release uploads.

Publication shares a CircleCI serial group. Version tags must be canonical
`vMAJOR.MINOR.PATCH`, without leading zeros or suffixes. Windows MSI limits:
major/minor <= 255; patch <= 65535. Main prerelease installers use version 1.0.0;
use version tags for ordered upgrades. New Windows installers share a fixed
upgrade UUID.

The publisher resolves annotated/lightweight tags; it does not create version
tags. A complete published release rerun for the same commit preserves existing
assets. Conflicting published versions fail: issue a new version instead.
Interrupted uploads remain drafts. Retry a draft for the same source commit;
review conflicting drafts manually. Updating mutable latest temporarily makes
it a draft, so interrupted delivery can hide that prerelease until recovery.
If main advances during upload, publication stops and retains the draft.

Stable releases use GitHub's semantic-version latest policy. The latest
prerelease never becomes the stable benchmark baseline. Before the first stable
release, benchmarks use the committed, explicitly labelled bootstrap; afterward
they use `benchmark-results.csv` from GitHub's latest stable release.

## Local checks and Windows packaging

From the repository root, select JDK 17 with JAVA_HOME:

```powershell
.\mvnw.cmd -o -B -ntp -Pquality clean verify
python -m unittest discover -s scripts/tests -v
circleci config validate .circleci/config.yml
```

Offline Maven requires cached dependencies. Omit -o only when downloads are
permitted. Full persistence integration also requires Docker:

```powershell
.\mvnw.cmd -B -ntp -pl scheduler-persistence -am -Ppersistence-it clean verify
```

Installer prerequisites: JDK 17 including jpackage, and WiX **3.14.1** with
candle.exe/light.exe on PATH. CircleCI installs these in its disposable VM.

```powershell
.\scheduler-app\packaging\build-windows-installer.ps1 -Type msi -AppVersion 1.0.0
```

The script runs all tests and PMD. JVM heap/earlier-JIT settings support the
existing short wall-clock acceptance budgets without changing assertions or
deadlines. It bundles runtime JARs, Windows JavaFX natives and Java into one
application image, then wraps that same image in an MSI. No credentials or
database profiles enter the runtime input.

Output: scheduler-app/target/dist/windows. Nonempty output directories are
refused to preserve artifacts; choose another -OutputDirectory.
-Type app-image needs no WiX. After fresh full verification of the same checkout
with `"-Pquality,jpackage-input"`, -UseVerifiedBuild reuses the prepared input
without rebuilding.

Launch the portable image:

```powershell
.\scheduler-app\target\dist\windows\HospitalScheduler\HospitalScheduler.exe
```

Or install the MSI and use its Start menu shortcut. Target machines need no JDK
or Maven. Linux uses the existing native DEB script; jpackage builds on the target
OS. Installers are unsigned and Windows may show SmartScreen/publisher warnings.
Check downloads against SHA256SUMS; hashes do not replace signing.

On a clean Windows machine, verify installation, the actual window, PostgreSQL
connection, week loading/generation, optimization, candidate save/reload,
relaunch, upgrade and uninstall. Preserve database data. Creating an MSI or
starting a process alone does not establish this smoke test.

## PostgreSQL for the installed application

PostgreSQL is external: the installer never installs, resets or seeds it. Use a
compatible server (CI verifies 18.7), an existing database and a role allowed to
install btree_gist and create the application schema. Back up valuable data.
Apply the three numbered migrations using psql, Bash (Git Bash/WSL on Windows)
and sha256sum from a repository checkout:

```sh
PGHOST=127.0.0.1 PGPORT=5432 PGUSER=your_user PGDATABASE=your_database \
  bash scheduler-persistence/scripts/migrate-database.sh
```

Supply passwords privately through PostgreSQL's password mechanism or PGPASSWORD.
The script records checksums, skips matching applied migrations and rejects
changed history; it does not drop data. Review legacy manually migrated
databases before applying migration history; never reset to resolve a mismatch.

In the app, choose **PostgreSQL**, enter JDBC URL, user and password, then connect.
Profiles remain external at
`%USERPROFILE%\.config\hospital-scheduler\databases.properties`; restrict access
to that private file. Environment defaults: JDBC_DATABASE_URL (or DATABASE_URL),
PGUSER and PGPASSWORD. For Supabase, use the README's SSL/pooler instructions.
Database records and external profiles survive rebuilds and upgrades.

The delivered demo-6.json is synthetic reference data, not automatic database
initialization. Use the app's generation/save workflow for a separate
demonstration hospital week without replacing existing records.

## Release after approval

First integrate reviewed delivery changes into develop, then the approved final
develop into main through normal PRs. After main CI/delivery succeeds:

```sh
git switch main
git pull --ff-only origin main
git status --short
git log -1 --oneline
git tag -a v1.0.0 -m "Release Hospital Scheduler 1.0.0"
git push origin v1.0.0
```

Choose an unused version; never force a release tag. These are operator commands,
not permission for automation to tag/push. Inspect all hosted jobs and published
assets, verify hashes and perform the clean-machine smoke test.

References: [CircleCI Windows](https://circleci.com/docs/guides/execution-managed/using-windows/),
[CircleCI configuration](https://circleci.com/docs/reference/configuration-reference/),
[JDK 17 jpackage](https://docs.oracle.com/en/java/javase/17/docs/specs/man/jpackage.html),
[GitHub Releases API](https://docs.github.com/en/rest/releases/releases).
