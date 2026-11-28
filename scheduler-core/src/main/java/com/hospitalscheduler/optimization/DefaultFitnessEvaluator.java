package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

public class DefaultFitnessEvaluator implements FitnessEvaluator {

    private static final double MINUTES_PER_SLOT = 15.0;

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

        int hardViolations = countHardViolations(problem, schedule);
        double softCost = computeSoftCost(problem, schedule);
        return new FitnessBreakdown(hardViolations, softCost);
    }



    // ================================================================================
    // Hard Violations
    // ================================================================================
    private int countHardViolations(OptimizationProblem problem, Schedule schedule) {
        List<Appointment> appointments = schedule.getAppointments();
        int violations = 0;

        violations += countMissingOrUnknownReferences(problem, appointments);
        violations += countPairwiseCollisions(appointments);

        for (Appointment appointment : appointments){
            violations += countSingleAppointmentViolations(appointment);
        }
        return violations;
    }

    private int countMissingOrUnknownReferences(OptimizationProblem problem, List<Appointment> appointments) {
        int violations = 0;
        // I will use Set to store Ids for two reasons:
        //      1.Fast search of constant time O(1)
        //      2.Ids mustn't be repeated
        Set<Long> problemRequestIds = new HashSet<>();
        for (AppointmentRequest request : problem.getRequests()){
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
        for (Appointment appointment : appointments){
            long requestId = appointment.getRequest().getId();
            scheduledRequestIds.add(requestId);

            if (!problemRequestIds.contains(requestId)){
                violations ++;
            }
            if (!problemDoctorIds.contains(appointment.getDoctor().getId())) {
                violations++;
            }
            if (!problemRoomIds.contains(appointment.getRoom().getId())) {
                violations++;
            }
        }

        for (AppointmentRequest request : problem.getRequests()){
            if (!scheduledRequestIds.contains(request.getId())){
                violations ++;
            }
        }
    return violations;
    }

    private int countPairwiseCollisions(List<Appointment> appointments) {
        int violations = 0;
        int size = appointments.size();
        for (int i=0; i<size; i++){
            Appointment first = appointments.get(i);
            for (int j = i + 1; j < size; j++) {
                Appointment second = appointments.get(j);
                if (first.getTimeSlot().overlaps(second.getTimeSlot())) {
                    if (first.getDoctor().getId() == second.getDoctor().getId()) {
                        violations++;
                    }
                    if (first.getRoom().getId() == second.getRoom().getId()) {
                        violations++;
                    }
                    if (hasSamePatient(first, second)) {
                        violations++;
                    }
                }
            }
        }
        return violations;
    }

    private boolean hasSamePatient(Appointment first, Appointment second) {
        Patient firstPatient = first.getRequest().getPatient();
        Patient secondPatient = second.getRequest().getPatient();
        return firstPatient != null
                && secondPatient != null
                && firstPatient.getId() == secondPatient.getId();
    }

    private int countSingleAppointmentViolations(Appointment appointment) {
        int violations = 0;
        AppointmentRequest request = appointment.getRequest();
        Doctor doctor = appointment.getDoctor();
        Room room = appointment.getRoom();
        TimeSlot slot = appointment.getTimeSlot();

        if (!Objects.equals(doctor.getSpecialty(), request.getSpecialty())) {
            violations++;
        }

        // Appointment must line within one of the doctor's working shifts
        boolean withinWorkingHours = doctor.getWorkingHours().stream()
                .anyMatch(workingSlot -> workingSlot.contains(slot));
        if (!withinWorkingHours) {
            violations++;
        }

        // Appointment must not overlap any of the doctor's unavailable periods / breaks
        boolean overlapsUnavailability = doctor.getUnavailableSlots().stream()
                .anyMatch(unavailableSlot -> unavailableSlot.overlaps(slot));
        if (overlapsUnavailability) {
            violations++;
        }

        // Appointment must lie within one of the patient's availability slots
        boolean withinPatientAvailability = request.getAvailableSlots().stream()
                .anyMatch(availableSlot -> availableSlot.contains(slot));
        if (!withinPatientAvailability) {
            violations++;
        }

        // Scheduled slot duration must match the requested consultation duration
        long scheduledMinutes = ChronoUnit.MINUTES.between(slot.getStart(), slot.getEnd());
        if (scheduledMinutes != request.getDurationMinutes()) {
            violations++;
        }

        // Assigned room must provide all required equipment
        if (!room.getEquipment().containsAll(request.getRequiredEquipment())) {
            violations++;
        }
        return violations;
    }



    // ================================================================================
    // Soft Costs
    // ================================================================================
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
}

