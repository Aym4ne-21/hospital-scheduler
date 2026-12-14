-- J2-IL: saved candidates, confirmed reservations and shared-core result storage.
SET LOCAL search_path = hospital, public;

CREATE TABLE algorithm (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE,
    name text NOT NULL,
    version text NOT NULL
);

CREATE TABLE schedule_week (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE,
    hospital_id bigint NOT NULL REFERENCES hospital(id),
    starts_on date NOT NULL CHECK (isfinite(starts_on) AND extract(isodow FROM starts_on) = 1),
    UNIQUE (hospital_id, starts_on)
);

-- Each row is a saved version; several candidates can belong to the same week.
CREATE TABLE schedule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE,
    schedule_week_id bigint NOT NULL REFERENCES schedule_week(id),
    algorithm_id bigint NOT NULL REFERENCES algorithm(id),
    parameters jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(parameters) = 'object'),
    random_seed bigint NOT NULL,
    -- Optional scalar retained for the shared repository's legacyFitness accessor.
    final_fitness numeric,
    hard_violations integer CHECK (hard_violations >= 0),
    soft_cost double precision CHECK (soft_cost >= 0 AND soft_cost < 'Infinity'::double precision),
    optimizer_status text,
    time_zone text,
    CONSTRAINT schedule_fitness_pair CHECK
        ((hard_violations IS NULL) = (soft_cost IS NULL)),
    status text NOT NULL DEFAULT 'DRAFT'
        CHECK (status IN ('DRAFT', 'RUNNING', 'CANDIDATE', 'CONFIRMED', 'ARCHIVED')),
    created_at timestamptz NOT NULL DEFAULT current_timestamp CHECK (isfinite(created_at)),
    CONSTRAINT schedule_fitness_value CHECK (final_fitness IS NULL OR
        (final_fitness >= 0 AND final_fitness < 'Infinity'::numeric)),
    CONSTRAINT schedule_final_result CHECK
        (status NOT IN ('CANDIDATE', 'CONFIRMED') OR final_fitness IS NOT NULL
         OR (hard_violations IS NOT NULL AND soft_cost IS NOT NULL))
);

-- Candidates must be structurally valid, but may contain resource conflicts.
CREATE TABLE candidate_assignment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schedule_id bigint NOT NULL REFERENCES schedule(id),
    request_id bigint NOT NULL REFERENCES appointment_request(id),
    doctor_id bigint NOT NULL REFERENCES doctor(id),
    room_id bigint NOT NULL REFERENCES room(id),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    occupied_at tstzrange GENERATED ALWAYS AS (tstzrange(starts_at, ends_at, '[)')) STORED,
    locked boolean NOT NULL DEFAULT false,
    CONSTRAINT candidate_assignment_bounds CHECK
        (isfinite(starts_at) AND isfinite(ends_at) AND ends_at > starts_at),
    UNIQUE (schedule_id, request_id),
    -- Lets the reservation FK protect the exact saved assignment being confirmed.
    UNIQUE (id, request_id, doctor_id, room_id, starts_at, ends_at)
);

CREATE TABLE confirmed_appointment (
    candidate_assignment_id bigint PRIMARY KEY,
    request_id bigint NOT NULL UNIQUE,
    doctor_id bigint NOT NULL,
    room_id bigint NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    occupied_at tstzrange GENERATED ALWAYS AS (tstzrange(starts_at, ends_at, '[)')) STORED,
    confirmed_at timestamptz NOT NULL DEFAULT current_timestamp CHECK (isfinite(confirmed_at)),
    CONSTRAINT confirmed_appointment_assignment_fkey
        FOREIGN KEY (candidate_assignment_id, request_id, doctor_id, room_id, starts_at, ends_at)
        REFERENCES candidate_assignment(id, request_id, doctor_id, room_id, starts_at, ends_at),
    CONSTRAINT confirmed_appointment_bounds CHECK
        (isfinite(starts_at) AND isfinite(ends_at) AND ends_at > starts_at),
    CONSTRAINT confirmed_doctor_no_overlap
        EXCLUDE USING gist (doctor_id WITH =, occupied_at WITH &&),
    CONSTRAINT confirmed_room_no_overlap
        EXCLUDE USING gist (room_id WITH =, occupied_at WITH &&)
);

CREATE INDEX schedule_week_status_idx ON schedule(schedule_week_id, status);
CREATE INDEX schedule_algorithm_idx ON schedule(algorithm_id);
CREATE INDEX candidate_assignment_request_idx ON candidate_assignment(request_id);
CREATE INDEX candidate_assignment_doctor_time_idx ON candidate_assignment(doctor_id, starts_at);
CREATE INDEX candidate_assignment_room_time_idx ON candidate_assignment(room_id, starts_at);
CREATE INDEX confirmed_appointment_doctor_time_idx ON confirmed_appointment(doctor_id, starts_at);
CREATE INDEX confirmed_appointment_room_time_idx ON confirmed_appointment(room_id, starts_at);

COMMENT ON TABLE candidate_assignment IS
    'Saved proposed assignments; overlapping resources are allowed for optimization and fitness evaluation.';
COMMENT ON TABLE confirmed_appointment IS
    'Operational reservations referencing exact saved assignments; global GiST doctor/room exclusions reject overlaps and permit adjacency.';

-- Store the existing core result contract without additional schema migrations.
CREATE TABLE schedule_fitness_history (
    schedule_id bigint NOT NULL REFERENCES schedule(id),
    iteration integer NOT NULL CHECK (iteration >= 0),
    hard_violations integer NOT NULL CHECK (hard_violations >= 0),
    soft_cost double precision NOT NULL CHECK (soft_cost >= 0 AND soft_cost < 'Infinity'::double precision),
    PRIMARY KEY (schedule_id, iteration)
);

CREATE TABLE schedule_execution (
    schedule_id bigint PRIMARY KEY REFERENCES schedule(id),
    stop_reason text NOT NULL CHECK (stop_reason IN
        ('TIME_LIMIT', 'ITERATION_LIMIT', 'STAGNATION_LIMIT', 'COMPLETED',
         'LOCAL_OPTIMUM', 'EXHAUSTIVE_SEARCH', 'CANCELLED', 'INTERRUPTED')),
    completed_iterations integer NOT NULL CHECK (completed_iterations >= 0),
    evaluation_count bigint NOT NULL CHECK (evaluation_count >= 0),
    active_seconds bigint NOT NULL CHECK (active_seconds >= 0),
    active_nanos integer NOT NULL CHECK (active_nanos BETWEEN 0 AND 999999999),
    wall_seconds bigint NOT NULL CHECK (wall_seconds >= 0),
    wall_nanos integer NOT NULL CHECK (wall_nanos BETWEEN 0 AND 999999999),
    CHECK ((active_seconds, active_nanos) <= (wall_seconds, wall_nanos))
);

CREATE TABLE schedule_fitness_detail (
    schedule_id bigint NOT NULL REFERENCES schedule(id),
    iteration integer NOT NULL CHECK (iteration >= -1),
    position integer NOT NULL CHECK (position >= 0),
    constraint_id text NOT NULL CHECK (length(btrim(constraint_id)) > 0),
    violation_count integer NOT NULL CHECK (violation_count > 0),
    request_ids bigint[] NOT NULL CHECK (array_position(request_ids, NULL) IS NULL),
    PRIMARY KEY (schedule_id, iteration, position)
);

COMMENT ON TABLE schedule_execution IS
    'OptimizationResult execution metadata; durations preserve Java seconds and nanoseconds without rounding.';
COMMENT ON COLUMN schedule_fitness_detail.iteration IS
    '-1 denotes final fitness; nonnegative values are positions in OptimizationResult.history.';
COMMENT ON COLUMN schedule_fitness_detail.position IS
    'Retains diagnostic list order; request_ids retains the associated request ID set.';
