package com.hospitalscheduler.persistence;

import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.repository.ExperimentRepository;
import com.hospitalscheduler.repository.ExperimentRepositoryException;
import com.hospitalscheduler.repository.ExperimentSnapshot;
import com.hospitalscheduler.repository.ExperimentSnapshot.*;
import com.hospitalscheduler.repository.ScheduleSnapshot.Algorithm;
import javax.sql.DataSource;
import java.sql.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

/** Transactional experiment batches referencing the existing immutable schedule/result storage. */
public final class ExperimentRepositoryJdbc implements ExperimentRepository {
    private final DataSource dataSource;

    public ExperimentRepositoryJdbc(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    @Override
    public Stored save(ExperimentSnapshot experiment) {
        Objects.requireNonNull(experiment);
        return transaction(false, c -> {
            long id;
            try (var s = prepare(c, """
                    INSERT INTO hospital.experiment(code,name,settings) VALUES (?,?,?::jsonb) RETURNING id
                    """, experiment.code(), experiment.name(), experiment.settingsJson()); var r = s.executeQuery()) {
                r.next();
                id = r.getLong(1);
            }
            try (var s = c.prepareStatement("""
                    INSERT INTO hospital.experiment_instance
                        (experiment_id,code,hospital_id,starts_on,request_count,dataset)
                    SELECT ?,?,h.id,?,?,?::jsonb FROM hospital.hospital h WHERE h.code=?
                    """)) {
                for (Instance instance : experiment.instances()) {
                    bind(s, id, instance.code(), instance.startsOn(), instance.requestCount(),
                            instance.datasetJson(), instance.hospitalCode());
                    s.addBatch();
                }
                requireInserted(s.executeBatch(), experiment.instances().size());
            }
            try (var s = c.prepareStatement("""
                    INSERT INTO hospital.experiment_run(experiment_id,instance_id,schedule_id)
                    SELECT i.experiment_id,i.id,s.id
                    FROM hospital.experiment_instance i
                    JOIN hospital.schedule_week w ON w.hospital_id=i.hospital_id AND w.starts_on=i.starts_on
                    JOIN hospital.schedule s ON s.schedule_week_id=w.id
                    JOIN hospital.schedule_execution x ON x.schedule_id=s.id
                    WHERE i.experiment_id=? AND i.code=? AND s.code=?
                      AND i.request_count=(SELECT count(*) FROM hospital.candidate_assignment a WHERE a.schedule_id=s.id)
                    """)) {
                for (Run run : experiment.runs()) {
                    bind(s, id, run.instanceCode(), run.scheduleCode());
                    s.addBatch();
                }
                requireInserted(s.executeBatch(), experiment.runs().size());
            }
            return read(c, experiment.code()).orElseThrow();
        });
    }

    @Override
    public Optional<Stored> load(String code) {
        Objects.requireNonNull(code);
        return transaction(true, c -> read(c, code));
    }

    @Override
    public List<Summary> summarize(String code) {
        Objects.requireNonNull(code);
        return transaction(true, c -> {
            List<Summary> result = new ArrayList<>();
            try (var s = prepare(c, """
                    SELECT i.code instance_code,a.code algorithm_code,a.name algorithm_name,a.version,
                           (s.parameters - 'seed')::text parameters_json,
                           count(*) run_count,count(*) FILTER (WHERE s.hard_violations=0) feasible_count,
                           min(s.hard_violations) best_hard,
                           (array_agg(s.soft_cost ORDER BY s.hard_violations,s.soft_cost))[1] best_soft,
                           avg(s.hard_violations) mean_hard,avg(s.soft_cost) mean_soft,
                           stddev_samp(s.soft_cost) stddev_soft,
                           avg(x.wall_seconds::double precision+x.wall_nanos*1e-9) mean_wall_seconds
                    FROM hospital.experiment e
                    JOIN hospital.experiment_run r ON r.experiment_id=e.id
                    JOIN hospital.experiment_instance i ON i.id=r.instance_id
                    JOIN hospital.schedule s ON s.id=r.schedule_id
                    JOIN hospital.algorithm a ON a.id=s.algorithm_id
                    JOIN hospital.schedule_execution x ON x.schedule_id=s.id
                    WHERE e.code=?
                    GROUP BY i.code,a.code,a.name,a.version,(s.parameters - 'seed')
                    ORDER BY i.code,a.code,(s.parameters - 'seed')::text
                    """, code); var r = s.executeQuery()) {
                while (r.next()) {
                    double stddev = r.getDouble("stddev_soft");
                    OptionalDouble deviation = r.wasNull() ? OptionalDouble.empty() : OptionalDouble.of(stddev);
                    result.add(new Summary(r.getString("instance_code"),
                            new Algorithm(r.getString("algorithm_code"), r.getString("algorithm_name"), r.getString("version")),
                            r.getString("parameters_json"), r.getLong("run_count"), r.getLong("feasible_count"),
                            new FitnessBreakdown(r.getInt("best_hard"), r.getDouble("best_soft")),
                            r.getDouble("mean_hard"), r.getDouble("mean_soft"), deviation, r.getDouble("mean_wall_seconds")));
                }
            }
            return List.copyOf(result);
        });
    }

    private static Optional<Stored> read(Connection c, String code) throws SQLException {
        long id;
        java.time.Instant created;
        String name;
        String settings;
        try (var s = prepare(c, "SELECT id,name,settings::text,created_at FROM hospital.experiment WHERE code=?", code);
             var r = s.executeQuery()) {
            if (!r.next()) return Optional.empty();
            id = r.getLong("id");
            name = r.getString("name");
            settings = r.getString("settings");
            created = r.getObject("created_at", OffsetDateTime.class).toInstant();
        }
        List<Instance> instances = new ArrayList<>();
        try (var s = prepare(c, """
                SELECT i.code,h.code hospital_code,i.starts_on,i.request_count,i.dataset::text dataset_json
                FROM hospital.experiment_instance i JOIN hospital.hospital h ON h.id=i.hospital_id
                WHERE i.experiment_id=? ORDER BY i.code
                """, id); var r = s.executeQuery()) {
            while (r.next()) {
                instances.add(new Instance(r.getString("code"), r.getString("hospital_code"),
                        r.getObject("starts_on", LocalDate.class), r.getInt("request_count"), r.getString("dataset_json")));
            }
        }
        List<Run> runs = new ArrayList<>();
        try (var s = prepare(c, """
                SELECT i.code instance_code,s.code schedule_code
                FROM hospital.experiment_run r
                JOIN hospital.experiment_instance i ON i.id=r.instance_id
                JOIN hospital.schedule s ON s.id=r.schedule_id
                WHERE r.experiment_id=? ORDER BY i.code,s.code
                """, id); var r = s.executeQuery()) {
            while (r.next()) runs.add(new Run(r.getString("instance_code"), r.getString("schedule_code")));
        }
        return Optional.of(new Stored(id, created, new ExperimentSnapshot(code, name, settings, instances, runs)));
    }

    private static void requireInserted(int[] counts, int expected) throws SQLException {
        if (counts.length != expected) throw new SQLException("Incomplete experiment batch");
        for (int count : counts) {
            if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                throw new IllegalArgumentException("Unknown hospital or run, or run does not match instance hospital/week/size");
            }
        }
    }

    private <T> T transaction(boolean readOnly, SqlWork<T> work) {
        try (var c = dataSource.getConnection()) {
            c.setTransactionIsolation(readOnly ? Connection.TRANSACTION_REPEATABLE_READ : Connection.TRANSACTION_READ_COMMITTED);
            c.setReadOnly(readOnly);
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                try { c.rollback(); } catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        } catch (SQLException error) {
            throw new ExperimentRepositoryException("Could not " + (readOnly ? "load" : "save") + " experiment", error);
        }
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement statement = c.prepareStatement(sql);
        try {
            bind(statement, args);
            return statement;
        } catch (SQLException | RuntimeException error) {
            try { statement.close(); } catch (SQLException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    private static void bind(PreparedStatement statement, Object... args) throws SQLException {
        for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
    }

    @FunctionalInterface
    private interface SqlWork<T> { T run(Connection connection) throws SQLException; }
}
