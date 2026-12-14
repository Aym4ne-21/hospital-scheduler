package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

public class DefaultFitnessEvaluator implements FitnessEvaluator {

    private static final double MINUTES_PER_SLOT = 15.0;

    // Shared constraint identifiers used to populate FitnessBreakdown.ViolationDetail.
    public static final String MISSING_OR_UNKNOWN_REFERENCE = "H-REF_MISSING_OR_UNKNOWN";
    public static final String DOCTOR_COLLISION = "H-C1_DOCTOR_COLLISION";
    public static final String ROOM_COLLISION = "H-C2_ROOM_COLLISION";
    public static final String PATIENT_COLLISION = "H-C3_PATIENT_COLLISION";
    public static final String DOCTOR_SPECIALTY = "H-A1_DOCTOR_SPECIALTY";
    public static final String DOCTOR_WORKING_HOURS = "H-A2_DOCTOR_WORKING_HOURS";
    public static final String DOCTOR_UNAVAILABILITY = "H-A3_DOCTOR_UNAVAILABILITY";
    public static final String PATIENT_AVAILABILITY = "H-A4_PATIENT_AVAILABILITY";
    public static final String APPOINTMENT_DURATION = "H-A5_APPOINTMENT_DURATION";
    public static final String ROOM_EQUIPMENT = "H-A6_ROOM_EQUIPMENT";

    private final double waitWeight;
    private final double idleWeight;
    private final double loadWeight;

    public DefaultFitnessEvaluator() {
        this(1.0, 1.0, 1.0);
    }

    public DefaultFitnessEvaluator(double waitWeight, double idleWeight, double loadWeight) {
        if (!Double.isFinite(waitWeight) || waitWeight < 0
                || !Double.isFinite(idleWeight) || idleWeight < 0
                || !Double.isFinite(loadWeight) || loadWeight < 0) {
            throw new IllegalArgumentException("Soft cost weights must be finite and non-negative");
        }
        this.waitWeight = waitWeight;
        this.idleWeight = idleWeight;
        this.loadWeight = loadWeight;
    }

    @Override
    public FitnessBreakdown evaluate(OptimizationProblem problem, Schedule schedule) {
        Objects.requireNonNull(problem, "Optimization problem cannot be null");
        Objects.requireNonNull(schedule, "Schedule cannot be null");

        ViolationCollector collector = collectHardViolations(problem, schedule);
        double softCost = computeSoftCost(problem, schedule);
        return new FitnessBreakdown(
                collector.totalViolations(),
                softCost,
                collector.toViolationDetails()
        );
    }


    private static final double DEFAULT_WEEK_HORIZON_SLOTS = 7 * 24 * 4; // 672 slots of 15 min

    /**
     * Computes a strict upper bound S_max on the soft cost for the given problem
     * and returns a penalty multiplier M > S_max so that 1 hard violation always
     * outweighs any possible soft cost reduction.
     */
    public double computeHardPenaltyMultiplier(OptimizationProblem problem) {
        Objects.requireNonNull(problem, "Optimization problem cannot be null");

        double maxUrgencySum = 0.0;
        for (AppointmentRequest request : problem.getRequests()) {
            maxUrgencySum += Math.max(0, request.getUrgency());
        }

        int doctorCount = Math.max(1, problem.getDoctors().size());
        double maxPreferenceWeight = problem.getRequests().stream().mapToDouble(r -> r.getPreferredWindows().stream()
                .mapToDouble(AppointmentRequest.Preference::weight).max().orElse(0)).sum();
        double maxWaitCost = (maxUrgencySum + 2 * maxPreferenceWeight) * DEFAULT_WEEK_HORIZON_SLOTS;
        double maxIdleCost = doctorCount * DEFAULT_WEEK_HORIZON_SLOTS;
        double maxLoadCost = doctorCount * DEFAULT_WEEK_HORIZON_SLOTS;

        double maxSoftCost = waitWeight * maxWaitCost
                + idleWeight * maxIdleCost
                + loadWeight * maxLoadCost;

        return Math.floor(maxSoftCost) + 1000.0;
    }

    /**
     * Encodes the lexicographic fitness (H, S) into a single scalar energy
     * E = M * H + S with M > S_max (used by algorithms such as Simulated Annealing).
     */
    public double computeScalarEnergy(OptimizationProblem problem, FitnessBreakdown breakdown) {
        Objects.requireNonNull(problem, "Optimization problem cannot be null");
        Objects.requireNonNull(breakdown, "Fitness breakdown cannot be null");

        double multiplier = computeHardPenaltyMultiplier(problem);
        return multiplier * breakdown.hardViolations() + breakdown.softCost();
    }


    // ================================================================================
    // Hard Violations
    // ================================================================================
    private ViolationCollector collectHardViolations(OptimizationProblem problem, Schedule schedule) {
        List<Appointment> appointments = schedule.getAppointments();
        ViolationCollector collector = new ViolationCollector();

        countMissingOrUnknownReferences(problem, appointments, collector);
        countPairwiseCollisions(appointments, collector);

        for (Appointment appointment : appointments) {
            countSingleAppointmentViolations(appointment, collector);
        }
        return collector;
    }

    private void countMissingOrUnknownReferences(
            OptimizationProblem problem,
            List<Appointment> appointments,
            ViolationCollector collector) {
        // I will use Set to store Ids for two reasons:
        //      1.Fast search of constant time O(1)
        //      2.Ids mustn't be repeated
        Set<Long> problemRequestIds = new HashSet<>();
        for (AppointmentRequest request : problem.getRequests()) {
            problemRequestIds.add(request.getId());
        }

        Set<Long> problemDoctorIds = new HashSet<>();
        for (Doctor doctor : problem.getDoctors()) {
            problemDoctorIds.add(doctor.getId());
        }
        Set<Long> problemRoomIds = new HashSet<>();
        for (Room room : problem.getRooms()) {
            problemRoomIds.add(room.getId());
        }
        Set<Long> scheduledRequestIds = new HashSet<>();
        for (Appointment appointment : appointments) {
            long requestId = appointment.getRequest().getId();
            scheduledRequestIds.add(requestId);

            if (!problemRequestIds.contains(requestId)) {
                collector.record(MISSING_OR_UNKNOWN_REFERENCE, requestId);
            }
            if (!problemDoctorIds.contains(appointment.getDoctor().getId())) {
                collector.record(MISSING_OR_UNKNOWN_REFERENCE, requestId);
            }
            if (!problemRoomIds.contains(appointment.getRoom().getId())) {
                collector.record(MISSING_OR_UNKNOWN_REFERENCE, requestId);
            }
        }

        for (AppointmentRequest request : problem.getRequests()) {
            if (!scheduledRequestIds.contains(request.getId())) {
                collector.record(MISSING_OR_UNKNOWN_REFERENCE, request.getId());
            }
        }
    }

    private void countPairwiseCollisions(List<Appointment> appointments, ViolationCollector collector) {
        int size = appointments.size();
        for (int i = 0; i < size; i++) {
            Appointment first = appointments.get(i);
            long firstReqId = first.getRequest().getId();
            for (int j = i + 1; j < size; j++) {
                Appointment second = appointments.get(j);
                long secondReqId = second.getRequest().getId();
                if (first.getTimeSlot().overlaps(second.getTimeSlot())) {
                    if (first.getDoctor().getId() == second.getDoctor().getId()) {
                        collector.record(DOCTOR_COLLISION, firstReqId, secondReqId);
                    }
                    if (first.getRoom().getId() == second.getRoom().getId()) {
                        collector.record(ROOM_COLLISION, firstReqId, secondReqId);
                    }
                    if (hasSamePatient(first, second)) {
                        collector.record(PATIENT_COLLISION, firstReqId, secondReqId);
                    }
                }
            }
        }
    }

    private boolean hasSamePatient(Appointment first, Appointment second) {
        Patient firstPatient = first.getRequest().getPatient();
        Patient secondPatient = second.getRequest().getPatient();
        return firstPatient != null
                && secondPatient != null
                && firstPatient.getId() == secondPatient.getId();
    }

    private void countSingleAppointmentViolations(Appointment appointment, ViolationCollector collector) {
        AppointmentRequest request = appointment.getRequest();
        long requestId = request.getId();
        Doctor doctor = appointment.getDoctor();
        Room room = appointment.getRoom();
        TimeSlot slot = appointment.getTimeSlot();

        if (!doctor.hasSpecialty(request.getSpecialty())) {
            collector.record(DOCTOR_SPECIALTY, requestId);
        }

        // Appointment must line within one of the doctor's working shifts
        boolean withinWorkingHours = doctor.getWorkingHours().stream()
                .anyMatch(workingSlot -> workingSlot.contains(slot));
        if (!withinWorkingHours) {
            collector.record(DOCTOR_WORKING_HOURS, requestId);
        }

        // Appointment must not overlap any of the doctor's unavailable periods / breaks
        boolean overlapsUnavailability = doctor.getUnavailableSlots().stream()
                .anyMatch(unavailableSlot -> unavailableSlot.overlaps(slot));
        if (overlapsUnavailability) {
            collector.record(DOCTOR_UNAVAILABILITY, requestId);
        }

        // Appointment must lie within one of the patient's availability slots
        boolean withinPatientAvailability = request.getAvailableSlots().stream()
                .anyMatch(availableSlot -> availableSlot.contains(slot));
        if (!withinPatientAvailability) {
            collector.record(PATIENT_AVAILABILITY, requestId);
        }

        // Scheduled slot duration must match the requested consultation duration
        long scheduledMinutes = ChronoUnit.MINUTES.between(slot.getStart(), slot.getEnd());
        if (scheduledMinutes != request.getDurationMinutes()) {
            collector.record(APPOINTMENT_DURATION, requestId);
        }

        // Assigned room must provide all required equipment
        if (!room.getEquipment().containsAll(request.getRequiredEquipment())) {
            collector.record(ROOM_EQUIPMENT, requestId);
        }
    }



    // ================================================================================
    // Soft Costs
    // ================================================================================
    /**
     * Lower bound for any completion that keeps these assignments fixed.
     * Remaining waiting, idle gaps and workload imbalance contribute at least zero.
     */
    public double waitingCostLowerBound(Schedule partialSchedule) {
        Objects.requireNonNull(partialSchedule, "Partial schedule cannot be null");
        return waitWeight * computeUrgentWaitingCost(partialSchedule.getAppointments());
    }

    private double computeSoftCost(OptimizationProblem problem, Schedule schedule) {
        List<Appointment> appointments = schedule.getAppointments();

        double waitCost = computeUrgentWaitingCost(appointments);
        double idleCost = computeDoctorIdleGapsCost(problem, appointments);
        double loadCost = computeWorkloadImbalanceCost(problem, appointments);

        return waitWeight * waitCost
                + idleWeight * idleCost
                + loadWeight * loadCost;
    }

    private double computeUrgentWaitingCost(List<Appointment> appointments) {
        double totalWaitCost = 0.0;

        for (Appointment appointment : appointments) {
            AppointmentRequest request = appointment.getRequest();
            List<TimeSlot> availableSlots = request.getAvailableSlots();
            if (availableSlots.isEmpty()) {
                continue;
            }

            // finding the first availableSlot since availableSlots is not necessary sorted
            LocalDateTime earliestStart = availableSlots.get(0).getStart();
            for (TimeSlot slot : availableSlots) {
                if (slot.getStart().isBefore(earliestStart)) {
                    earliestStart = slot.getStart();
                }
            }

            /*
            - delayMinutes = delay between the first availableSlot and the programmed slot of that same appointment
            - ChronoUnit.MINUTES.between(t1,t2) calculate the time between t1 and t2 taking on consideration if
            they are on different days since t1 and t2 are of type LocalDateTime
            */
            long delayMinutes = ChronoUnit.MINUTES.between(
                    earliestStart,
                    appointment.getTimeSlot().getStart()
            );

            if (delayMinutes > 0) {
                double delaySlots = delayMinutes / MINUTES_PER_SLOT;
                int urgencyFactor = Math.max(0, request.getUrgency());
                totalWaitCost += urgencyFactor * delaySlots;
            }
            if (!request.getPreferredWindows().isEmpty()) {
                double preferenceCost = Double.POSITIVE_INFINITY;
                for (var preferred : request.getPreferredWindows()) {
                    long before = Math.max(0, ChronoUnit.MINUTES.between(appointment.getTimeSlot().getStart(), preferred.start()));
                    long after = Math.max(0, ChronoUnit.MINUTES.between(preferred.end(), appointment.getTimeSlot().getEnd()));
                    preferenceCost = Math.min(preferenceCost, (before + after) / MINUTES_PER_SLOT * preferred.weight());
                }
                totalWaitCost += preferenceCost;
            }
        }

        return totalWaitCost;
    }

    private double computeDoctorIdleGapsCost(
            OptimizationProblem problem,
            List<Appointment> appointments) {

        double totalIdleSlots = 0.0;

        // we will check idle gaps for each doctor and for each working shift of that doctor
        for (Doctor doctor : problem.getDoctors()) {
            for (TimeSlot shift : doctor.getWorkingHours()) {
                // we collect all appointments of this doctor that fall inside the current shift
                List<Appointment> shiftAppointments = new ArrayList<>();
                for (Appointment appointment : appointments) {
                    if (appointment.getDoctor().getId() == doctor.getId()
                            && shift.contains(appointment.getTimeSlot())) {
                        shiftAppointments.add(appointment);
                    }
                }
                // we need at least 2 appointments in the same shift to have an idle gap between them
                if (shiftAppointments.size() < 2) {
                    continue;
                }

                shiftAppointments.sort(
                        Comparator.comparing(a -> a.getTimeSlot().getStart())
                );
                // calculate gap between to consecutive appointments i and i+1
                for (int i = 0; i < shiftAppointments.size() - 1; i++) {
                    LocalDateTime gapStart = shiftAppointments.get(i).getTimeSlot().getEnd();
                    LocalDateTime gapEnd = shiftAppointments.get(i + 1).getTimeSlot().getStart();

                    if (gapStart.isBefore(gapEnd)) {
                        long rawGapMinutes = ChronoUnit.MINUTES.between(gapStart, gapEnd);
                        long breakOverlapMinutes = 0L;
                        // subtract breaks/unavailable periods that fall inside this gap
                        for (TimeSlot unavailable : doctor.getUnavailableSlots()) {
                            breakOverlapMinutes += overlapMinutes(
                                    gapStart, gapEnd,
                                    unavailable.getStart(), unavailable.getEnd()
                            );
                        }

                        long netIdleMinutes = Math.max(0L, rawGapMinutes - breakOverlapMinutes);
                        totalIdleSlots += netIdleMinutes / MINUTES_PER_SLOT;
                    }
                }
            }
        }

        return totalIdleSlots;
    }

    private double computeWorkloadImbalanceCost(
            OptimizationProblem problem,
            List<Appointment> appointments) {

        List<Double> utilizationRatios = new ArrayList<>();

        // compute this utilizationRation (assignedMinutes / availableMinutes) for each doctor
        for (Doctor doctor : problem.getDoctors()) {
            long availableMinutes = computeNetAvailableMinutes(doctor);

            // skip doctors with 0 availableMinutes to avoid division by zero
            if (availableMinutes <= 0) {
                continue;
            }

            long assignedMinutes = 0L;
            for (Appointment appointment : appointments) {
                if (appointment.getDoctor().getId() == doctor.getId()) {
                    TimeSlot slot = appointment.getTimeSlot();
                    assignedMinutes += ChronoUnit.MINUTES.between(slot.getStart(), slot.getEnd());
                }
            }

            // Cast to double to avoid int division
            utilizationRatios.add((double) assignedMinutes / availableMinutes);
        }

        // at least 2 doctors are needed to have a workload imbalance
        if (utilizationRatios.size() <= 1) {
            return 0.0;
        }

        // Compute the average utilization ratio across all doctors
        double sumRatios = 0.0;
        for (double ratio : utilizationRatios) {
            sumRatios += ratio;
        }
        double meanRatio = sumRatios / utilizationRatios.size();

        // Sum the absolute deviations from the average: sum(|r_d - meanRatio|)
        double totalDeviation = 0.0;
        for (double ratio : utilizationRatios) {
            totalDeviation += Math.abs(ratio - meanRatio);
        }

        return totalDeviation;
    }

    private long computeNetAvailableMinutes(Doctor doctor) {
        long netMinutes = 0L;

        for (TimeSlot shift : doctor.getWorkingHours()) {
            // Total duration of the working shift in minutes
            long shiftMinutes = ChronoUnit.MINUTES.between(shift.getStart(), shift.getEnd());
            long breakOverlap = 0L;

            // Sum only the portion of each break/unavailability that falls inside this current shift
            for (TimeSlot unavailable : doctor.getUnavailableSlots()) {
                breakOverlap += overlapMinutes(
                        shift.getStart(), shift.getEnd(),
                        unavailable.getStart(), unavailable.getEnd()
                );
            }

            netMinutes += Math.max(0L, shiftMinutes - breakOverlap);
        }

        return netMinutes;
    }

    private long overlapMinutes(
            LocalDateTime start1,
            LocalDateTime end1,
            LocalDateTime start2,
            LocalDateTime end2) {
        // The intersection of [start1, end1) and [start2, end2) starts at max(start1, start2)
        LocalDateTime overlapStart = start1.isAfter(start2) ? start1 : start2;

        // and end at min(end1, end2)
        LocalDateTime overlapEnd = end1.isBefore(end2) ? end1 : end2;

        // If max(start) < min(end), the intervals overlap
        if (overlapStart.isBefore(overlapEnd)) {
            return ChronoUnit.MINUTES.between(overlapStart, overlapEnd);
        }

        // otherwise their intersection is empty (0 min)
        return 0L;
    }






    private static final class ViolationCollector {
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final Map<String, Set<Long>> affectedRequests = new LinkedHashMap<>();
        private int totalViolations = 0;

        void record(String constraintId, long... requestIds) {

            // Add 1 to the current count, or initialize it to 1 if not present
            counts.merge(constraintId, 1, Integer::sum);

            // Get (or creat if it doesn't exist set of ids for that rule)
            Set<Long> ids = affectedRequests.computeIfAbsent(constraintId, key -> new LinkedHashSet<>());

            // add requestId concerned in the set
            for (long id : requestIds) {
                ids.add(id);
            }

            // H += 1
            totalViolations++;
        }

        int totalViolations() {
            return totalViolations;
        }

        List<FitnessBreakdown.ViolationDetail> toViolationDetails() {
            List<FitnessBreakdown.ViolationDetail> details = new ArrayList<>();

            for (String constraintId : counts.keySet()) {

                // Get the number of violations for this constraint
                int count = counts.get(constraintId);

                // Get the affected request IDs, or an empty set if there are none
                Set<Long> requestIds = affectedRequests.get(constraintId);
                if (requestIds == null) {
                    requestIds = Set.of();
                }

                // Create a detail object for this constraint
                FitnessBreakdown.ViolationDetail detail =
                        new FitnessBreakdown.ViolationDetail(constraintId, count, requestIds);

                details.add(detail);
            }

            // Return all violation details
            return details;
        }
    }
}

