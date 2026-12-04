# Build, validation and delivery

## Available validation

The Maven reactor contains six modules and targets Java 17. The Maven Wrapper
selects Maven 3.9.9. Run commands from the repository root.

```powershell
.\mvnw.cmd -o --version
.\mvnw.cmd -o --batch-mode --no-transfer-progress clean verify
.\mvnw.cmd -o --batch-mode --no-transfer-progress -Pquality clean verify
```

Linux equivalents use `sh ./mvnw`. Offline mode requires cached artifacts; omit
`-o` when resolving the declared dependencies from the configured repositories.
`verify` compiles all modules, runs unit tests, builds their JARs and executes
enabled verification goals. It does not install or deploy artifacts.

The `quality` profile uses Maven PMD Plugin 3.28.0 with Java 17 syntax support.
It checks production sources for broken null checks, unclosed resources and empty
catch blocks. Every violation of the selected rules fails verification. No
baseline exclusions or allowed violations are configured. These checks are not
a substitute for tests or a complete security audit. PMD emits module-level
`target/pmd.xml` reports. The dedicated CI quality job uses `-DskipTests` because
the preceding required build job already runs the unit suite; local quality
verification above runs the tests as well.

## CircleCI workflow

`continuous-integration` runs on branch pushes without branch filters:

1. `build-and-test` starts Java 17 and a disposable PostgreSQL sidecar.
2. It restores the Maven cache before invoking the Wrapper, verifies the
   toolchain, installs PostgreSQL client/XML tooling, and checks database access.
3. A 90-second timeout bounds readiness polling and an authenticated SQL query.
   Both the outer shell and the shell inside `timeout` enable `-e` and
   `pipefail`. A failed query or timeout remains a failure through `tee`.
4. One full Maven `clean verify` runs alongside the database service. Connection
   verification is not a repository integration-test result.
5. Only after the build succeeds, the `quality` job performs static analysis.

The sidecar uses `postgres:18.7-bookworm`. Its hard-coded account is exclusively
for a disposable CI database and must never be used for deployment. The primary
container installs `postgresql-client` and `python3`; the VM job installs
`openjdk-17-jdk-headless` and `python3`. These are CI tools, not application
runtime dependencies. The libpq client need not share the server's patch version
for the readiness/authenticated-query check; no dump/restore is performed here.

## Maven caches and reports

The cache manifest hashes the root POM, all current `scheduler-*/pom.xml` files,
Wrapper properties and both Wrapper scripts in a stable C-locale order. The key
contains a format version, Linux/executor/Java-17 scope, architecture and manifest
checksum. Unit, quality, JDBC and VM/Testcontainers jobs use distinct scopes, so
PMD's dependency cache is independent. New modules outside the `scheduler-*`
layout require updating the manifest command. Changing toolchain/image families
requires updating the corresponding scope or cache-format version.

Only `~/.m2/repository` and `~/.m2/wrapper/dists` are cached. Project classes,
`target` directories, database data, test outcomes, Maven settings and credentials
are excluded. There is no broad fallback restore key. Saves occur only after
successful build/verification steps. CircleCI caches are immutable: unchanged
keys reuse their existing contents. A cache miss is normal; Maven downloads
missing dependencies. A cache is an optimization, not evidence of a new test run.

Surefire and Failsafe `TEST-*.xml` files are collected recursively from all
modules. Relative paths are preserved under `/tmp/test-results`, including module
and report-directory names, so identical filenames cannot overwrite one another.
Raw XML is uploaded both as test results and as artifacts. PMD XML and PostgreSQL
connection output are uploaded under diagnostics. The collection command uses
`when: always`; upload steps also run after normal step failures. These steps do
not turn a failed build into a successful one. Cancellation or a job timeout may
prevent collection, and a compilation failure may produce no test reports.

## Persistence integration: prepared, disabled

The pipeline parameter `run-persistence-it` defaults to `false` because the
persistence implementation, module profile and suites are not integrated into
this checkout. The active workflow does not certify migrations or repositories.
The gated workflow must become a mandatory part of normal branch validation,
and a required release gate, after persistence is integrated and validated.
It must not remain an optional substitute for a required database gate.

The configuration was aligned against the locally available database reference
`origin/feat/database` at `b211c3b` (2026-11-22). This is a potentially outdated
local reference, not a freshly retrieved remote revision. Its profile specifies
Failsafe 3.5.2, PostgreSQL `18.7-bookworm`, JDBC driver 42.7.10 and Testcontainers
2.0.5. Revalidate those settings, suite names and APIs against the actual
integrated implementation before enabling the workflow. Do not copy an older
core API or silently override a newly selected PostgreSQL image.

The root POM manages Failsafe 3.5.2 and `failIfNoTests=true`, but plugin management
alone does not execute integration tests. The persistence module must supply its
`persistence-it` profile with both `integration-test` and `verify` goals. A
preflight parses the module POM and rejects missing lifecycle bindings or a
PostgreSQL image that differs from CI. No module profile is synthesized here.

The gated workflow has two distinct executions:

| Job | Database source | Required suites |
| --- | --- | --- |
| `postgres-jdbc-integration` | External PostgreSQL sidecar via `scheduler.test.jdbc.*` | `HospitalRepositoryJdbcIT`, `ScheduleRepositoryJdbcIT`, `ConfirmationConstraintsIT` |
| `testcontainers-integration` | Docker daemon in a native Ubuntu VM; no external-JDBC properties | All three JDBC-capable suites plus `MigrationIT` |

The second job requires the first to succeed. `MigrationIT` starts its own
container and is deliberately not selected in the external-JDBC execution.
Running a sidecar or `docker info` alone is not Testcontainers verification.
Testcontainers must actually start PostgreSQL and execute the expected suites.

The report guard parses every Failsafe JUnit XML file with Python's standard
`xml.etree.ElementTree`. Each expected fully qualified suite must be present
exactly once, with a positive test count matching its testcase elements and zero
failures, errors or skips. Unsuccessful testcase elements, malformed counts/XML,
missing reports and duplicate suites also fail verification. No missing-test or
Docker-unavailable success fallback is configured.

After integration, native Docker validation is:

```bash
sh ./mvnw --batch-mode --no-transfer-progress \
  -pl scheduler-persistence -am -Ppersistence-it \
  -Dpostgres.image=postgres:18.7-bookworm clean verify
```

For a disposable external server whose role can create/drop databases:

```bash
sh ./mvnw --batch-mode --no-transfer-progress \
  -pl scheduler-persistence -am -Ppersistence-it \
  -Dit.test=HospitalRepositoryJdbcIT,ScheduleRepositoryJdbcIT,ConfirmationConstraintsIT \
  -Dscheduler.test.jdbc.url=jdbc:postgresql://127.0.0.1:5432/scheduler_ci \
  -Dscheduler.test.jdbc.user="$PGUSER" \
  -Dscheduler.test.jdbc.password="$PGPASSWORD" clean verify
```

## Images and toolchain verification

The Docker Hub tag API confirmed `cimg/openjdk:17.0` and
`postgres:18.7-bookworm` with amd64 manifests on 2026-11-29. The observed manifest
digests were respectively
`sha256:38864f760492bb9503c2a345072945429b09a11efb2d02d56bd180421fae6ca1`
and `sha256:e742a2668255221388004f3a42b6150a2103f5054ab3a4a93ae9e4f01e551c35`.
These are observations, not digest pins or evidence of a successful image pull.
The existing `17.0` tag follows Java 17 patch updates. CircleCI's machine image
catalog lists the dated `ubuntu-2404:2026.11.1` image with Docker support. The VM
job selects the amd64 Java 17 installation explicitly. Executor availability,
package installation and actual container execution require hosted verification.

## Reproducibility contract

Production algorithm runners are not available in this checkout. Existing fake
optimizer tests validate core behavior, not seven-algorithm reproducibility.

For each implemented algorithm, execute two runs sequentially with identical
instance, complete initial schedule, locked IDs, evaluator/weight configuration,
seed and deterministic quota. Create fresh run controls and random generators.
Use stable iteration and tie-breaking order. Compare both fitness values and
SHA-256 hashes of the UTF-8 output of
`CanonicalScheduleSerializer.serialize(schedule)`. Do not add a BOM, platform
line endings or execution metadata; exclude run IDs, timestamps and durations.
Retain each canonical schedule and its hash as evidence.

Use fixed iterations initially. Evaluation counts are recorded, but the current
`StoppingPolicy` has no evaluation-limit field: fixed evaluation quotas require
a separately implemented and tested limiter. Do not claim an evaluation budget
is enforced merely because the result includes an evaluation count.

Deadline verification is separate: inject a monotonic clock for deterministic
boundary tests, then check actual elapsed time with a published tolerance and an
external timeout. Include method-specific initialization, calibration, repair and
local improvement in active time. Exclude paused checkpoint waits from active
time while retaining wall time. Loading data and drawing are outside the budget.
Same seed with a time limit does not guarantee identical schedules.

## Benchmark and regression contract

Once production algorithms, evaluator, datasets and a runner are available,
configure seven isolated parallel benchmark jobs: greedy, exact, hill climbing,
simulated annealing, tabu, genetic and memetic. Each job executes its three common
reference instances sequentially using the same fixed active-time budgets and
machine class. Proposed reference sizes 6/10/15 are not existing datasets and
must be calibrated and frozen before producing results. Record JVM warm-up,
initial-schedule preparation and included initialization costs consistently.

Fail a benchmark if hard violations remain or fitness regresses against the
compatible previous release under the common hard-first/soft-second ordering.
Require matching instance/configuration hashes, evaluator version, objective
units and budget/machine definitions. Fail on missing or incompatible references
outside an explicit initial-bootstrap mode. Bootstrap must produce a separately
reviewed baseline from an identified source revision; never compare a candidate
against scores generated by that candidate in the same build. Version reference
changes instead of replacing them silently. Retain timeouts and failures; do not
select favorable seeds or rerun until a passing result appears.

Raw CSV rows should include:

```text
algorithm,instanceHash,configHash,seed,gitSha,hardViolations,softCost,
iterations,evaluations,activeNanos,wallNanos,status,stopReason,scheduleHash
```

Retain raw rows, per-run schedules and hashes, comparison tables, best/mean/sample
standard deviation, violations/durations, box plots and progress curves on
success and failure. Define quartile/tie conventions and missing statistics for
small samples. Keep tuning seeds separate from evaluation seeds. The larger
experiment programme uses 20 seeds per cell and increasing instance sizes;
the three-reference CI benchmark does not replace it. Exact-method size limits,
proof statuses and timeout gaps must be explicit. No exact-150 success or optimum
claim is inferred from a heuristic result.

These runners, seven methods, reference files, baseline scores and statistical
artifacts are not fabricated or executed by the present CI configuration.

## Native packaging and publication contract

The application is currently a placeholder without JavaFX dependencies or a
verified application assembly. No executable installer or release jobs are
enabled. A generic placeholder JAR is not a validated application installer.

Build `.deb` installers natively on Linux and `.msi` installers natively on
Windows. Verify JDK 17 and `jpackage`, Ubuntu `fakeroot`/Debian tools and a tested
WiX toolchain compatible with JDK 17 (including `candle` and `light`). Freeze
tested versions before enabling packaging. Resolve the actual application
entry point, module/class path, native JavaFX dependencies compatible with Java
17 and each OS, resources, icons and installer metadata. Bundle the runtime
using a tested `jpackage`/`jlink` configuration. Install, launch and uninstall on
clean environments without a separately installed JDK; verify configuration,
FXML/CSS/resources and native dependencies. PostgreSQL is a separate service,
not an implied component of the Java runtime bundle.

Ordinary commits run validation only. Future `main` builds publish a prerelease
only after unit, quality, both database modes, reproducibility, deadlines,
benchmarks and both native packaging/install gates pass. Version tags must
revalidate their exact source SHA through the same required gates. Apply tag
filters to every upstream job, not only the publishing job, and reject tags
whose source does not meet the protected release-source policy. Do not activate
publication while a required gate is optional, missing or disabled.

Keep release inputs immutable and tied to one source SHA. Include both
installers, actual example/reference datasets, checksums, version/source/runtime
metadata and technical installation/database instructions. Verify checksums and
download/install the produced assets. Missing assets fail publication.

Serialize publication to the shared `latest` prerelease. Inside that lock,
compare the candidate SHA with remote `main` and compare its pipeline/source
metadata with already-published metadata; reject stale or older reruns before
changing shared tags/assets. Serialization alone does not prevent an older
pipeline rerun after the queue empties. Prepare immutable release data before
the guarded shared update. Versioned releases must reject conflicting tag/SHA
or existing-asset provenance; older versions must not replace the stable latest
selection. GitHub's stable latest-release designation is distinct from a
prerelease whose tag is named `latest`.

Publishing tokens belong in a restricted CircleCI context with repository-scoped
release/content permissions. Do not expose them to ordinary branch, fork or
pull-request jobs. Restrict context access independently of YAML branch filters.
No publishing credentials, release tags, release assets or deployment success
are created by the current workflow.

## Hosted verification and account configuration

Connect repository push triggers for all branches, without a PR-only project
restriction. Confirm Linux Docker and machine executors, credits, registry access
and artifact retention. Future packaging additionally requires a supported
Windows executor. Protect branch integration using actual required job checks;
add persistence checks as mandatory after integration, then add the later
algorithm, experiment and packaging checks before enabling releases.

Use an existing CircleCI CLI to run `circleci config validate`, or use the hosted
configuration validator. No CLI installation is implied. On a normal branch
pipeline, check cache restoration before Wrapper startup, a cold cache followed
by a hit for both unit and quality scopes, SQL connection evidence, a successful
reactor build, PMD enforcement and downloadable reports. A controlled invalid
query or unavailable database must fail through `tee`; a failing test must leave
the job failed while its available XML is uploaded. Perform negative checks in
isolated validation environments, without committing intentionally failing tests.

After persistence integration, trigger a pipeline with the explicit parameter:

```json
{"run-persistence-it": true}
```

Require all three JDBC suites and all four VM/Testcontainers suites with
nonzero test counts and no skips. Confirm actual container startup and Docker
cleanup, not merely a successful Docker preflight. Verify missing profiles,
missing suite reports and failed/skipped cases produce failed jobs. Promote
these jobs into normal mandatory validation after those checks pass.

## Readiness summary

| Capability | State |
| --- | --- |
| Java 17 clean reactor/unit build, cache and report configuration | Implemented; hosted behavior must be checked for this configuration |
| Production PMD checks | Implemented; enforce selected rules without suppression |
| PostgreSQL readiness/authenticated SQL alongside Maven | Implemented; connection evidence is not a repository test result |
| Failsafe lifecycle management and per-suite XML guards | Implemented infrastructure |
| External JDBC and genuine Testcontainers suites | Gated off until persistence is integrated |
| Seven-algorithm reproducibility, deadlines and benchmark regression | Technical contract; production runners/data unavailable |
| Native installers and release publication | Technical contract; application/packaging gates unavailable |
