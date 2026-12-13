package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.*;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.hospitalscheduler.service.ServiceFixtures.*;

final class ReschedulingFixtures {
    static Schedule current(OptimizationProblem p) {
        return new Schedule(List.of(new Appointment(p.getRequests().get(0), p.getDoctors().get(0), p.getRooms().get(0),
                new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(9, 30))),
                new Appointment(p.getRequests().get(1), p.getDoctors().get(0), p.getRooms().get(0),
                        new TimeSlot(MONDAY.atTime(9, 30), MONDAY.atTime(10, 0)))));
    }
    static OptimizationConfiguration config(String algorithm, int iterations) {
        return new OptimizationConfiguration(algorithm, 42, iterations, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1, 1, 1), "saved-schedule.v1");
    }
    static HospitalWeek updated(boolean absent, boolean urgent) {
        HospitalWeek w = week(); var d = w.doctors().get(0);
        List<HospitalWeek.Absence> absences = absent ? List.of(new HospitalWeek.Absence(new HospitalWeek.Window(
                MONDAY.atTime(9, 0).toInstant(ZoneOffset.UTC), MONDAY.atTime(10, 0).toInstant(ZoneOffset.UTC)), "Absence")) : List.of();
        var doctor = new HospitalWeek.Doctor(d.id(), d.code(), d.departmentCode(), d.displayName(), d.email(), d.specialtyCodes(),
                d.availability(), absences, d.breaks());
        List<HospitalWeek.Patient> patients = new ArrayList<>(w.patients());
        List<HospitalWeek.Request> requests = new ArrayList<>(w.requests());
        if (urgent) {
            patients.add(new HospitalWeek.Patient(3, "urgent-patient", "Urgent", "", d.availability(), List.of()));
            requests.add(new HospitalWeek.Request(3, "urgent-request", "urgent-patient", "cardio", null, 30,
                    HospitalWeek.Urgency.URGENT, w.start(), HospitalWeek.RequestStatus.OPEN, d.availability(), List.of()));
        }
        return new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), w.specialties(), List.of(doctor),
                w.roomTypes(), w.equipment(), w.rooms(), patients, requests);
    }
    static final class Fixture {
        final AtomicInteger loads = new AtomicInteger(), mappings = new AtomicInteger(), saves = new AtomicInteger();
        final CoreModelMapper mapper = new CoreModelMapper();
        final OptimizationProblem originalProblem = mapper.toProblem(week());
        final Schedule original = current(originalProblem);
        final ScheduleSnapshot.Stored source;
        final ScheduleRepository schedules;
        final DefaultOptimizationService optimization;
        Fixture(HospitalWeek updated, Set<Long> locks) {
            var fitness = new DefaultFitnessEvaluator().evaluate(originalProblem, original);
            var codec = new OptimizationConfigurationCodec();
            var snapshot = new ScheduleSnapshot("confirmed-source", "hospital", MONDAY,
                    OptimizerRegistry.implemented().algorithm("greedy.v1"), codec.encode(config("greedy.v1", 10)), 42,
                    fitness, mapper.toAssignments(original, ZoneOffset.UTC, locks), List.of(fitness), OptimizationStatus.FEASIBLE.name());
            source = new ScheduleSnapshot.Stored(99, snapshot, ScheduleSnapshot.Status.CONFIRMED, Instant.parse("2026-11-16T00:00:00Z"));
            var delegate = new InMemoryScheduleRepository(ZoneOffset.UTC);
            schedules = (ScheduleRepository) Proxy.newProxyInstance(ScheduleRepository.class.getClassLoader(), new Class<?>[]{ScheduleRepository.class}, (proxy, method, args) -> {
                if (method.getName().equals("load") && args[0].equals(snapshot.code())) return Optional.of(source);
                if (method.getName().equals("saveResult")) { saves.incrementAndGet(); if (((ScheduleSnapshot.RunMetadata) args[0]).code().equals(snapshot.code())) throw new AssertionError("Source overwrite"); }
                try { return method.invoke(delegate, args); } catch (InvocationTargetException failure) { throw failure.getCause(); }
            });
            HospitalRepository hospitals = (HospitalRepository) Proxy.newProxyInstance(HospitalRepository.class.getClassLoader(), new Class<?>[]{HospitalRepository.class}, (proxy, method, args) -> {
                if (method.getName().equals("loadWeek")) { loads.incrementAndGet(); return Optional.of(updated); }
                throw new AssertionError("Unexpected repository mutation: " + method.getName());
            });
            optimization = new DefaultOptimizationService(hospitals, schedules, w -> { mappings.incrementAndGet(); return mapper.toProblem(w); }, OptimizerRegistry.implemented());
        }
    }
    private ReschedulingFixtures() { }
}
