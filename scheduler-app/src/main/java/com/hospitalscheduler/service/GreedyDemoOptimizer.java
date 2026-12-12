package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

/**
 * Ordonnanceur Glouton (Greedy) conforme au contrat Optimizer de scheduler-core.
 * Trie les demandes par urgence décroissante puis place chacune sur le premier créneau de 15 min compatible.
 * Écrit avec des boucles for, ArrayList et Comparator en classe anonyme (aligné cours UM6P).
 */
public final class GreedyDemoOptimizer implements Optimizer {

    private final String algorithmDisplayName;

    public GreedyDemoOptimizer() {
        this("Glouton");
    }

    public GreedyDemoOptimizer(String algorithmDisplayName) {
        this.algorithmDisplayName = (algorithmDisplayName == null || algorithmDisplayName.isBlank())
                ? "Glouton"
                : algorithmDisplayName;
    }

    // [NOTE] Retourne le nom d'affichage de l'algorithme (exigé par l'interface Optimizer).
    @Override
    public String getName() {
        return algorithmDisplayName;
    }

    // [NOTE] Construit un planning initial complet couvrant toutes les demandes (exigé par OptimizationRequest).
    public static Schedule buildInitialSchedule(OptimizationProblem problem) {
        Objects.requireNonNull(problem);
        List<AppointmentRequest> requests = problem.getRequests();
        List<Doctor> doctors = problem.getDoctors();
        List<Room> rooms = problem.getRooms();

        if (requests.isEmpty() || doctors.isEmpty() || rooms.isEmpty()) {
            return new Schedule(List.of());
        }

        List<Appointment> initial = new ArrayList<>();
        for (AppointmentRequest req : requests) {
            Doctor doc = findFirstMatchingDoctor(req, doctors);
            Room room = findFirstMatchingRoom(req, rooms);
            int durationMin = Math.max(15, req.getDurationMinutes());
            LocalDateTime start;
            if (!req.getAvailableSlots().isEmpty()) {
                start = req.getAvailableSlots().get(0).getStart();
            } else if (!doc.getWorkingHours().isEmpty()) {
                start = doc.getWorkingHours().get(0).getStart();
            } else {
                start = LocalDateTime.of(DemoInstanceFactory.defaultMonday(), LocalTime.of(8, 0));
            }
            TimeSlot slot = new TimeSlot(start, start.plusMinutes(durationMin));
            initial.add(new Appointment(req, doc, room, slot));
        }
        return new Schedule(initial);
    }

    // [NOTE] Exécute l'optimisation gloutonne : trie par urgence puis place chaque demande dans le premier créneau libre.
    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(listener);

        long startNanos = System.nanoTime();
        OptimizationProblem problem = request.problem();
        OptimizationParameters params = request.parameters();
        FitnessEvaluator evaluator = request.fitnessEvaluator();

        List<AppointmentRequest> requests = new ArrayList<>(problem.getRequests());
        List<Doctor> doctors = problem.getDoctors();
        List<Room> rooms = problem.getRooms();

        if (requests.isEmpty() || doctors.isEmpty() || rooms.isEmpty()) {
            Schedule empty = new Schedule(List.of());
            FitnessBreakdown fit = evaluator.evaluate(problem, empty);
            listener.onProgress(new OptimizationProgress(0, fit));
            Duration elapsed = Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos));
            OptimizationStatus status = (fit.hardViolations() == 0)
                    ? OptimizationStatus.FEASIBLE
                    : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
            return new OptimizationResult(
                    empty, fit, List.of(fit), status,
                    StoppingPolicy.StopReason.COMPLETED, 0, 1L, elapsed, elapsed);
        }

        // Tri déterministe : urgence décroissante puis ID croissant
        requests.sort(new Comparator<AppointmentRequest>() {
            @Override
            public int compare(AppointmentRequest a, AppointmentRequest b) {
                int urgCmp = Integer.compare(b.getUrgency(), a.getUrgency());
                if (urgCmp != 0) {
                    return urgCmp;
                }
                return Long.compare(a.getId(), b.getId());
            }
        });

        List<Appointment> placed = new ArrayList<>();
        List<FitnessBreakdown> history = new ArrayList<>();
        int maxIter = params.maxIterations();
        int iteration = 0;
        long evaluations = 0L;

        boolean cancelled = false;
        boolean interrupted = false;

        for (AppointmentRequest req : requests) {
            try {
                if (!request.runControl().checkpoint()) {
                    cancelled = true;
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                interrupted = true;
                break;
            }
            if (maxIter > 0 && iteration >= maxIter) {
                break;
            }
            Appointment bestAppt = findEarliestCompatibleSlot(req, doctors, rooms, placed);
            if (bestAppt != null) {
                placed.add(bestAppt);
            }
            iteration++;

            Schedule partial = new Schedule(placed);
            FitnessBreakdown currentFit = evaluator.evaluate(problem, partial);
            evaluations++;
            history.add(currentFit);
            listener.onProgress(new OptimizationProgress(iteration, currentFit));
        }

        // S'assure que le planning final couvre bien toutes les demandes (si arrêt anticipé)
        if (placed.size() < requests.size()) {
            for (int i = placed.size(); i < requests.size(); i++) {
                AppointmentRequest req = requests.get(i);
                placed.add(buildFallbackAppointment(req, doctors, rooms));
            }
        }

        Schedule finalSchedule = new Schedule(placed);
        FitnessBreakdown finalFitness = evaluator.evaluate(problem, finalSchedule);
        evaluations++;
        if (history.isEmpty()) {
            history.add(finalFitness);
            listener.onProgress(new OptimizationProgress(0, finalFitness));
        }

        Duration activeElapsed = request.runControl().activeTime();
        Duration wallElapsed = request.runControl().wallTime();
        if (activeElapsed.compareTo(wallElapsed) > 0) {
            activeElapsed = wallElapsed;
        }
        OptimizationStatus status = (finalFitness.hardViolations() == 0)
                ? OptimizationStatus.FEASIBLE
                : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        StoppingPolicy.StopReason stopReason;
        if (interrupted) {
            stopReason = StoppingPolicy.StopReason.INTERRUPTED;
        } else if (cancelled) {
            stopReason = StoppingPolicy.StopReason.CANCELLED;
        } else {
            stopReason = StoppingPolicy.StopReason.COMPLETED;
        }

        return new OptimizationResult(
                finalSchedule, finalFitness, history, status, stopReason,
                iteration, evaluations, activeElapsed, wallElapsed);
    }

    // [NOTE] Cherche le premier créneau de 15 min sans conflit (médecin, salle, patient) ; sinon renvoie un placement fallback.
    private Appointment findEarliestCompatibleSlot(
            AppointmentRequest req,
            List<Doctor> doctors,
            List<Room> rooms,
            List<Appointment> alreadyPlaced) {

        int durationMin = Math.max(15, req.getDurationMinutes());

        List<Doctor> matchingDocs = new ArrayList<>();
        for (Doctor d : doctors) {
            if (req.getSpecialty() != null && req.getSpecialty().equals(d.getSpecialty())) {
                matchingDocs.add(d);
            }
        }
        List<Doctor> candidateDocs = matchingDocs.isEmpty() ? doctors : matchingDocs;

        List<Room> matchingRooms = new ArrayList<>();
        for (Room r : rooms) {
            if (r.getEquipment().containsAll(req.getRequiredEquipment())) {
                matchingRooms.add(r);
            }
        }
        List<Room> candidateRooms = matchingRooms.isEmpty() ? rooms : matchingRooms;

        List<TimeSlot> sortedWindows = new ArrayList<>();
        if (!req.getAvailableSlots().isEmpty()) {
            sortedWindows.addAll(req.getAvailableSlots());
        } else {
            for (Doctor d : candidateDocs) {
                for (TimeSlot wh : d.getWorkingHours()) {
                    if (!sortedWindows.contains(wh)) {
                        sortedWindows.add(wh);
                    }
                }
            }
        }
        sortedWindows.sort(new Comparator<TimeSlot>() {
            @Override
            public int compare(TimeSlot a, TimeSlot b) {
                return a.getStart().compareTo(b.getStart());
            }
        });

        for (TimeSlot window : sortedWindows) {
            LocalDateTime cursor = window.getStart();
            while (!cursor.plusMinutes(durationMin).isAfter(window.getEnd())) {
                TimeSlot slot = new TimeSlot(cursor, cursor.plusMinutes(durationMin));

                for (Doctor doc : candidateDocs) {
                    if (!doc.isAvailable(slot)) continue;
                    if (isDoctorBusy(doc.getId(), slot, alreadyPlaced)) continue;
                    if (isPatientBusy(req.getPatient().getId(), slot, alreadyPlaced)) continue;

                    for (Room room : candidateRooms) {
                        if (!isRoomBusy(room.getId(), slot, alreadyPlaced)) {
                            return new Appointment(req, doc, room, slot);
                        }
                    }
                }
                cursor = cursor.plusMinutes(15);
            }
        }

        return buildFallbackAppointment(req, candidateDocs, candidateRooms);
    }

    private static boolean isDoctorBusy(long doctorId, TimeSlot slot, List<Appointment> placed) {
        for (Appointment a : placed) {
            if (a.getDoctor().getId() == doctorId && a.getTimeSlot().overlaps(slot)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPatientBusy(long patientId, TimeSlot slot, List<Appointment> placed) {
        for (Appointment a : placed) {
            if (a.getRequest().getPatient().getId() == patientId && a.getTimeSlot().overlaps(slot)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRoomBusy(long roomId, TimeSlot slot, List<Appointment> placed) {
        for (Appointment a : placed) {
            if (a.getRoom().getId() == roomId && a.getTimeSlot().overlaps(slot)) {
                return true;
            }
        }
        return false;
    }

    private static Doctor findFirstMatchingDoctor(AppointmentRequest req, List<Doctor> doctors) {
        for (Doctor d : doctors) {
            if (req.getSpecialty() != null && req.getSpecialty().equals(d.getSpecialty())) {
                return d;
            }
        }
        return doctors.get(0);
    }

    private static Room findFirstMatchingRoom(AppointmentRequest req, List<Room> rooms) {
        for (Room r : rooms) {
            if (r.getEquipment().containsAll(req.getRequiredEquipment())) {
                return r;
            }
        }
        return rooms.get(0);
    }

    private static Appointment buildFallbackAppointment(
            AppointmentRequest req, List<Doctor> candidateDocs, List<Room> candidateRooms) {
        int durationMin = Math.max(15, req.getDurationMinutes());
        LocalDateTime fallbackStart;
        if (!req.getAvailableSlots().isEmpty()) {
            fallbackStart = req.getAvailableSlots().get(0).getStart();
        } else {
            fallbackStart = LocalDateTime.of(DemoInstanceFactory.defaultMonday(), LocalTime.of(8, 0));
        }
        TimeSlot fallbackSlot = new TimeSlot(fallbackStart, fallbackStart.plusMinutes(durationMin));
        return new Appointment(req, candidateDocs.get(0), candidateRooms.get(0), fallbackSlot);
    }
}
