package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.branchandbound.BranchAndBoundOptimizer;
import com.hospitalscheduler.optimization.config.OptimizationConfiguration;
import com.hospitalscheduler.optimization.genetic.GeneticOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.simulatedAnnealing.GeometricCooling;
import com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.ui.AlgorithmSettingsController;
import com.hospitalscheduler.ui.ExperimentLabController;
import com.hospitalscheduler.ui.LiveRunController;
import com.hospitalscheduler.ui.WeekCalendarCanvas;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.TimeUnit;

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
        assertEquals("CHU-DEMO", fromDisk.week().hospital().code());
        assertEquals(DemoInstanceFactory.defaultMonday(), fromDisk.week().startsOn());
        assertEquals(4, fromDisk.week().doctors().size());
        assertEquals(3, fromDisk.week().rooms().size());
        assertEquals(6, fromDisk.week().patients().size());
        assertEquals(6, fromDisk.week().requests().size());
        HospitalWeekJsonCodec.VersionedDataset diskRoundTrip = HospitalWeekJsonCodec.fromJson(
                HospitalWeekJsonCodec.toJson(fromDisk.week(), fromDisk.metadata()));
        assertEquals(fromDisk.week(), diskRoundTrip.week());
    }

    // [NOTE] Preuve J2-YO : tailles 0/6/150, graine répétée, traçabilité métadonnées et séparation FAISABLE vs STRESS.
    @Test
    void j2GeneratorCoversSizesZeroSixAndOneHundredFiftyAndTracksMetadata() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));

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
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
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
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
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
            HospitalDataService otherService = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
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

    // [NOTE] Vérifie J3-YO : exécution du GreedyOptimizer d'Aymane + DefaultFitnessEvaluator + sauvegarde/rechargement candidat.
    @Test
    void j3GreedyOptimizerProducesFeasibleScheduleAndSavesCandidate() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        OptimizationProblem problem = service.getCurrentProblem();
        FitnessEvaluator evaluator = new DefaultFitnessEvaluator(5.0, 3.0, 2.0);
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(service.getCurrentWeek().startsOn());
        Schedule initial = constructor.construct(problem, evaluator);
        OptimizationParameters params = new OptimizationParameters(42L, 100);
        StoppingPolicy policy = new StoppingPolicy(100, Optional.of(Duration.ofSeconds(10)), OptionalInt.empty());

        OptimizationRequest req = new OptimizationRequest(
                problem, params, evaluator, initial, Set.of(), policy, new RunControl());
        GreedyOptimizer greedy = new GreedyOptimizer(constructor);
        OptimizationResult result = greedy.optimize(req, p -> {});

        assertEquals(6, result.bestSchedule().getAppointments().size());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());

        service.setCurrentResult(result);
        ScheduleSnapshot.Algorithm alg = new ScheduleSnapshot.Algorithm("greedy.v1", "Greedy", "1");
        ScheduleSnapshot.StoredResult saved = service.saveCurrentCandidate("SCH-GREEDY-J3", alg, "{\"maxIterations\":100}", 42L);
        assertNotNull(saved);
        assertEquals(1, service.getSavedSchedules().size());

        service.loadSavedSchedule(service.getSavedSchedules().get(0));
        assertEquals(6, service.getCurrentSchedule().getAppointments().size());
        assertEquals(0, service.getCurrentFitness().hardViolations());
    }

    // [NOTE] Vérifie J3-YO : intégration directe avec le vrai BranchAndBoundOptimizer de scheduler-optimizers.
    @Test
    void j3BranchAndBoundOptimizerIntegratesCleanlyWithDemoWeek() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        OptimizationProblem problem = service.getCurrentProblem();
        FitnessEvaluator evaluator = new DefaultFitnessEvaluator(1.0, 1.0, 1.0);
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(service.getCurrentWeek().startsOn());
        Schedule initial = constructor.construct(problem, evaluator);
        OptimizationParameters params = new OptimizationParameters(42L, 5000);
        StoppingPolicy policy = new StoppingPolicy(5000, Optional.of(Duration.ofSeconds(10)), OptionalInt.empty());

        OptimizationRequest req = new OptimizationRequest(
                problem, params, evaluator, initial, Set.of(), policy, new RunControl());
        BranchAndBoundOptimizer bb = new BranchAndBoundOptimizer(service.getCurrentWeek().startsOn());
        OptimizationResult result = bb.optimize(req, p -> {});

        assertEquals(6, result.bestSchedule().getAppointments().size());
        assertEquals(0, result.bestFitness().hardViolations());
        assertTrue(result.status() == OptimizationStatus.OPTIMAL || result.status() == OptimizationStatus.FEASIBLE);
    }

    // [NOTE] Vérifie J3-YO : conversion coordonnées pixel <-> créneau (15 min), bornes de semaine et validation des paramètres invalides.
    @Test
    void j3CalendarCoordinateMappingBoundsAndParameterValidation() {
        LocalDate monday = LocalDate.of(2026, 11, 23);
        double canvasW = 1080.0;

        // Aller-retour exact Mercredi (jour 2) à 10:30
        double xWed = WeekCalendarCanvas.dayToX(2, canvasW) + 10.0;
        double y1030 = WeekCalendarCanvas.timeToY(LocalTime.of(10, 30)) + 2.0;
        LocalDateTime decoded = WeekCalendarCanvas.pixelToDateTime(monday, canvasW, xWed, y1030);
        assertEquals(LocalDateTime.of(2026, 11, 25, 10, 30), decoded);

        // Hors bornes (colonne horaire à gauche, au-dessus de l'en-tête, après 18:00, au-delà de vendredi)
        assertNull(WeekCalendarCanvas.pixelToDateTime(monday, canvasW, 10.0, y1030));
        assertNull(WeekCalendarCanvas.pixelToDateTime(monday, canvasW, xWed, 10.0));
        assertNull(WeekCalendarCanvas.pixelToDateTime(monday, canvasW, xWed, WeekCalendarCanvas.timeToY(LocalTime.of(18, 0)) + 5.0));
        assertNull(WeekCalendarCanvas.pixelToDateTime(monday, canvasW, canvasW + 50.0, y1030));

        // Validation des paramètres invalides (AlgorithmSettingsController)
        assertFalse(AlgorithmSettingsController.validateParameters("abc", "Greedy", "100", "0.95", "0.05").isEmpty());
        assertFalse(AlgorithmSettingsController.validateParameters("42", "Simulated Annealing", "0", "0.95", "0.05").isEmpty());
        assertFalse(AlgorithmSettingsController.validateParameters("42", "Simulated Annealing", "100", "1.0", "0.05").isEmpty());
        assertFalse(AlgorithmSettingsController.validateParameters("42", "Genetic Algorithm", "100", "0.95", "1.5").isEmpty());
        assertEquals("", AlgorithmSettingsController.validateParameters("42", "Simulated Annealing", "100.0", "0.95", "0.05"));
    }

    // [NOTE] Vérifie Tâche 2 : CRUD complet (création, modification, rechargement, suppression) Départements, Médecins et Salles.
    @Test
    void task2CrudDepartmentsDoctorsAndRoomsWithReloadAndDelete() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        int initialDepts = service.getDepartments().size();
        int initialDocs = service.getDoctors().size();
        int initialRooms = service.getRooms().size();

        // 1. Département : création, modification, protection contre suppression si référencé
        service.saveDepartment("DEP-DERMA", "Pôle Dermatologie");
        assertEquals(initialDepts + 1, service.getDepartments().size());
        service.saveDepartment("DEP-DERMA", "Pôle Dermatologie Avancée");
        assertEquals(initialDepts + 1, service.getDepartments().size());

        // 2. Médecin : création avec spécialités, horaires 9h-17h, pause 12h-13h et mercredi off (index 2)
        service.saveDoctor(
                "DOC-99", "Dr. Salma Test", "s.test@chu.ma", "DEP-DERMA",
                List.of("CARDIOLOGIE", "PEDIATRIE"), 9, 17, 12, 13, List.of(2));
        assertEquals(initialDocs + 1, service.getDoctors().size());

        HospitalWeek.Doctor savedDoc = null;
        for (HospitalWeek.Doctor d : service.getDoctors()) {
            if ("DOC-99".equals(d.code())) { savedDoc = d; break; }
        }
        assertNotNull(savedDoc);
        assertEquals(4, savedDoc.availability().size()); // 5 jours - 1 jour off
        assertEquals(4, savedDoc.breaks().size());
        assertEquals(1, savedDoc.absences().size());

        // 3. Salle : création avec type et équipements
        service.saveRoom(
                "ROOM-999", "Salle 999 - Test", "DEP-DERMA", "EXAM",
                List.of(new HospitalWeek.EquipmentQuantity("ECG", 1), new HospitalWeek.EquipmentQuantity("ECHO", 1)));
        assertEquals(initialRooms + 1, service.getRooms().size());

        // Protection : DEP-DERMA est référencé par DOC-99 et ROOM-999
        assertThrows(IllegalArgumentException.class, () -> service.removeDepartment("DEP-DERMA"));

        // 4. Sauvegarde + rechargement complet depuis le repository
        service.saveCurrentWeekToRepository();
        assertTrue(service.loadWeekFromRepository(
                service.getCurrentWeek().hospital().code(), service.getCurrentWeek().startsOn()));
        assertEquals(initialDocs + 1, service.getDoctors().size());
        assertEquals(initialRooms + 1, service.getRooms().size());

        // 5. Suppression propre dans l'ordre inverse des dépendances
        service.removeDoctor("DOC-99");
        service.removeRoom("ROOM-999");
        service.removeDepartment("DEP-DERMA");
        assertEquals(initialDocs, service.getDoctors().size());
        assertEquals(initialRooms, service.getRooms().size());
        assertEquals(initialDepts, service.getDepartments().size());
    }

    // [NOTE] Vérifie Tâche 2 : course parallèle de 2 moteurs via LocalRunManager, réception de RunEvent, Pause/Resume et comparaison.
    @Test
    void task2LocalRunManagerRunsTwoEnginesInParallelWithEventsAndComparison() throws Exception {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        OptimizationProblem problem = service.getCurrentProblem();
        FitnessEvaluator evaluator = new DefaultFitnessEvaluator(5.0, 3.0, 2.0);
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(service.getCurrentWeek().startsOn());
        Schedule initial = constructor.construct(problem, evaluator);
        OptimizationParameters params = new OptimizationParameters(42L, 60);
        StoppingPolicy policy = new StoppingPolicy(60, Optional.of(Duration.ofSeconds(10)), OptionalInt.empty());

        List<RunEvent> receivedEvents = Collections.synchronizedList(new ArrayList<>());

        try (DefaultRunManager manager = new DefaultRunManager(2, 4)) {
            SimulatedAnnealingOptimizer sa = new SimulatedAnnealingOptimizer(
                    new GeometricCooling(50.0, 0.95, 0.05), false, false);
            GeneticOptimizer ga = new GeneticOptimizer(service.getCurrentWeek().startsOn());

            RunHandle saHandle = manager.submit(
                    sa,
                    control -> new OptimizationRequest(problem, params, evaluator, initial, Set.of(), policy, control),
                    receivedEvents::add);
            RunHandle gaHandle = manager.submit(
                    ga,
                    control -> new OptimizationRequest(problem, params, evaluator, initial, Set.of(), policy, control),
                    receivedEvents::add);

            // Exercice Pause / Resume coopératif sans blocage
            saHandle.pause();
            saHandle.resume();

            OptimizationResult saResult = saHandle.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
            OptimizationResult gaResult = gaHandle.result().toCompletableFuture().get(10, TimeUnit.SECONDS);

            assertNotNull(saResult);
            assertNotNull(gaResult);
            assertEquals(0, saResult.bestFitness().hardViolations());
            assertEquals(0, gaResult.bestFitness().hardViolations());
            assertFalse(receivedEvents.isEmpty());

            // Vérifie le score de tracé et le comparateur de meilleur résultat
            double scoreHighViol = LiveRunController.computePlotScore(new FitnessBreakdown(2, 10.0));
            double scoreZeroViol = LiveRunController.computePlotScore(new FitnessBreakdown(0, 500.0));
            assertEquals(10.0, scoreHighViol);
            assertEquals(500.0, scoreZeroViol); // chart shows soft cost; conflicts are a separate column

            OptimizationResult winner = LiveRunController.pickBetterResult(gaResult, saResult);
            assertNotNull(winner);
        }
    }

    // [NOTE] Vérifie Tâche 3 : glisser-déposer un rendez-vous dans un conflit puis le remettre à sa place avec changement de score.
    @Test
    void task3DragIntoConflictAndMoveBackUpdatesScore() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        FitnessEvaluator evaluator = new DefaultFitnessEvaluator(5.0, 3.0, 2.0);
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(service.getCurrentWeek().startsOn());
        Schedule initial = constructor.construct(service.getCurrentProblem(), evaluator);
        GreedyOptimizer greedy = new GreedyOptimizer(constructor);
        OptimizationRequest req = new OptimizationRequest(
                service.getCurrentProblem(),
                new OptimizationParameters(42L, 50),
                evaluator, initial, Set.of(),
                new StoppingPolicy(50, Optional.of(Duration.ofSeconds(10)), OptionalInt.empty()),
                new RunControl());
        service.setCurrentResult(greedy.optimize(req, p -> {}));

        Appointment target = service.getCurrentSchedule().getAppointments().get(0);
        long reqId = target.getRequest().getId();
        LocalDateTime originalStart = target.getTimeSlot().getStart();

        // Déplace sur la pause déjeuner du médecin (12:00) -> crée un conflit dur
        LocalDateTime conflictStart = LocalDateTime.of(originalStart.toLocalDate(), LocalTime.of(12, 0));
        HospitalDataService.MoveOutcome intoConflict = service.moveAppointment(reqId, conflictStart, evaluator);
        assertTrue(intoConflict.moved());
        assertEquals(0, intoConflict.before().hardViolations());
        assertTrue(intoConflict.after().hardViolations() > 0);

        // Remet à sa position d'origine -> revient à 0 violation dure
        HospitalDataService.MoveOutcome backClean = service.moveAppointment(reqId, originalStart, evaluator);
        assertTrue(backClean.moved());
        assertTrue(backClean.before().hardViolations() > 0);
        assertEquals(0, backClean.after().hardViolations());
    }

    // [NOTE] Vérifie Tâche 3 : verrouillage d'un rendez-vous préservé lors d'une absence médecin et d'une arrivée urgente.
    @Test
    void task3LockPreservedAcrossDoctorAbsenceAndUrgentArrivalRescheduling() {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        FitnessEvaluator evaluator = new DefaultFitnessEvaluator(5.0, 3.0, 2.0);
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(service.getCurrentWeek().startsOn());
        Schedule initial = constructor.construct(service.getCurrentProblem(), evaluator);
        GreedyOptimizer greedy = new GreedyOptimizer(constructor);
        OptimizationParameters params = new OptimizationParameters(42L, 80);
        StoppingPolicy policy = new StoppingPolicy(80, Optional.of(Duration.ofSeconds(10)), OptionalInt.empty());
        OptimizationRequest req = new OptimizationRequest(
                service.getCurrentProblem(), params, evaluator, initial, Set.of(), policy, new RunControl());
        service.setCurrentResult(greedy.optimize(req, p -> {}));

        // Verrouille le premier rendez-vous
        Appointment lockedAppt = service.getCurrentSchedule().getAppointments().get(0);
        long lockedReqId = lockedAppt.getRequest().getId();
        assertTrue(service.toggleLock(lockedReqId));
        assertTrue(service.isLocked(lockedReqId));

        // Un rendez-vous verrouillé ne peut pas être déplacé par drag-and-drop
        assertThrows(IllegalStateException.class,
                () -> service.moveAppointment(lockedReqId, lockedAppt.getTimeSlot().getStart().plusMinutes(15), evaluator));

        // 1. Replanification après absence d'un médecin (DOC-04, vendredi = index 4)
        SimulatedAnnealingOptimizer sa = new SimulatedAnnealingOptimizer(new GeometricCooling(50.0, 0.95, 0.05), false, false);
        HospitalDataService.RescheduleOutcome absenceOut =
                service.rescheduleDoctorAbsence("DOC-04", 4, sa, params, evaluator, policy);
        assertNotNull(absenceOut.result());
        assertEquals(1, absenceOut.preservedLocks());
        verifyLockedUnchanged(service.getCurrentSchedule(), lockedAppt);

        // 2. Replanification après arrivée urgente
        HospitalDataService.RescheduleOutcome urgentOut =
                service.rescheduleUrgentArrival("Urgence Demo", "CARDIOLOGIE", 30, 0, sa, params, evaluator, policy);
        assertNotNull(urgentOut.result());
        assertEquals(7, service.getCurrentSchedule().getAppointments().size());
        assertEquals(1, urgentOut.preservedLocks());
        verifyLockedUnchanged(service.getCurrentSchedule(), lockedAppt);
    }

    private static void verifyLockedUnchanged(Schedule schedule, Appointment expected) {
        Appointment actual = null;
        for (Appointment a : schedule.getAppointments()) {
            if (a.getRequest().getId() == expected.getRequest().getId()) {
                actual = a;
                break;
            }
        }
        assertNotNull(actual);
        assertEquals(expected.getDoctor().getId(), actual.getDoctor().getId());
        assertEquals(expected.getRoom().getId(), actual.getRoom().getId());
        assertEquals(expected.getTimeSlot().getStart(), actual.getTimeSlot().getStart());
        assertEquals(expected.getTimeSlot().getEnd(), actual.getTimeSlot().getEnd());
    }

    // [NOTE] Vérifie Tâche 3 : export/import CSV du Labo et calcul statistique (meilleur, moyenne, écart-type, classement).
    @Test
    void task3ExperimentLabCsvRoundTripAndSummaryStatistics() throws IOException {
        List<ExperimentLabController.ExperimentRow> rows = List.of(
                new ExperimentLabController.ExperimentRow("Simulated Annealing", 1L, 500, 0, 100.0, 40L, "FEASIBLE"),
                new ExperimentLabController.ExperimentRow("Simulated Annealing", 2L, 500, 0, 120.0, 50L, "FEASIBLE"),
                new ExperimentLabController.ExperimentRow("Greedy", 1L, 1, 0, 180.0, 5L, "FEASIBLE")
        );

        Path tmpCsv = Files.createTempFile("hospital-lab-", ".csv");
        try {
            ExperimentLabController.exportRowsToCsv(tmpCsv, rows);
            List<ExperimentLabController.ExperimentRow> imported = ExperimentLabController.importRowsFromCsv(tmpCsv);
            assertEquals(3, imported.size());
            assertEquals("Simulated Annealing", imported.get(0).algorithm());

            List<ExperimentLabController.AlgorithmSummary> summaries =
                    ExperimentLabController.summarizeByAlgorithm(imported);
            assertEquals(2, summaries.size());
            // Simulated Annealing a une meilleure moyenne (110 vs 180) donc classé 1er
            assertEquals("Simulated Annealing", summaries.get(0).algorithm());
            assertEquals(2, summaries.get(0).runCount());
            assertEquals(100.0, summaries.get(0).bestSoftCost(), 1e-6);
            assertEquals(110.0, summaries.get(0).meanSoftCost(), 1e-6);
            assertTrue(summaries.get(0).stdDevSoftCost() > 14.0 && summaries.get(0).stdDevSoftCost() < 14.2);
        } finally {
            Files.deleteIfExists(tmpCsv);
        }
    }

    // [NOTE] Vérifie l'intégration complète UI/Service avec DefaultOptimizationService, OptimizerRegistry et DefaultRunManager.
    @Test
    void backendIntegrationUsesDefaultOptimizationServiceAndOptimizerRegistryWithDefaultRunManager() throws Exception {
        HospitalDataService service = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        assertTrue(service.isRegisteredEngine("greedy.v1"));
        assertTrue(service.isRegisteredEngine("bb.v1"));
        assertTrue(service.isRegisteredEngine("ga.v1"));

        OptimizationService.PreparedSchedule prepared = service.prepareCurrentWeekForRun();
        OptimizationConfiguration config = new OptimizationConfiguration(
                "ga.v1",
                42L,
                25,
                Optional.of(Duration.ofSeconds(10)),
                OptionalInt.empty(),
                new OptimizationConfiguration.Weights(5.0, 3.0, 2.0),
                "structural-seed.v1");
        OptimizationService.ExecutionPlan plan = service.planRegisteredRun(prepared, "SCH-GA-BACKEND", config);

        List<RunEvent> events = Collections.synchronizedList(new ArrayList<>());
        try (DefaultRunManager manager = new DefaultRunManager(2, 4)) {
            RunHandle handle = manager.submit(plan.optimizer(), plan::request, events::add);
            OptimizationResult result = handle.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(0, result.bestFitness().hardViolations());
            assertFalse(events.isEmpty());
        }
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
