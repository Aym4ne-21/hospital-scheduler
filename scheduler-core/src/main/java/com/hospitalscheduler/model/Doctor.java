package com.hospitalscheduler.model;
import java.util.List;

public class Doctor {

    private final long id;
    private final String name;
    private final String specialty;
    private java.util.Set<String> specialties;
    private final List<TimeSlot> workingHours;
    private final List<TimeSlot> unavailableSlots;

    public Doctor(long id, String name, String specialty,List<TimeSlot> workingHours,List<TimeSlot> unavailableSlots) {
        this.id = id;
        this.name = name;
        this.specialty = specialty;
        this.specialties = specialty == null ? java.util.Set.of() : java.util.Set.of(specialty);
        this.workingHours = List.copyOf(workingHours);
        this.unavailableSlots = List.copyOf(unavailableSlots);
    }

    public static Doctor withSpecialties(long id, String name, java.util.Set<String> specialties,
                                        List<TimeSlot> hours, List<TimeSlot> unavailable) {
        var values = new java.util.TreeSet<>(specialties);
        Doctor doctor = new Doctor(id, name, values.isEmpty() ? null : values.first(), hours, unavailable);
        doctor.specialties = java.util.Set.copyOf(values);
        return doctor;
    }

    public java.util.Set<String> getSpecialties() { return specialties; }
    public boolean hasSpecialty(String value) { return specialties.contains(value); }

    public long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getSpecialty() {
        return specialty;
    }

    public List<TimeSlot> getWorkingHours() {
        return workingHours;
    }

    public List<TimeSlot> getUnavailableSlots() {
        return unavailableSlots;
    }

    public boolean isAvailable(TimeSlot slot) {
        if (slot == null) {
            throw new IllegalArgumentException(
                    "Time slot cannot be null"
            );
        }

        boolean withinWorkingHours = workingHours.stream()
                .anyMatch(workingSlot -> workingSlot.contains(slot));

        boolean overlapsUnavailability = unavailableSlots.stream()
                .anyMatch(unavailableSlot -> unavailableSlot.overlaps(slot));

        return withinWorkingHours && !overlapsUnavailability;
    }
}