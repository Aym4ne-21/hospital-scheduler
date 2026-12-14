package com.hospitalscheduler.model;

import java.util.List;
import java.util.Set;

public class AppointmentRequest {

    private final long id;
    private final Patient patient;
    private final String specialty;
    private final int durationMinutes;
    private final int urgency;
    private final List<TimeSlot> availableSlots;
    private final Set<String> requiredEquipment;
    private final List<Preference> preferredWindows;

    public record Preference(java.time.LocalDateTime start, java.time.LocalDateTime end, double weight) {
        public Preference {
            if (!start.isBefore(end) || !Double.isFinite(weight) || weight <= 0)
                throw new IllegalArgumentException("Invalid preferred window");
        }
    }
    public List<Preference> getPreferredWindows() { return preferredWindows; }


    public AppointmentRequest(
            long id,
            Patient patient,
            String specialty,
            int durationMinutes,
            int urgency,
            List<TimeSlot> availableSlots,
            Set<String> requiredEquipment) {

        this(id, patient, specialty, durationMinutes, urgency, availableSlots, requiredEquipment, List.of());
    }

    public AppointmentRequest(long id, Patient patient, String specialty, int durationMinutes, int urgency,
                              List<TimeSlot> availableSlots, Set<String> requiredEquipment, List<Preference> preferences) {
        this.preferredWindows = List.copyOf(preferences);
        this.id = id;
        this.patient = patient;
        this.specialty = specialty;
        this.durationMinutes = durationMinutes;
        this.urgency = urgency;
        this.availableSlots = List.copyOf(availableSlots);
        this.requiredEquipment = Set.copyOf(requiredEquipment);
    }

    public long getId() {
        return id;
    }

    public Patient getPatient() {
        return patient;
    }

    public String getSpecialty() {
        return specialty;
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public int getUrgency() {
        return urgency;
    }

    public List<TimeSlot> getAvailableSlots() {
        return availableSlots;
    }

    public Set<String> getRequiredEquipment() {
        return requiredEquipment;
    }
}