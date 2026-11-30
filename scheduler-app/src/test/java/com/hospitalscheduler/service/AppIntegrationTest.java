package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.repository.HospitalWeek;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests JUnit 5 d'intégration du module scheduler-app (périmètre J1-YO + J2-YO + Core + Persistence).
 */
class AppIntegrationTest {

    // [NOTE] Vérifie que le jeu démo (6 demandes) se traduit proprement vers OptimizationProblem Core.
    @Test
    void demoWeekMapsCleanlyToOptimizationProblem() {
        HospitalWeek week = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));
        OptimizationProblem problem = HospitalWeekMapper.toOptimizationProblem(week);

        assertEquals(DayOfWeek.MONDAY, week.startsOn().getDayOfWeek());
        assertEquals(6, week.requests().size());
        assertEquals(6, problem.getRequests().size());
        assertEquals(4, problem.getDoctors().size());
        assertEquals(3, problem.getRooms().size());
        assertEquals(3, HospitalWeekMapper.toCoreUrgency(HospitalWeek.Urgency.URGENT));
        assertEquals(2, HospitalWeekMapper.toCoreUrgency(HospitalWeek.Urgency.PRIORITY));
        assertEquals(1, HospitalWeekMapper.toCoreUrgency(HospitalWeek.Urgency.ROUTINE));
    }

    // [NOTE] Vérifie que les créneaux adjacents ne se chevauchent pas et que pauses/absences rendent le médecin indisponible.
    @Test
    void timeSlotHalfOpenAndDoctorAvailabilityRespectBreaksAndAbsences() {
        HospitalWeek week = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));
        OptimizationProblem problem = HospitalWeekMapper.toOptimizationProblem(week);
        Doctor sarah = problem.getDoctors().get(0);

        TimeSlot morningSlot = new TimeSlot(LocalDateTime.of(2026, 11, 23, 9, 0), LocalDateTime.of(2026, 11, 23, 9, 30));
        TimeSlot adjacentSlot = new TimeSlot(LocalDateTime.of(2026, 11, 23, 9, 30), LocalDateTime.of(2026, 11, 23, 10, 0));
        TimeSlot lunchSlot = new TimeSlot(LocalDateTime.of(2026, 11, 23, 12, 0), LocalDateTime.of(2026, 11, 23, 12, 30));
        TimeSlot absenceSlot = new TimeSlot(LocalDateTime.of(2026, 11, 25, 15, 0), LocalDateTime.of(2026, 11, 25, 15, 30));

        assertFalse(morningSlot.overlaps(adjacentSlot));
        assertTrue(sarah.isAvailable(morningSlot));
        assertFalse(sarah.isAvailable(lunchSlot));
        assertFalse(sarah.isAvailable(absenceSlot));
    }

    // [NOTE] Vérifie que le générateur est reproductible à graine fixe et produit un témoin à 0 conflit en mode FAISABLE.
    @Test
    void generatorIsReproducibleAndProducesFeasibleWitness() {
        HospitalWeek base = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));

        InstanceGenerator g1 = new InstanceGenerator(12, 42L, InstanceGenerator.Profile.FAISABLE);
        HospitalWeek w1 = g1.generateWeek(base);
        InstanceGenerator g2 = new InstanceGenerator(12, 42L, InstanceGenerator.Profile.FAISABLE);
        HospitalWeek w2 = g2.generateWeek(base);

        assertEquals(12, w1.requests().size());
        assertEquals(w1.requests(), w2.requests());

        OptimizationProblem p1 = HospitalWeekMapper.toOptimizationProblem(w1);
        assertTrue(ScheduleCompletenessValidator.isComplete(p1, g1.getWitnessSchedule()));
        assertEquals(0, countHardConflicts(g1.getWitnessSchedule()));
    }

    // [NOTE] Vérifie le générateur sur les tailles extrêmes 0 et 150 demandes.
    @Test
    void generatorHandlesZeroAndOneHundredFiftyRequests() {
        HospitalWeek base = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));

        HospitalWeek w0 = new InstanceGenerator(0, 42L, InstanceGenerator.Profile.FAISABLE).generateWeek(base);
        HospitalWeek w150 = new InstanceGenerator(150, 42L, InstanceGenerator.Profile.STRESS).generateWeek(base);

        assertTrue(w0.requests().isEmpty());
        assertEquals(150, w150.requests().size());
    }

    // [NOTE] Preuve J1-YO : la fabrique de démo est déterministe et tous les codes (demandes, médecins, salles) sont uniques.
    @Test
    void j1DemoFactoryIsStableWithUniqueCodes() {
        HospitalWeek w1 = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));
        HospitalWeek w2 = DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23));

        assertEquals(w1, w2);
        Set<String> reqCodes = new HashSet<>();
        w1.requests().forEach(r -> assertTrue(reqCodes.add(r.code()), "Code demande dupliqué: " + r.code()));
        Set<String> docCodes = new HashSet<>();
        w1.doctors().forEach(d -> assertTrue(docCodes.add(d.code()), "Code médecin dupliqué: " + d.code()));
        Set<String> roomCodes = new HashSet<>();
        w1.rooms().forEach(r -> assertTrue(roomCodes.add(r.code()), "Code salle dupliqué: " + r.code()));
    }

    // [NOTE] Preuve J1-YO : aller-retour JSON v1 sans perte, lecture de datasets/demo-6.json et rejet d'une version inconnue.
    @Test
    void j1VersionedJsonCodecRoundTripsDemoWeekAndRejectsUnsupportedVersion() throws IOException {
        HospitalWeek demo = DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday());
        HospitalWeekJsonCodec.DatasetMetadata meta =
                new HospitalWeekJsonCodec.DatasetMetadata("DemoInstanceFactory", demo.requests().size(), null, "DEMO");

        String json = HospitalWeekJsonCodec.toJson(demo, meta);
        assertTrue(json.contains("\"schemaVersion\": 1"));

        HospitalWeekJsonCodec.VersionedDataset reloaded = HospitalWeekJsonCodec.fromJson(json);
        assertEquals(1, reloaded.schemaVersion());
        assertEquals("DemoInstanceFactory", reloaded.metadata().source());
        assertEquals(demo, reloaded.week());

        String badVersionJson = json.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99");
        assertThrows(IllegalArgumentException.class, () -> HospitalWeekJsonCodec.fromJson(badVersionJson));

        Path datasetPath = Path.of("..", "datasets", "demo-6.json");
        assertTrue(Files.exists(datasetPath), "Le fichier datasets/demo-6.json doit exister");
        HospitalWeekJsonCodec.VersionedDataset fromDisk = HospitalWeekJsonCodec.readFile(datasetPath);
        assertEquals(1, fromDisk.schemaVersion());
        assertEquals(6, fromDisk.week().requests().size());
        assertEquals(demo, fromDisk.week());
    }

    // [NOTE] Preuve J2-YO : tailles 0/6/150, graine répétée, traçabilité métadonnées et séparation FAISABLE vs STRESS.
    @Test
    void j2GeneratorCoversSizesZeroSixAndOneHundredFiftyAndTracksMetadata() {
        HospitalDataService service = new HospitalDataService();

        // Taille 0
        service.generateInstance(0, 1001L, InstanceGenerator.Profile.FAISABLE);
        assertEquals(0, service.getRequests().size());
        assertEquals(1001L, service.getLastDatasetMetadata().seed());
        assertEquals("FAISABLE", service.getLastDatasetMetadata().profile());

        // Taille 6 reproductible + témoin faisable conservé uniquement pour contrôle (pas injecté dans currentSchedule)
        service.generateInstance(6, 777L, InstanceGenerator.Profile.FAISABLE);
        HospitalWeek firstSix = service.getCurrentWeek();
        assertEquals(6, firstSix.requests().size());
        assertEquals(777L, service.getLastDatasetMetadata().seed());
        assertTrue(service.getCurrentSchedule().getAppointments().isEmpty(),
                "Le témoin faisable ne doit jamais devenir automatiquement le planning courant");
        assertNotNull(service.getLastWitnessSchedule());
        assertEquals(6, service.getLastWitnessSchedule().getAppointments().size());
        assertEquals(0, countHardConflicts(service.getLastWitnessSchedule()));

        service.generateInstance(6, 777L, InstanceGenerator.Profile.FAISABLE);
        assertEquals(firstSix.requests(), service.getCurrentWeek().requests());

        // Profil STRESS séparé du profil FAISABLE (taille 150)
        service.generateInstance(150, 99L, InstanceGenerator.Profile.STRESS);
        assertEquals(150, service.getRequests().size());
        assertEquals("STRESS", service.getLastDatasetMetadata().profile());
        assertEquals(99L, service.getLastDatasetMetadata().seed());
        assertTrue(service.getLastWitnessSchedule().getAppointments().isEmpty(),
                "Un profil STRESS ne prétend pas fournir un témoin faisable");
    }

    // [NOTE] Preuve J2-YO : vérifie que toutes les saisies invalides (durée, fenêtre courte/hors semaine, nom vide) sont rejetées proprement.
    @Test
    void j2RejectsInvalidDurationAndInvalidWindowsWithReadableErrors() {
        HospitalDataService service = new HospitalDataService();
        HospitalWeek week = service.getCurrentWeek();
        HospitalWeek.Window validMon = DemoInstanceFactory.windowOf(
                week.startsOn(), 0, 9, 0, 11, 0, week.hospital().timeZone());

        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, 0,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, -15,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, 20,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, 1500,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));

        assertThrows(IllegalArgumentException.class,
                () -> DemoInstanceFactory.windowOf(week.startsOn(), 0, 11, 0, 10, 0, week.hospital().timeZone()));

        HospitalWeek.Window tooShort = DemoInstanceFactory.windowOf(
                week.startsOn(), 0, 9, 0, 9, 15, week.hospital().timeZone());
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, 30,
                        HospitalWeek.Urgency.ROUTINE, tooShort, null));

        HospitalWeek.Window nextWeek = DemoInstanceFactory.windowOf(
                week.startsOn().plusWeeks(1), 0, 9, 0, 11, 0, week.hospital().timeZone());
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "CARDIOLOGIE", null, 30,
                        HospitalWeek.Urgency.ROUTINE, nextWeek, null));

        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient(" ", "", "CARDIOLOGIE", null, 30,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.addRequestWithPatient("Ali Test", "", "INCONNUE", null, 30,
                        HospitalWeek.Urgency.ROUTINE, validMon, null));
    }

    // [NOTE] Preuve J2-YO : création, modification, sauvegarde/rechargement repository, suppression et export/import JSON.
    @Test
    void j2CreateEditSaveReloadDeleteAndJsonExportImportPatientsAndRequests() throws IOException {
        HospitalDataService service = new HospitalDataService();
        HospitalWeek week = service.getCurrentWeek();
        HospitalWeek.Window monMorning = DemoInstanceFactory.windowOf(
                week.startsOn(), 0, 8, 0, 12, 0, week.hospital().timeZone());

        // 1. Création
        service.addRequestWithPatient("Nadia Test", "nadia@chu.ma", "CARDIOLOGIE", null, 30,
                HospitalWeek.Urgency.ROUTINE, monMorning, "ECG");
        assertEquals(7, service.getRequests().size());
        HospitalWeek.Request created = service.getRequests().get(6);

        // 2. Modification patient + demande
        HospitalWeek.Window tueAfternoon = DemoInstanceFactory.windowOf(
                week.startsOn(), 1, 14, 0, 17, 0, week.hospital().timeZone());
        service.updateRequestAndPatient(
                created.code(), "Nadia Modifiée", "nadia.mod@chu.ma", "NEUROLOGIE",
                60, HospitalWeek.Urgency.URGENT, tueAfternoon, "EEG");

        // 3. Sauvegarde + rechargement depuis le repository
        service.saveCurrentWeekToRepository();
        assertTrue(service.loadWeekFromRepository(week.hospital().code(), week.startsOn()));

        HospitalWeek.Request reloadedReq = service.getRequests().stream()
                .filter(r -> r.code().equals(created.code())).findFirst().orElseThrow();
        HospitalWeek.Patient reloadedPat = service.getPatients().stream()
                .filter(p -> p.code().equals(created.patientCode())).findFirst().orElseThrow();

        assertEquals("Nadia Modifiée", reloadedPat.displayName());
        assertEquals("nadia.mod@chu.ma", reloadedPat.email());
        assertEquals("NEUROLOGIE", reloadedReq.specialtyCode());
        assertEquals(60, reloadedReq.durationMinutes());
        assertEquals(HospitalWeek.Urgency.URGENT, reloadedReq.urgency());
        assertEquals(List.of(tueAfternoon), reloadedReq.availability());

        // 4. Export / Import JSON versionné
        Path tmpJson = Files.createTempFile("hospital-j2-", ".json");
        try {
            service.exportCurrentWeekToJson(tmpJson);
            HospitalDataService otherService = new HospitalDataService();
            HospitalWeekJsonCodec.VersionedDataset imported = otherService.importWeekFromJson(tmpJson);
            assertEquals(1, imported.schemaVersion());
            assertEquals(7, otherService.getRequests().size());
            assertTrue(otherService.getPatients().stream().anyMatch(p -> "Nadia Modifiée".equals(p.displayName())));
        } finally {
            Files.deleteIfExists(tmpJson);
        }

        // 5. Suppression
        service.removeRequest(reloadedReq);
        assertEquals(6, service.getRequests().size());
    }

    // [NOTE] Helper local de test pour vérifier qu'un planning témoin généré n'a aucun conflit dur.
    private static int countHardConflicts(Schedule schedule) {
        int conflicts = 0;
        List<Appointment> appts = schedule.getAppointments();
        for (int i = 0; i < appts.size(); i++) {
            Appointment a = appts.get(i);
            if (!a.getDoctor().isAvailable(a.getTimeSlot())) conflicts++;
            if (!a.getDoctor().getSpecialty().equals(a.getRequest().getSpecialty())) conflicts++;
            if (Duration.between(a.getTimeSlot().getStart(), a.getTimeSlot().getEnd()).toMinutes() != a.getRequest().getDurationMinutes()) {
                conflicts++;
            }
            for (int j = i + 1; j < appts.size(); j++) {
                Appointment b = appts.get(j);
                if (a.getTimeSlot().overlaps(b.getTimeSlot())) {
                    if (a.getDoctor().getId() == b.getDoctor().getId()) conflicts++;
                    if (a.getRoom().getId() == b.getRoom().getId()) conflicts++;
                    if (a.getRequest().getPatient().getId() == b.getRequest().getPatient().getId()) conflicts++;
                }
            }
        }
        return conflicts;
    }
}
