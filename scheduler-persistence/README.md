# Scheduler persistence — Day 1 and Day 2

PostgreSQL schema, JDBC repositories, local database setup and integration tests.
The schema follows Ilyass's J1-IL and J2-IL tasks in the Hospital Scheduler plan.

## Two migrations

- `V001__hospital.sql`: hospital, departments, specialties, doctors, rooms,
  equipment, patients, requests, availability, absences, breaks, preferences,
  foreign keys, duration checks and `btree_gist`.
- `V002__schedules.sql`: algorithms, weeks, candidate versions, assignment batches,
  confirmed reservations with doctor/room GiST exclusions, and the existing core
  score/result fields. Candidate conflicts remain allowed.

There are no experiment tables or demo seeds; those belong to later days.
The small demo dataset marker in V001 only anticipates later dataset ownership.
Operational confirmation transactions remain application work.

This is a replacement development baseline. Databases using the previous
migration filenames/checksums need a fresh database; retain any needed data
before switching. The runner deliberately rejects changed applied migrations.
It does not reset existing databases.

## Local database

From this directory:

```bash
cp .env.example .env
# Set a local POSTGRES_PASSWORD in .env.
bash scripts/docker-database.sh up
bash scripts/docker-database.sh migrate
bash scripts/docker-database.sh status
```

The default endpoint is `127.0.0.1:55432`. Stopping with
`bash scripts/docker-database.sh down` retains the database volume.

## Verify

From the repository root:

```bash
bash mvnw verify
bash mvnw -Ppersistence-it clean verify
```

The integration profile requires Docker. It checks fresh installation, Day 1 to
Day 2 upgrade, replay/checksum protection, hospital CRUD, candidate batches,
core-result round trips, confirmations, concurrency and rollback.

See [setup](docs/database-setup.md), [schema](docs/database-schema.md),
[team setup](docs/team-setup.md) and [decisions](docs/decisions.md).

## Experiment results

See [experiment storage and the exact reference](docs/experiment-storage.md) for the V003 migration, repository API, six-request optimum and remaining integration work.
