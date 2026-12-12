package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.OptimizationStatus;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.persistence.HospitalRepositoryJdbc;
import com.hospitalscheduler.persistence.ScheduleRepositoryJdbc;
import com.hospitalscheduler.repository.HospitalRepository;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;
import com.hospitalscheduler.repository.ScheduleRepository;
import com.hospitalscheduler.repository.ScheduleSnapshot;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Service applicatif central (100 % Java pur, zéro dépendance JavaFX).
 * Connecte l'interface aux contrats d'Ilyass (commit bfb086f / V004 : HospitalRepository, ScheduleRepository,
 * saveResult / loadResult, CoreModelMapper, deleteRequest) et d'Aymane (OptimizationProblem, OptimizationResult).
 */
public final class HospitalDataService {

    private final InMemoryHospitalRepository inMemoryHospitalRepo = new InMemoryHospitalRepository();
    private final InMemoryScheduleRepository inMemoryScheduleRepo = new InMemoryScheduleRepository();

    private HospitalRepository hospitalRepository = inMemoryHospitalRepo;
    private ScheduleRepository scheduleRepository = inMemoryScheduleRepo;
    private DatabaseConfig activeDbConfig = DatabaseConfig.fromEnvironment();
    private boolean postgresConnected = false;

    private HospitalWeek currentWeek;
    private OptimizationProblem currentProblem;
    private Schedule currentSchedule = new Schedule(List.of());
    private FitnessBreakdown currentFitness;
    private OptimizationResult currentResult;
    private final Set<Long> lockedRequestIds = new HashSet<>();
    private HospitalWeekJsonCodec.DatasetMetadata lastDatasetMetadata =
            new HospitalWeekJsonCodec.DatasetMetadata("DemoInstanceFactory", 6, null, "DEMO");
    private Schedule lastWitnessSchedule; // Témoin faisable conservé uniquement pour contrôle J2-YO

    private final List<Department> departments = new ArrayList<>();
    private final List<Specialty> specialties = new ArrayList<>();
    private final List<Doctor> doctors = new ArrayList<>();
    private final List<Room> rooms = new ArrayList<>();
    private final List<Patient> patients = new ArrayList<>();
    private final List<Request> requests = new ArrayList<>();
    private final List<ScheduleSnapshot.Stored> savedSchedules = new ArrayList<>();

    private final List<Runnable> stateListeners = new ArrayList<>();

    // [NOTE] Initialise le service avec le jeu de démonstration (6 demandes) en mode mémoire.
    public HospitalDataService() {
        loadDemoDataset(DemoInstanceFactory.defaultMonday());
    }

    // [NOTE] Enregistre un écran/contrôleur pour être prévenu automatiquement dès que les données changent.
    public void addStateListener(Runnable listener) {
        if (listener != null) stateListeners.add(listener);
    }

    // [NOTE] Préviens tous les écrans abonnés qu'il faut rafraîchir les tableaux, KPI et calendrier.
    private void notifyStateChanged() {
        for (Runnable r : stateListeners) r.run();
    }

    // ==================== CONNEXION BASE DE DONNÉES (ILYASS) ====================

    // [NOTE] Indique si l'application travaille actuellement sur PostgreSQL (true) ou en mémoire (false).
    public boolean isPostgresConnected() {
        return postgresConnected;
    }

    // [NOTE] Retourne la configuration JDBC active (URL, utilisateur, mot de passe).
    public DatabaseConfig getActiveDbConfig() {
        return activeDbConfig;
    }

    // [NOTE] Bascule l'application sur les vrais DAO PostgreSQL d'Ilyass (HospitalRepositoryJdbc & ScheduleRepositoryJdbc).
    public void connectToPostgres(DatabaseConfig config) throws SQLException {
        Objects.requireNonNull(config);
        DataSource ds = config.createDataSource();
        DatabaseConfig.testConnection(ds);
        this.hospitalRepository = new HospitalRepositoryJdbc(ds);
        this.scheduleRepository = new ScheduleRepositoryJdbc(ds);
        this.activeDbConfig = config;
        this.postgresConnected = true;
        refreshSavedSchedules();
        notifyStateChanged();
    }

    // [NOTE] Revient en mode hors-ligne (repositories en mémoire) sans fermer l'application.
    public void switchToInMemoryMode() {
        this.hospitalRepository = inMemoryHospitalRepo;
        this.scheduleRepository = inMemoryScheduleRepo;
        this.postgresConnected = false;
        refreshSavedSchedules();
        notifyStateChanged();
    }

    // [NOTE] Charge une semaine complète depuis le repository actif (PostgreSQL ou Mémoire) pour un hôpital et un lundi.
    public boolean loadWeekFromRepository(String hospitalCode, LocalDate startsOn) {
        LocalDate monday = DemoInstanceFactory.ensureMonday(startsOn);
        Optional<HospitalWeek> loaded = hospitalRepository.loadWeek(hospitalCode, monday);
        if (loaded.isEmpty()) {
            return false;
        }
        applyWeek(loaded.get());
        refreshSavedSchedules();
        return true;
    }

    // [NOTE] Sauvegarde toute la semaine courante en base puis la recharge afin de récupérer les vrais IDs générés par PostgreSQL.
    public void saveCurrentWeekToRepository() {
        hospitalRepository.saveWeek(currentWeek);
        Optional<HospitalWeek> reloaded = hospitalRepository.loadWeek(
                currentWeek.hospital().code(), currentWeek.startsOn());
        if (reloaded.isPresent()) {
            applyWeek(reloaded.get());
        }
        refreshSavedSchedules();
    }

    /**
     * Sauvegarde le résultat complet via ScheduleRepository.saveResult(...) (V004 : hard_violations,
     * soft_cost, optimizer_status, time_zone, schedule_fitness_history).
     */
    // [NOTE] Enregistre le planning optimisé courant (candidat + score + historique) via ScheduleRepository.saveResult (V004).
    public ScheduleSnapshot.StoredResult saveCurrentCandidate(
            String scheduleCode,
            ScheduleSnapshot.Algorithm algorithm,
            String parametersJson,
            long randomSeed) {

        if (currentResult == null) {
            throw new IllegalStateException("Aucun résultat d'optimisation à sauvegarder.");
        }
        boolean hasUnsavedEntities = (currentWeek.hospital().id() == 0);
        if (!hasUnsavedEntities) {
            for (Request r : currentWeek.requests()) {
                if (r.id() == 0) { hasUnsavedEntities = true; break; }
            }
        }
        if (!hasUnsavedEntities) {
            for (Doctor d : currentWeek.doctors()) {
                if (d.id() == 0) { hasUnsavedEntities = true; break; }
            }
        }
        if (!hasUnsavedEntities) {
            for (Room r : currentWeek.rooms()) {
                if (r.id() == 0) { hasUnsavedEntities = true; break; }
            }
        }
        if (hasUnsavedEntities) {
            saveCurrentWeekToRepository();
        }

        ScheduleSnapshot.RunMetadata meta = new ScheduleSnapshot.RunMetadata(
                scheduleCode, currentWeek.hospital().code(), currentWeek.startsOn(),
                algorithm, parametersJson, randomSeed);
        ScheduleSnapshot.StoredResult storedResult = scheduleRepository.saveResult(meta, currentResult, lockedRequestIds);
        refreshSavedSchedules();
        notifyStateChanged();
        return storedResult;
    }

    // [NOTE] Recharge un planning candidat sauvegardé et son historique pour l'afficher dans le calendrier et les graphiques.
    public void loadSavedSchedule(ScheduleSnapshot.Stored stored) {
        Objects.requireNonNull(stored);
        Optional<ScheduleSnapshot.StoredResult> loadedResult =
                scheduleRepository.loadResult(stored.snapshot().code(), currentProblem);
        if (loadedResult.isPresent()) {
            ScheduleSnapshot.StoredResult sr = loadedResult.get();
            lockedRequestIds.clear();
            lockedRequestIds.addAll(sr.lockedRequestIds());
            setCurrentResult(sr.result());
        } else {
            Schedule reconstructed = HospitalWeekMapper.fromScheduleSnapshot(stored, currentWeek, currentProblem);
            lockedRequestIds.clear();
            for (ScheduleSnapshot.Assignment a : stored.snapshot().assignments()) {
                if (a.locked()) lockedRequestIds.add(a.requestId());
            }
            FitnessBreakdown fit = stored.snapshot().finalFitness() != null
                    ? stored.snapshot().finalFitness()
                    : new FitnessBreakdown(0, 0.0);
            OptimizationStatus optStatus = (fit.hardViolations() == 0)
                    ? OptimizationStatus.FEASIBLE
                    : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
            setCurrentResult(new OptimizationResult(
                    reconstructed, fit, stored.snapshot().history(),
                    optStatus, StoppingPolicy.StopReason.COMPLETED,
                    0, 0L, Duration.ZERO, Duration.ZERO));
        }
    }

    // [NOTE] Met à jour la liste des versions candidates sauvegardées pour la semaine active.
    public void refreshSavedSchedules() {
        if (currentWeek == null) {
            savedSchedules.clear();
            return;
        }
        try {
            List<ScheduleSnapshot.Stored> versions = scheduleRepository.loadWeek(
                    currentWeek.hospital().code(), currentWeek.startsOn());
            savedSchedules.clear();
            savedSchedules.addAll(versions);
        } catch (RuntimeException ignored) {
            savedSchedules.clear();
        }
    }

    // ==================== GESTION DE LA SEMAINE & DONNÉES ====================

    // [NOTE] Charge les 6 demandes de démonstration synthétiques (DemoInstanceFactory).
    public void loadDemoDataset(LocalDate startsOn) {
        HospitalWeek demo = DemoInstanceFactory.createDemoWeek(startsOn);
        if (!postgresConnected) {
            demo = saveAndReloadInMemory(demo);
        }
        this.lastWitnessSchedule = null;
        this.lastDatasetMetadata = new HospitalWeekJsonCodec.DatasetMetadata(
                "DemoInstanceFactory", demo.requests().size(), null, "DEMO");
        applyWeek(demo);
        refreshSavedSchedules();
    }

    // [NOTE] Génère une nouvelle semaine reproductible (taille 0..150, graine, profil) et conserve le témoin uniquement pour contrôle.
    public void generateInstance(int size, long seed, InstanceGenerator.Profile profile) {
        if (size < 0) {
            throw new IllegalArgumentException("La taille de l'instance ne peut pas être négative.");
        }
        InstanceGenerator.Profile effectiveProfile = profile != null ? profile : InstanceGenerator.Profile.FAISABLE;
        InstanceGenerator gen = new InstanceGenerator(size, seed, effectiveProfile);
        HospitalWeek generated = gen.generateWeek(currentWeek);
        if (!postgresConnected) {
            generated = saveAndReloadInMemory(generated);
        }
        this.lastDatasetMetadata = new HospitalWeekJsonCodec.DatasetMetadata(
                "InstanceGenerator", generated.requests().size(), seed, effectiveProfile.name());
        applyWeek(generated);
        // Conserve le témoin (avec les IDs persistés de currentProblem) uniquement pour contrôle/test
        this.lastWitnessSchedule = gen.buildWitnessForProblem(this.currentProblem);
        refreshSavedSchedules();
        notifyStateChanged();
    }

    /**
     * Exporte la semaine courante au format JSON versionné (schemaVersion = 1) avec métadonnées de traçabilité.
     */
    // [NOTE] Écrit la semaine active et ses métadonnées dans un fichier JSON v1 sur disque.
    public void exportCurrentWeekToJson(Path targetFile) throws IOException {
        Objects.requireNonNull(targetFile);
        HospitalWeekJsonCodec.DatasetMetadata meta = new HospitalWeekJsonCodec.DatasetMetadata(
                lastDatasetMetadata.source(),
                currentWeek.requests().size(),
                lastDatasetMetadata.seed(),
                lastDatasetMetadata.profile());
        HospitalWeekJsonCodec.writeFile(targetFile, currentWeek, meta);
    }

    /**
     * Importe un jeu de données depuis un fichier JSON versionné (schemaVersion = 1).
     */
    // [NOTE] Charge une semaine depuis un fichier JSON v1 et rafraîchit tout l'état de l'application.
    public HospitalWeekJsonCodec.VersionedDataset importWeekFromJson(Path sourceFile) throws IOException {
        Objects.requireNonNull(sourceFile);
        HospitalWeekJsonCodec.VersionedDataset loaded = HospitalWeekJsonCodec.readFile(sourceFile);
        HospitalWeek week = loaded.week();
        if (!postgresConnected) {
            week = saveAndReloadInMemory(week);
        }
        this.lastWitnessSchedule = null;
        this.lastDatasetMetadata = new HospitalWeekJsonCodec.DatasetMetadata(
                loaded.metadata().source(),
                week.requests().size(),
                loaded.metadata().seed(),
                loaded.metadata().profile());
        applyWeek(week);
        refreshSavedSchedules();
        return new HospitalWeekJsonCodec.VersionedDataset(loaded.schemaVersion(), this.lastDatasetMetadata, week);
    }

    /**
     * Validation métier lisible (J2-YO / D03) : nom patient, spécialité connue, durée alignée 15 min,
     * fenêtre dans la semaine avec début < fin et assez longue pour contenir la consultation.
     */
    // [NOTE] Vérifie les règles métier d'une demande (nom, spécialité, durée multiple de 15 min, fenêtre valide) avant ajout/modif.
    public void validateRequestData(
            String patientName,
            String specialtyCode,
            int durationMinutes,
            Window availabilityWindow) {

        if (patientName == null || patientName.trim().length() < 2) {
            throw new IllegalArgumentException("Le nom du patient est obligatoire (au moins 2 caractères).");
        }
        boolean specialtyExists = false;
        if (specialtyCode != null) {
            for (Specialty s : currentWeek.specialties()) {
                if (s.code().equals(specialtyCode)) {
                    specialtyExists = true;
                    break;
                }
            }
        }
        if (!specialtyExists) {
            throw new IllegalArgumentException("Spécialité inconnue ou non sélectionnée : " + specialtyCode);
        }
        if (durationMinutes < 15 || durationMinutes > 1440 || durationMinutes % 15 != 0) {
            throw new IllegalArgumentException(
                    "Durée invalide (" + durationMinutes + " min) : doit être un multiple de 15 minutes entre 15 et 1440 min.");
        }
        if (availabilityWindow == null) {
            throw new IllegalArgumentException("Une fenêtre de disponibilité patient est obligatoire.");
        }
        if (availabilityWindow.startsAt().isBefore(currentWeek.start())
                || availabilityWindow.endsAt().isAfter(currentWeek.end())) {
            throw new IllegalArgumentException("La fenêtre de disponibilité doit se situer dans la semaine sélectionnée.");
        }
        LocalDateTime startLocal = LocalDateTime.ofInstant(availabilityWindow.startsAt(), currentWeek.hospital().timeZone());
        LocalDateTime endLocal = LocalDateTime.ofInstant(availabilityWindow.endsAt(), currentWeek.hospital().timeZone());
        if (startLocal.getMinute() % 15 != 0 || endLocal.getMinute() % 15 != 0
                || startLocal.getSecond() != 0 || endLocal.getSecond() != 0) {
            throw new IllegalArgumentException("Les bornes de la fenêtre doivent être alignées sur la grille de 15 minutes.");
        }
        long windowMinutes = Duration.between(availabilityWindow.startsAt(), availabilityWindow.endsAt()).toMinutes();
        if (windowMinutes < durationMinutes) {
            throw new IllegalArgumentException(
                    "Fenêtre trop courte (" + windowMinutes + " min) pour une consultation de " + durationMinutes + " min.");
        }
    }

    // [NOTE] Crée un nouveau patient et sa demande de consultation dans la semaine active après validation.
    public void addRequestWithPatient(
            String patientName,
            String patientEmail,
            String specialtyCode,
            String requiredRoomTypeCode,
            int durationMinutes,
            Urgency urgency,
            Window availabilityWindow,
            String requiredEquipmentCode) {

        validateRequestData(patientName, specialtyCode, durationMinutes, availabilityWindow);

        int nextIdx = currentWeek.requests().size() + 1;
        String uniqueSuffix = String.format("%03d-%d", nextIdx, System.currentTimeMillis() % 10000);
        String patCode = "PAT-" + uniqueSuffix;
        String reqCode = "REQ-" + uniqueSuffix;
        String email = (patientEmail == null || patientEmail.isBlank())
                ? "pat." + uniqueSuffix.toLowerCase() + "@chu.ma"
                : patientEmail.trim();

        List<Window> windows = List.of(availabilityWindow);
        Patient newPatient = new Patient(0, patCode, patientName.trim(), email, windows, List.of());

        List<EquipmentQuantity> reqEquip = (requiredEquipmentCode != null && !requiredEquipmentCode.isBlank())
                ? List.of(new EquipmentQuantity(requiredEquipmentCode, 1))
                : List.of();

        Request newRequest = new Request(
                0, reqCode, patCode, specialtyCode,
                (requiredRoomTypeCode == null || requiredRoomTypeCode.isBlank()) ? null : requiredRoomTypeCode,
                durationMinutes, urgency != null ? urgency : Urgency.ROUTINE,
                Instant.now().truncatedTo(ChronoUnit.MICROS),
                RequestStatus.OPEN,
                windows, reqEquip);

        List<Patient> updatedPatients = new ArrayList<>(currentWeek.patients());
        updatedPatients.add(newPatient);
        List<Request> updatedRequests = new ArrayList<>(currentWeek.requests());
        updatedRequests.add(newRequest);

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                updatedPatients, updatedRequests);

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    /**
     * Modifie une demande existante et son patient associé (J2-YO) tout en conservant
     * les identifiants/codes stables et la cohérence des clés étrangères V001.
     */
    // [NOTE] Modifie une demande existante et met à jour son patient sans casser les codes/IDs stables.
    public void updateRequestAndPatient(
            String requestCode,
            String patientName,
            String patientEmail,
            String specialtyCode,
            int durationMinutes,
            Urgency urgency,
            Window availabilityWindow,
            String requiredEquipmentCode) {

        Objects.requireNonNull(requestCode, "Le code de la demande à modifier est requis.");
        validateRequestData(patientName, specialtyCode, durationMinutes, availabilityWindow);

        Request existingReq = null;
        for (Request r : currentWeek.requests()) {
            if (r.code().equals(requestCode)) {
                existingReq = r;
                break;
            }
        }
        if (existingReq == null) {
            throw new IllegalArgumentException("Demande introuvable : " + requestCode);
        }

        List<Window> newWindows = List.of(availabilityWindow);
        List<EquipmentQuantity> newEquip = (requiredEquipmentCode != null && !requiredEquipmentCode.isBlank())
                ? List.of(new EquipmentQuantity(requiredEquipmentCode, 1))
                : List.of();

        // Met à jour le patient (ajoute/remplace la fenêtre tout en conservant les fenêtres des autres demandes)
        List<Patient> updatedPatients = new ArrayList<>();
        for (Patient p : currentWeek.patients()) {
            if (p.code().equals(existingReq.patientCode())) {
                Set<Window> mergedWindows = new LinkedHashSet<>();
                for (Request other : currentWeek.requests()) {
                    if (!other.code().equals(requestCode) && other.patientCode().equals(p.code())) {
                        mergedWindows.addAll(other.availability());
                    }
                }
                mergedWindows.add(availabilityWindow);
                String email = (patientEmail == null || patientEmail.isBlank()) ? p.email() : patientEmail.trim();
                updatedPatients.add(new Patient(p.id(), p.code(), patientName.trim(), email,
                        new ArrayList<>(mergedWindows), p.preferences()));
            } else {
                updatedPatients.add(p);
            }
        }

        List<Request> updatedRequests = new ArrayList<>();
        for (Request r : currentWeek.requests()) {
            if (r.code().equals(requestCode)) {
                updatedRequests.add(new Request(
                        r.id(), r.code(), r.patientCode(), specialtyCode, r.requiredRoomTypeCode(),
                        durationMinutes, urgency != null ? urgency : r.urgency(),
                        r.requestedAt(), r.status(), newWindows, newEquip));
            } else {
                updatedRequests.add(r);
            }
        }

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                updatedPatients, updatedRequests);

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Sauvegarde une semaine dans le repository mémoire et la recharge avec ses IDs générés.
    private HospitalWeek saveAndReloadInMemory(HospitalWeek week) {
        inMemoryHospitalRepo.saveWeek(week);
        Optional<HospitalWeek> reloaded = inMemoryHospitalRepo.loadWeek(week.hospital().code(), week.startsOn());
        if (reloaded.isPresent()) {
            return reloaded.get();
        }
        return week;
    }

    // [NOTE] Supprime une demande du repository actif et de la semaine en cours.
    public void removeRequest(Request request) {
        if (request == null) return;
        hospitalRepository.deleteRequest(currentWeek.hospital().code(), request.code());
        List<Request> updatedRequests = new ArrayList<>(currentWeek.requests());
        updatedRequests.removeIf(r -> r.code().equals(request.code()));

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                currentWeek.patients(), updatedRequests);
        applyWeek(updated);
    }

    // ==================== CRUD DÉPARTEMENTS, MÉDECINS, SALLES ====================

    // [NOTE] Crée ou met à jour un département dans la semaine active puis recharge les IDs.
    public void saveDepartment(String code, String name) {
        if (code == null || code.trim().isEmpty()) {
            throw new IllegalArgumentException("Le code du département est obligatoire.");
        }
        if (name == null || name.trim().length() < 2) {
            throw new IllegalArgumentException("Le nom du département est obligatoire (au moins 2 caractères).");
        }
        String cleanCode = code.trim().toUpperCase();
        String cleanName = name.trim();

        List<Department> updatedDepts = new ArrayList<>();
        boolean found = false;
        for (Department d : currentWeek.departments()) {
            if (d.code().equals(cleanCode)) {
                updatedDepts.add(new Department(d.id(), cleanCode, cleanName));
                found = true;
            } else {
                updatedDepts.add(d);
            }
        }
        if (!found) {
            updatedDepts.add(new Department(0, cleanCode, cleanName));
        }

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                updatedDepts, currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Supprime un département s'il n'est plus référencé par aucune spécialité, médecin ou salle.
    public void removeDepartment(String code) {
        if (code == null || code.isBlank()) return;
        for (Specialty s : currentWeek.specialties()) {
            if (code.equals(s.departmentCode())) {
                throw new IllegalArgumentException("Impossible de supprimer " + code + " : utilisé par la spécialité " + s.code() + ".");
            }
        }
        for (Doctor d : currentWeek.doctors()) {
            if (code.equals(d.departmentCode())) {
                throw new IllegalArgumentException("Impossible de supprimer " + code + " : utilisé par le médecin " + d.displayName() + ".");
            }
        }
        for (Room r : currentWeek.rooms()) {
            if (code.equals(r.departmentCode())) {
                throw new IllegalArgumentException("Impossible de supprimer " + code + " : utilisé par la salle " + r.name() + ".");
            }
        }
        List<Department> updatedDepts = new ArrayList<>(currentWeek.departments());
        updatedDepts.removeIf(d -> d.code().equals(code));

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                updatedDepts, currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Crée ou met à jour un médecin (spécialités, horaires Lun-Ven, pause déjeuner et jours d'absence).
    public void saveDoctor(
            String code,
            String displayName,
            String email,
            String departmentCode,
            List<String> specialtyCodes,
            int workStartHour,
            int workEndHour,
            Integer breakStartHour,
            Integer breakEndHour,
            List<Integer> daysOffIndices) {

        if (code == null || code.trim().isEmpty()) {
            throw new IllegalArgumentException("Le code du médecin est obligatoire (ex : DOC-05).");
        }
        if (displayName == null || displayName.trim().length() < 2) {
            throw new IllegalArgumentException("Le nom du médecin est obligatoire.");
        }
        if (departmentCode == null || departmentCode.isBlank()) {
            throw new IllegalArgumentException("Le département du médecin est obligatoire.");
        }
        if (specialtyCodes == null || specialtyCodes.isEmpty()) {
            throw new IllegalArgumentException("Sélectionnez au moins une spécialité pour ce médecin.");
        }
        if (workStartHour < 0 || workEndHour > 24 || workStartHour >= workEndHour) {
            throw new IllegalArgumentException("Horaires de travail invalides : l'heure de début doit précéder l'heure de fin.");
        }
        if (breakStartHour != null && breakEndHour != null
                && (breakStartHour >= breakEndHour || breakStartHour < workStartHour || breakEndHour > workEndHour)) {
            throw new IllegalArgumentException("La pause doit être comprise dans les horaires de travail.");
        }

        String cleanCode = code.trim().toUpperCase();
        String cleanName = displayName.trim();
        String cleanEmail = (email == null || email.isBlank())
                ? cleanCode.toLowerCase() + "@chu.ma"
                : email.trim();

        Set<Integer> offSet = new HashSet<>();
        if (daysOffIndices != null) {
            offSet.addAll(daysOffIndices);
        }

        LocalDate monday = currentWeek.startsOn();
        java.time.ZoneId zone = currentWeek.hospital().timeZone();
        List<Window> availability = new ArrayList<>();
        List<DoctorBreak> breaks = new ArrayList<>();
        List<Absence> absences = new ArrayList<>();

        for (int dayIdx = 0; dayIdx < 5; dayIdx++) {
            Window dayWin = DemoInstanceFactory.windowOf(monday, dayIdx, workStartHour, 0, workEndHour, 0, zone);
            if (offSet.contains(dayIdx)) {
                absences.add(new Absence(dayWin, "Jour de repos / Absence"));
            } else {
                availability.add(dayWin);
                if (breakStartHour != null && breakEndHour != null) {
                    Window breakWin = DemoInstanceFactory.windowOf(monday, dayIdx, breakStartHour, 0, breakEndHour, 0, zone);
                    breaks.add(new DoctorBreak(breakWin, "Pause"));
                }
            }
        }

        List<Doctor> updatedDoctors = new ArrayList<>();
        boolean found = false;
        for (Doctor d : currentWeek.doctors()) {
            if (d.code().equals(cleanCode)) {
                updatedDoctors.add(new Doctor(
                        d.id(), cleanCode, departmentCode, cleanName, cleanEmail,
                        new ArrayList<>(specialtyCodes), availability, absences, breaks));
                found = true;
            } else {
                updatedDoctors.add(d);
            }
        }
        if (!found) {
            updatedDoctors.add(new Doctor(
                    0, cleanCode, departmentCode, cleanName, cleanEmail,
                    new ArrayList<>(specialtyCodes), availability, absences, breaks));
        }

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                updatedDoctors, currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Supprime un médecin de la semaine active.
    public void removeDoctor(String code) {
        if (code == null || code.isBlank()) return;
        List<Doctor> updatedDoctors = new ArrayList<>(currentWeek.doctors());
        updatedDoctors.removeIf(d -> d.code().equals(code));

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                updatedDoctors, currentWeek.roomTypes(),
                currentWeek.equipment(), currentWeek.rooms(),
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Crée ou met à jour une salle (département, type de salle et liste d'équipements) dans la semaine active.
    public void saveRoom(
            String code,
            String name,
            String departmentCode,
            String roomTypeCode,
            List<EquipmentQuantity> equipmentList) {

        if (code == null || code.trim().isEmpty()) {
            throw new IllegalArgumentException("Le code de la salle est obligatoire (ex : ROOM-202).");
        }
        if (name == null || name.trim().length() < 2) {
            throw new IllegalArgumentException("Le nom de la salle est obligatoire.");
        }
        if (departmentCode == null || departmentCode.isBlank()) {
            throw new IllegalArgumentException("Le département de la salle est obligatoire.");
        }
        if (roomTypeCode == null || roomTypeCode.isBlank()) {
            throw new IllegalArgumentException("Le type de salle est obligatoire.");
        }

        String cleanCode = code.trim().toUpperCase();
        String cleanName = name.trim();
        List<EquipmentQuantity> safeEquip = (equipmentList != null) ? new ArrayList<>(equipmentList) : List.of();

        List<Room> updatedRooms = new ArrayList<>();
        boolean found = false;
        for (Room r : currentWeek.rooms()) {
            if (r.code().equals(cleanCode)) {
                updatedRooms.add(new Room(r.id(), cleanCode, departmentCode, roomTypeCode, cleanName, safeEquip));
                found = true;
            } else {
                updatedRooms.add(r);
            }
        }
        if (!found) {
            updatedRooms.add(new Room(0, cleanCode, departmentCode, roomTypeCode, cleanName, safeEquip));
        }

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), updatedRooms,
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Supprime une salle de la semaine active.
    public void removeRoom(String code) {
        if (code == null || code.isBlank()) return;
        List<Room> updatedRooms = new ArrayList<>(currentWeek.rooms());
        updatedRooms.removeIf(r -> r.code().equals(code));

        HospitalWeek updated = new HospitalWeek(
                currentWeek.hospital(), currentWeek.startsOn(),
                currentWeek.departments(), currentWeek.specialties(),
                currentWeek.doctors(), currentWeek.roomTypes(),
                currentWeek.equipment(), updatedRooms,
                currentWeek.patients(), currentWeek.requests());

        if (!postgresConnected) {
            updated = saveAndReloadInMemory(updated);
        }
        applyWeek(updated);
    }

    // [NOTE] Met à jour la semaine courante, recalcule l'OptimizationProblem Core, vide le planning précédent et notifie l'UI.
    private void applyWeek(HospitalWeek week) {
        this.currentWeek = week;
        this.currentProblem = HospitalWeekMapper.toOptimizationProblem(week);
        this.currentSchedule = new Schedule(List.of());
        this.currentFitness = null;
        this.currentResult = null;

        replaceAll(departments, week.departments());
        replaceAll(specialties, week.specialties());
        replaceAll(doctors, week.doctors());
        replaceAll(rooms, week.rooms());
        replaceAll(patients, week.patients());
        replaceAll(requests, week.requests());
        notifyStateChanged();
    }

    private static <T> void replaceAll(List<T> target, List<T> source) {
        target.clear();
        target.addAll(source);
    }

    // ==================== ACCESSEURS ====================

    public HospitalWeek getCurrentWeek() { return currentWeek; }
    public OptimizationProblem getCurrentProblem() { return currentProblem; }
    public Schedule getCurrentSchedule() { return currentSchedule; }
    public FitnessBreakdown getCurrentFitness() { return currentFitness; }
    public OptimizationResult getCurrentResult() { return currentResult; }
    public Set<Long> getLockedRequestIds() { return Collections.unmodifiableSet(lockedRequestIds); }
    public HospitalWeekJsonCodec.DatasetMetadata getLastDatasetMetadata() { return lastDatasetMetadata; }
    public Schedule getLastWitnessSchedule() { return lastWitnessSchedule; }

    // [NOTE] Enregistre le dernier OptimizationResult calculé par un moteur et notifie tous les écrans.
    public void setCurrentResult(OptimizationResult result) {
        this.currentResult = result;
        this.currentSchedule = (result != null) ? result.bestSchedule() : new Schedule(List.of());
        this.currentFitness = (result != null) ? result.bestFitness() : null;
        notifyStateChanged();
    }

    public List<Department> getDepartments() { return Collections.unmodifiableList(departments); }
    public List<Specialty> getSpecialties() { return Collections.unmodifiableList(specialties); }
    public List<Doctor> getDoctors() { return Collections.unmodifiableList(doctors); }
    public List<Room> getRooms() { return Collections.unmodifiableList(rooms); }
    public List<Patient> getPatients() { return Collections.unmodifiableList(patients); }
    public List<Request> getRequests() { return Collections.unmodifiableList(requests); }
    public List<ScheduleSnapshot.Stored> getSavedSchedules() { return Collections.unmodifiableList(savedSchedules); }
}
