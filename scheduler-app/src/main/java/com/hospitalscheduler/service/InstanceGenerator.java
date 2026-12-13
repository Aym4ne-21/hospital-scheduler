package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;

import java.time.*;
import java.util.*;

/**
 * J2-YO — Youness : InstanceGenerator (aligné sur HospitalWeek & scheduler-core).
 * Génère une semaine HospitalWeek complète et reproductible par graine (seed) de 0 à 150 demandes.
 * En mode FAISABLE, construit d'abord un planning témoin sans conflit puis en dérive les demandes.
 */
public final class InstanceGenerator {

    public enum Profile {
        FAISABLE("Feasible (a conflict-free timetable exists)"),
        EQUILIBRE("Balanced (realistic random data)"),
        STRESS("Stress (high demand)");

        private final String label;
        Profile(String label) { this.label = label; }
        public String getLabel() { return label; }
        @Override public String toString() { return label; }
    }

    private record WitnessSlot(int reqIndex, int docIdx, int roomIdx, LocalDateTime start, LocalDateTime end) {}

    private final int size;
    private final long seed;
    private final Profile profile;
    private Schedule witnessSchedule = new Schedule(List.of());
    private List<WitnessSlot> lastWitnessSlots = List.of();

    public InstanceGenerator(int size, long seed, Profile profile) {
        this.size = Math.max(0, size);
        this.seed = seed;
        this.profile = profile != null ? profile : Profile.FAISABLE;
    }

    // [NOTE] Retourne le planning témoin sans conflit construit en mode FAISABLE (sert uniquement de contrôle).
    public Schedule getWitnessSchedule() {
        return witnessSchedule;
    }

    /**
     * Reconstruit le planning témoin avec les identifiants persistés d'un OptimizationProblem rechargé.
     */
    // [NOTE] Reconstruit le planning témoin en reliant les créneaux aux vrais IDs persistés d'un OptimizationProblem.
    public Schedule buildWitnessForProblem(OptimizationProblem problem) {
        if (profile != Profile.FAISABLE || lastWitnessSlots.isEmpty() || problem == null) {
            return new Schedule(List.of());
        }
        List<Appointment> appts = new ArrayList<>();
        for (WitnessSlot ws : lastWitnessSlots) {
            if (ws.reqIndex() < problem.getRequests().size()
                    && ws.docIdx() < problem.getDoctors().size()
                    && ws.roomIdx() < problem.getRooms().size()) {
                appts.add(new Appointment(
                        problem.getRequests().get(ws.reqIndex()),
                        problem.getDoctors().get(ws.docIdx()),
                        problem.getRooms().get(ws.roomIdx()),
                        new TimeSlot(ws.start(), ws.end())));
            }
        }
        return new Schedule(appts);
    }

    // [NOTE] Génère une semaine de 'size' demandes de façon déterministe (Random(seed)) selon le profil FAISABLE/EQUILIBRE/STRESS.
    public HospitalWeek generateWeek(HospitalWeek baseWeek) {
        Objects.requireNonNull(baseWeek);
        LocalDate monday = baseWeek.startsOn();
        ZoneId zone = baseWeek.hospital().timeZone();
        List<Doctor> doctors = baseWeek.doctors();
        List<Room> rooms = baseWeek.rooms();

        if (size == 0 || doctors.isEmpty() || rooms.isEmpty()) {
            witnessSchedule = new Schedule(List.of());
            return new HospitalWeek(
                    baseWeek.hospital(), monday, baseWeek.departments(), baseWeek.specialties(),
                    doctors, baseWeek.roomTypes(), baseWeek.equipment(), rooms,
                    List.of(), List.of());
        }

        Random rng = new Random(seed);
        String[] sampleNames = {
                "Youssef Alaoui", "Amina Benali", "Omar Tazi", "Salma Chraibi",
                "Fatima Zahra Bennani", "Hassan Berrada", "Nadia Idrissi", "Karim Fassi",
                "Meryem Mansouri", "Mehdi Kabbaj", "Sara El Amrani", "Rachid Naciri"
        };
        int[] durations = {15, 30, 45, 60};
        Urgency[] urgencies = Urgency.values(); // URGENT, PRIORITY, ROUTINE

        // Construit la grille de 5 jours x (08:00-12:00 et 13:00-18:00) pour placer le témoin sans chevaucher les pauses
        List<Patient> generatedPatients = new ArrayList<>();
        List<Request> generatedRequests = new ArrayList<>();
        List<WitnessSlot> witnessSlots = new ArrayList<>();

        Instant baseRequestedAt = monday.minusDays(1).atTime(8, 0).atZone(zone).toInstant();

        // Suivi d'occupation par (docIdx, roomIdx) pour le mode FAISABLE
        int[] docCursorDay = new int[doctors.size()];
        int[] docCursorMin = new int[doctors.size()];
        Arrays.fill(docCursorMin, 8 * 60); // 08:00

        // Occupation globale des salles (pour éviter collision salle dans le témoin)
        Map<Integer, List<TimeSlot>> roomOccupied = new HashMap<>();
        for (int r = 0; r < rooms.size(); r++) roomOccupied.put(r, new ArrayList<>());

        // Absences / pauses par médecin converties en TimeSlot
        OptimizationProblem baseCore = HospitalWeekMapper.toOptimizationProblem(baseWeek);

        for (int i = 0; i < size; i++) {
            String patCode = String.format("GEN-PAT-%03d", i + 1);
            String reqCode = String.format("GEN-REQ-%03d", i + 1);
            String patName = sampleNames[rng.nextInt(sampleNames.length)] + " #" + (i + 1);
            String patEmail = "gen.pat." + (i + 1) + "@chu.ma";
            Urgency urgency = urgencies[rng.nextInt(urgencies.length)];
            int durMin = durations[rng.nextInt(durations.length)];

            int docIdx = (profile == Profile.FAISABLE) ? (i % doctors.size()) : rng.nextInt(doctors.size());
            Doctor doc = doctors.get(docIdx);
            com.hospitalscheduler.model.Doctor coreDoc = baseCore.getDoctors().get(docIdx);
            String specCode = doc.specialtyCodes().isEmpty() ? baseWeek.specialties().get(0).code() : doc.specialtyCodes().get(0);

            Window reqWindow;
            if (profile == Profile.FAISABLE) {
                // Cherche un créneau libre réel respectant coreDoc.isAvailable(slot) ET une salle libre
                TimeSlot chosenSlot = null;
                int chosenRoomIdx = 0;

                outer:
                for (int attempt = 0; attempt < 250; attempt++) {
                    int day = docCursorDay[docIdx];
                    int minOfDay = docCursorMin[docIdx];
                    if (minOfDay + durMin > 18 * 60) {
                        day = (day + 1) % 5;
                        minOfDay = 8 * 60;
                    }
                    LocalDateTime startLdt = LocalDateTime.of(monday.plusDays(day), LocalTime.of(minOfDay / 60, minOfDay % 60));
                    LocalDateTime endLdt = startLdt.plusMinutes(durMin);
                    TimeSlot candidate = new TimeSlot(startLdt, endLdt);

                    // Avance le curseur de 15 min
                    docCursorDay[docIdx] = day;
                    docCursorMin[docIdx] = minOfDay + 15;

                    if (!coreDoc.isAvailable(candidate)) {
                        continue;
                    }
                    for (int r = 0; r < rooms.size(); r++) {
                        int roomIdx = (i + r) % rooms.size();
                        boolean roomBusy = false;
                        for (TimeSlot occupied : roomOccupied.get(roomIdx)) {
                            if (occupied.overlaps(candidate)) {
                                roomBusy = true;
                                break;
                            }
                        }
                        if (!roomBusy) {
                            chosenSlot = candidate;
                            chosenRoomIdx = roomIdx;
                            roomOccupied.get(roomIdx).add(candidate);
                            docCursorMin[docIdx] = minOfDay + durMin; // Avance après le rdv
                            break outer;
                        }
                    }
                }

                if (chosenSlot != null) {
                    int dayOffset = (int) java.time.temporal.ChronoUnit.DAYS.between(monday, chosenSlot.getStart().toLocalDate());
                    reqWindow = DemoInstanceFactory.windowOf(monday, Math.max(0, Math.min(4, dayOffset)), 8, 0, 18, 0, zone);
                    witnessSlots.add(new WitnessSlot(i, docIdx, chosenRoomIdx, chosenSlot.getStart(), chosenSlot.getEnd()));
                } else {
                    int dayOffset = rng.nextInt(5);
                    reqWindow = DemoInstanceFactory.windowOf(monday, dayOffset, 8, 0, 18, 0, zone);
                }
            } else if (profile == Profile.STRESS) {
                // Profil stress : concentre beaucoup de demandes sur lundi et mardi matin
                int dayOffset = rng.nextInt(2);
                reqWindow = DemoInstanceFactory.windowOf(monday, dayOffset, 8, 0, 12, 0, zone);
            } else {
                // Profil équilibré : 1 ou 2 journées aléatoires de la semaine
                int dayOffset = rng.nextInt(5);
                reqWindow = DemoInstanceFactory.windowOf(monday, dayOffset, 8, 0, 18, 0, zone);
            }

            List<Window> patWindows = List.of(reqWindow);
            generatedPatients.add(new Patient(0, patCode, patName, patEmail, patWindows, List.of()));
            generatedRequests.add(new Request(
                    0, reqCode, patCode, specCode, null, durMin, urgency,
                    baseRequestedAt.plusSeconds(i * 10L), RequestStatus.OPEN,
                    patWindows, List.of()
            ));
        }

        HospitalWeek generatedWeek = new HospitalWeek(
                baseWeek.hospital(), monday, baseWeek.departments(), baseWeek.specialties(),
                doctors, baseWeek.roomTypes(), baseWeek.equipment(), rooms,
                generatedPatients, generatedRequests
        );

        // Reconstruit le planning témoin Core (pour contrôle J2-YO)
        this.lastWitnessSlots = List.copyOf(witnessSlots);
        if (profile == Profile.FAISABLE && !witnessSlots.isEmpty()) {
            OptimizationProblem coreProblem = HospitalWeekMapper.toOptimizationProblem(generatedWeek);
            this.witnessSchedule = buildWitnessForProblem(coreProblem);
        } else {
            this.witnessSchedule = new Schedule(List.of());
        }

        return generatedWeek;
    }
}
