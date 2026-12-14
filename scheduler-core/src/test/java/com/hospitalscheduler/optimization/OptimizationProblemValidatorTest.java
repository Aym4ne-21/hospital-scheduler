package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OptimizationProblemValidatorTest {
    private final Doctor doctor = new Doctor(1, "Dr Ali", "Cardiology", List.of(), List.of());
    private final Room room = new Room(1, "Room A", Set.of());
    private final Patient patient = new Patient(1, "Ahmed");
    private final AppointmentRequest request = request(patient, "Cardiology", 30);

    @Test
    void acceptsValidProblemWithTheSameIdAcrossTypes() {
        assertDoesNotThrow(() -> OptimizationProblemValidator.validate(problemWith(request)));
    }

    @Test
    void acceptsEmptyProblem() {
        assertDoesNotThrow(() -> OptimizationProblemValidator.validate(
                new OptimizationProblem(List.of(), List.of(), List.of())));
    }

    @Test
    void rejectsNullProblem() {
        assertInvalid(null, "Optimization problem is required");
    }

    @Test
    void rejectsDuplicateDoctorIds() {
        Doctor duplicate = new Doctor(1, "Dr Sara", "Cardiology", List.of(), List.of());
        assertInvalid(new OptimizationProblem(List.of(doctor, duplicate), List.of(room), List.of(request)),
                "Duplicate doctor ID: 1");
    }

    @Test
    void rejectsDuplicateRoomIds() {
        Room duplicate = new Room(1, "Room B", Set.of());
        assertInvalid(new OptimizationProblem(List.of(doctor), List.of(room, duplicate), List.of(request)),
                "Duplicate room ID: 1");
    }

    @Test
    void rejectsDuplicateRequestIds() {
        AppointmentRequest duplicate = request(patient, "Cardiology", 15);
        assertInvalid(new OptimizationProblem(List.of(doctor), List.of(room), List.of(request, duplicate)),
                "Duplicate appointment request ID: 1");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonpositiveDuration(int duration) {
        assertInvalid(problemWith(request(patient, "Cardiology", duration)),
                "Appointment request 1 must have a positive duration");
    }

    @Test
    void rejectsMissingPatient() {
        assertInvalid(problemWith(request(null, "Cardiology", 30)),
                "Appointment request 1 must have a patient");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \t"})
    void rejectsMissingSpecialty(String specialty) {
        assertInvalid(problemWith(request(patient, specialty, 30)),
                "Appointment request 1 must have a nonblank specialty");
    }

    @Test
    void rejectsRequestsWithoutDoctors() {
        assertInvalid(new OptimizationProblem(List.of(), List.of(room), List.of(request)),
                "At least one doctor is required when appointment requests exist");
    }

    @Test
    void rejectsRequestsWithoutRooms() {
        assertInvalid(new OptimizationProblem(List.of(doctor), List.of(), List.of(request)),
                "At least one room is required when appointment requests exist");
    }

    private AppointmentRequest request(Patient patient, String specialty, int duration) {
        return new AppointmentRequest(1, patient, specialty, duration, 2, List.of(), Set.of());
    }

    private OptimizationProblem problemWith(AppointmentRequest request) {
        return new OptimizationProblem(List.of(doctor), List.of(room), List.of(request));
    }

    private void assertInvalid(OptimizationProblem problem, String expectedMessage) {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> OptimizationProblemValidator.validate(problem));
        assertEquals(expectedMessage, exception.getMessage());
    }
}
