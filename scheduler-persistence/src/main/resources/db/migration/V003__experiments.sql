SET LOCAL search_path = hospital, public;

CREATE TABLE experiment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE CHECK (length(btrim(code)) > 0),
    name text NOT NULL CHECK (length(btrim(name)) > 0),
    settings jsonb NOT NULL CHECK (jsonb_typeof(settings) = 'object'),
    created_at timestamptz NOT NULL DEFAULT current_timestamp CHECK (isfinite(created_at))
);

CREATE TABLE experiment_instance (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    experiment_id bigint NOT NULL REFERENCES experiment(id),
    code text NOT NULL CHECK (length(btrim(code)) > 0),
    hospital_id bigint NOT NULL REFERENCES hospital(id),
    starts_on date NOT NULL CHECK (isfinite(starts_on) AND extract(isodow FROM starts_on) = 1),
    request_count integer NOT NULL CHECK (request_count >= 0),
    dataset jsonb NOT NULL CHECK (jsonb_typeof(dataset) = 'object'),
    UNIQUE (experiment_id, code),
    UNIQUE (id, experiment_id)
);

CREATE TABLE experiment_run (
    experiment_id bigint NOT NULL REFERENCES experiment(id),
    instance_id bigint NOT NULL,
    schedule_id bigint NOT NULL REFERENCES schedule_execution(schedule_id),
    PRIMARY KEY (experiment_id, schedule_id),
    FOREIGN KEY (instance_id, experiment_id) REFERENCES experiment_instance(id, experiment_id)
);

CREATE INDEX experiment_run_instance_idx ON experiment_run(instance_id);
COMMENT ON TABLE experiment_run IS
    'Links saved full OptimizationResults, including nonfeasible outcomes; metadata and histories remain in schedule tables.';
COMMENT ON COLUMN experiment_instance.dataset IS
    'Frozen input JSON for replay, independent of later hospital edits.';
