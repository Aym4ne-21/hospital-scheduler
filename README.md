# Hospital Scheduler

Java 17 / JavaFX desktop application for a week of hospital appointments. The dashboard uses a simple navy and mint interface with Inter typography.

## Launch

On Linux, run `bash launch.sh`. On Windows, run `launch.cmd`. The first launch builds the application and downloads its dependencies; install JDK 17 first. A normal graphical desktop is required.

The packaged Linux application includes Java: open `scheduler-app/target/dist/linux/app-image/HospitalScheduler/bin/HospitalScheduler`. The Debian installer is in `scheduler-app/target/dist/linux/deb/`. Build these with:

```sh
bash scheduler-app/packaging/build-linux-installer.sh app-image
bash scheduler-app/packaging/build-linux-installer.sh deb
```

On Windows with JDK 17 and WiX 3 installed:

```powershell
.\scheduler-app\packaging\build-windows-installer.ps1 -Type msi
```

## Use

1. The app connects to the selected PostgreSQL profile on startup. Use **PostgreSQL** to choose local PostgreSQL or Supabase. It shows an empty disconnected state if the connection fails; it never substitutes demo records.
2. Choose an algorithm, seed, stopping budget, fitness weights and engine settings in **Optimisation**. Branch and bound is for at most 15 requests. The memetic engine uses the genetic settings plus local improvement.
3. Start a single run or a parallel race. Pause, resume and stop are available; the best timetable and curves update during execution.
4. In **Planning & Calendrier**, filter by doctor or room. Drag appointments, inspect conflicts, lock bookings, or reschedule an absence / urgent arrival using the selected algorithm. Hard violations take priority; rescheduling then prioritises preserving existing bookings.
5. Save a candidate to retain the actual winning algorithm, settings, seed, history and locks. Confirm only a timetable with zero hard violations. Confirmation replaces the previous version atomically.
6. In **Expériences**, select sizes and algorithms to compare 20 seeds per cell. Reopen the saved experiment code, export runs / summaries, inspect box plots, saved convergence curves and database aggregates. The parameter grid uses a separate generated tuning instance.
7. Select a booking and use the appointment-slip action to print through JavaFX.

Patient preferences are optional lines such as `MONDAY 09:00 11:00 2`: weekday, preferred start, preferred end and positive integer weight. Preferences affect soft cost; availability remains a hard constraint.

## PostgreSQL

The dashboard, confirmed timetable and graph use PostgreSQL. No demo data is automatically generated. The initial local records are synthetic data explicitly inserted into the database for testing, not real patient records.

To start the managed local database on Linux:

```sh
python3 scripts/local-database.py start
```

This uses a private persistent directory under `~/.local/share/hospital-scheduler/`, port 55432, and a private connection profile under `~/.config/hospital-scheduler/databases.properties`. It does not change the system PostgreSQL server on port 5432. Run `python3 scripts/local-database.py stop` to stop it.

For an existing local database or Supabase, apply the three numbered migrations:

```sh
PGHOST=127.0.0.1 PGPORT=5432 PGUSER=your_user PGDATABASE=your_database \
  bash scheduler-persistence/scripts/migrate-database.sh
```

Use `PGPASSWORD` or your normal PostgreSQL password mechanism. The database role needs permission to install `btree_gist`. Connect using the **PostgreSQL** button and a JDBC URL such as `jdbc:postgresql://127.0.0.1:5432/your_database`. Environment defaults: `JDBC_DATABASE_URL`, `PGUSER`, `PGPASSWORD`.

In **PostgreSQL**, choose `LOCAL` or `SUPABASE`, enter the PostgreSQL URL, user and database password, then connect. Profiles are saved privately and the selected one is reused at startup. Switching reloads data from the chosen database; databases are independent. A failed connection keeps the previous database active.

For Supabase, copy the **Direct connection** or **Session pooler** settings from the project **Connect** panel. Session mode on port 5432 is suitable when the desktop needs IPv4. The app enforces SSL for the Supabase profile. Transaction pooler port 6543 is also supported with JDBC prepared statements disabled (`prepareThreshold=0`). Use the database password, not the anon/publishable API key. [Supabase connection guide](https://supabase.com/docs/guides/database/connecting-to-postgres).

`DATABASE_URL=postgresql://user:password@host:5432/postgres` and `JDBC_DATABASE_URL` are both supported. `PGUSER` / `PGPASSWORD` can be separate environment values. For stronger certificate verification, provide `sslmode=verify-full` and the CA certificate settings in the URL.

Connecting reopens the matching stored hospital week and its confirmed timetable when they exist. Generated instances in PostgreSQL mode use separate hospital codes to keep their data isolated.

See the [experiments quick guide](docs/experiments.md) for comparisons, parameter tuning and saved results.

Save the hospital week, candidates and experiments to PostgreSQL to reopen them after restarting. The database prevents overlapping confirmed doctor or room reservations.

The dashboard chart counts only **confirmed appointment start dates** from SQL, grouped by hospital timezone and selected week. It excludes candidates, previews and patient availability. Confirm a timetable or press **Charger** to refresh the counts.

## Realistic local test week

The Atlas dataset is synthetic and preserves the existing starter hospital. It contains 4 departments, 12 doctors, 8 rooms, 120 patients and 150 requests. It includes repeat visits, morning/afternoon availability, preferred windows, varied durations and urgency, lunch breaks, training absences and equipment requirements.

```sh
sh mvnw -B -DskipTests -Pjpackage-input package
java -cp 'scheduler-app/target/classes:scheduler-app/target/jpackage-input/*' \
  com.hospitalscheduler.tools.PopulateDatabase --realistic --week 2026-12-14
```

The command writes only to the saved **LOCAL** profile and preserves a week that already contains requests. A feasible initial timetable is saved and confirmed, and an importable copy is written to `datasets/realistic-hospital-week.json`.

To try it in the app, select **LOCAL**, enter hospital **HOSPITAL-ATLAS**, select **14 December 2026**, and press **Charger**. The dashboard should show 150 requests, 120 patients, 12 doctors / 8 rooms, and confirmed daily counts **28 / 34 / 26 / 32 / 30**. In the calendar, filter by one doctor or room to inspect individual appointments.

For a hands-on test: run an algorithm, save its candidate, drag an unlocked appointment onto an occupied slot and observe the conflict, then try confirming it. Confirmation should be rejected while the existing confirmed timetable remains intact. Reload a saved feasible version to restore the editor. Locks prevent dragging and remain fixed during subsequent runs.

The maintained local acceptance runner exercises the same realistic week on a disposable PostgreSQL database. It checks candidate/confirmation behavior, six non-exact algorithms from a shared feasible warm start, the SA/GA race, locks, manual edits, doctor absence, urgent arrival, saved histories and a 20-seed experiment. It requires the local role to create databases; it leaves the populated hospital unchanged. After building, run:

```sh
java -Xmx1g -cp 'scheduler-app/target/test-classes:scheduler-app/target/classes:scheduler-app/target/jpackage-input/*' \
  com.hospitalscheduler.service.RealisticDatabaseAcceptance
```

## Checks and evidence

```sh
sh mvnw -B -Pquality clean verify
sh mvnw -B -pl scheduler-persistence -am -Ppersistence-it clean verify
```

The persistence profile uses real PostgreSQL via Testcontainers and requires Docker. To use a disposable native server instead, select the four JDBC suites and supply its URL:

```sh
sh mvnw -B -pl scheduler-persistence -am -Ppersistence-it \
  -Dit.test=HospitalRepositoryJdbcIT,ScheduleRepositoryJdbcIT,ConfirmationConstraintsIT,ExperimentRepositoryJdbcIT \
  -Dscheduler.test.jdbc.url=jdbc:postgresql://127.0.0.1:55441/postgres \
  -Dscheduler.test.jdbc.user=scheduler_test verify
```

`reports/validation/` contains 500 measured comparisons, statistics and plots. The included quick comparison uses 100 ms per run; demanding instances may remain infeasible within that short budget. It records those violations rather than hiding them. `reports/benchmarks/` contains three feasible reference runs and convergence plots per algorithm.

CI runs build/tests, quality, mandatory JDBC and Testcontainers checks, and parallel per-algorithm reproducibility / benchmarks. Version tags (`v1.0.0`) build Linux and Windows installers; `main` publishes a `latest` prerelease. Set `GH_TOKEN` with repository **Contents: write** permission in the restricted `hospital-scheduler-releases` CircleCI context. See [delivery setup and recovery](docs/ci-cd.md). No stable release exists yet: CI initially uses the committed greedy starting-score bootstrap, then compares against `benchmark-results.csv` from the previous stable release. Windows and hosted CI must execute on their own runners; local Linux checks do not certify Windows.

CI executor and filter syntax follows the [CircleCI Windows documentation](https://circleci.com/docs/guides/execution-managed/using-windows/) and [configuration reference](https://circleci.com/docs/reference/configuration-reference/).
