package com.hospitalscheduler.service;

import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * J1-YO — Youness : DemoInstanceFactory (aligné sur HospitalWeek / PostgreSQL
 * V001).
 * Crée une semaine hospitalière complète et 100% valide pour PostgreSQL :
 * - Hôpital (code "CHU-DEMO", fuseau Africa/Casablanca, lundi startsOn)
 * - 4 départements, 4 spécialités, 2 types de salles, 5 équipements
 * - 4 médecins avec disponibilités (08:00-18:00), pauses déjeuner (12:00-13:00)
 * et 1 absence démo
 * - 3 salles équipées
 * - 6 patients avec fenêtres de disponibilité et préférences récurrentes
 * - 6 demandes de consultation (URGENT, PRIORITY, ROUTINE) respectant les FK
 * composites DB
 */
public final class DemoInstanceFactory {

        public static final String DEFAULT_HOSPITAL_CODE = "CHU-DEMO";
        public static final ZoneId DEFAULT_ZONE = ZoneId.of("Africa/Casablanca");

        private DemoInstanceFactory() {
        }

        // [NOTE] Retourne le lundi de référence par défaut (2026-11-23) utilisé pour
        // les tests et la démo.
        public static LocalDate defaultMonday() {
                return LocalDate.of(2026, 11, 23); // Lundi de référence conforme à database-setup.md
        }

        // [NOTE] Ramène n'importe quelle date au lundi de sa semaine (exigence DB
        // HospitalWeek.startsOn).
        public static LocalDate ensureMonday(LocalDate date) {
                if (date == null)
                        return defaultMonday();
                return date.getDayOfWeek() == DayOfWeek.MONDAY
                                ? date
                                : date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        }

        // [NOTE] Crée une fenêtre temporelle [début, fin) pour un jour donné
        // (0=Lundi..4=Vendredi) dans le fuseau de l'hôpital.
        public static Window windowOf(LocalDate monday, int dayOffset, int startHour, int startMin, int endHour,
                        int endMin, ZoneId zone) {
                LocalDate day = monday.plusDays(dayOffset);
                Instant s = LocalDateTime.of(day, LocalTime.of(startHour, startMin)).atZone(zone).toInstant();
                Instant e = LocalDateTime.of(day, LocalTime.of(endHour, endMin)).atZone(zone).toInstant();
                return new Window(s, e);
        }

        // [NOTE] Construit le jeu de démonstration complet (4 médecins, 3 salles, 6
        // patients, 6 demandes) compatible PostgreSQL et Core.
        public static HospitalWeek createDemoWeek(LocalDate startsOn) {
                LocalDate monday = ensureMonday(startsOn);
                ZoneId zone = DEFAULT_ZONE;

                Hospital hospital = new Hospital(0, DEFAULT_HOSPITAL_CODE, "CHU Ibn Sina — Démo", zone);

                List<Department> departments = List.of(
                                new Department(0, "DEP-CARDIO", "Pôle Cardiovasculaire"),
                                new Department(0, "DEP-PEDIA", "Pôle Pédiatrie"),
                                new Department(0, "DEP-NEURO", "Pôle Neurosciences"),
                                new Department(0, "DEP-GEN", "Pôle Médecine Générale"));

                List<Specialty> specialties = List.of(
                                new Specialty(0, "CARDIOLOGIE", "DEP-CARDIO", "Cardiologie"),
                                new Specialty(0, "PEDIATRIE", "DEP-PEDIA", "Pédiatrie"),
                                new Specialty(0, "NEUROLOGIE", "DEP-NEURO", "Neurologie"),
                                new Specialty(0, "MEDECINE_GENERALE", "DEP-GEN", "Médecine Générale"));

                List<RoomType> roomTypes = List.of(
                                new RoomType(0, "CONSULT", "Salle de consultation"),
                                new RoomType(0, "EXAM", "Salle d'examen spécialisé"));

                List<Equipment> equipment = List.of(
                                new Equipment(0, "ECG", "Électrocardiographe"),
                                new Equipment(0, "ECHO", "Échographe"),
                                new Equipment(0, "PESE_BEBE", "Pèse-bébé pédiatrique"),
                                new Equipment(0, "EEG", "Électroencéphalographe"),
                                new Equipment(0, "TENSIOMETRE", "Tensiomètre numérique"));

                // Horaires standard Lundi-Vendredi 08:00-18:00 et pause déjeuner 12:00-13:00
                List<Window> fullWeekWork = new ArrayList<>();
                List<DoctorBreak> lunchBreaks = new ArrayList<>();
                for (int d = 0; d < 5; d++) {
                        fullWeekWork.add(windowOf(monday, d, 8, 0, 18, 0, zone));
                        lunchBreaks.add(new DoctorBreak(windowOf(monday, d, 12, 0, 13, 0, zone), "Pause déjeuner"));
                }

                // Dr. Sarah Benali a une absence mercredi après-midi (14:00-18:00) pour
                // illustrer Doctor.unavailableSlots
                List<Absence> sarahAbsences = List.of(
                                new Absence(windowOf(monday, 2, 14, 0, 18, 0, zone), "Staff hospitalier / Congrès"));

                List<Doctor> doctors = List.of(
                                new Doctor(0, "DOC-01", "DEP-CARDIO", "Dr. Sarah Benali", "s.benali@chu.ma",
                                                List.of("CARDIOLOGIE"), fullWeekWork, sarahAbsences, lunchBreaks),
                                new Doctor(0, "DOC-02", "DEP-PEDIA", "Dr. Marc Dubois", "m.dubois@chu.ma",
                                                List.of("PEDIATRIE"), fullWeekWork, List.of(), lunchBreaks),
                                new Doctor(0, "DOC-03", "DEP-NEURO", "Dr. Leila Mansouri", "l.mansouri@chu.ma",
                                                List.of("NEUROLOGIE"), fullWeekWork, List.of(), lunchBreaks),
                                new Doctor(0, "DOC-04", "DEP-GEN", "Dr. Karim Tazi", "k.tazi@chu.ma",
                                                List.of("MEDECINE_GENERALE"), fullWeekWork, List.of(), lunchBreaks));

                List<Room> rooms = List.of(
                                new Room(0, "ROOM-101", "DEP-CARDIO", "EXAM", "Salle 101 - Cardio",
                                                List.of(new EquipmentQuantity("ECG", 1),
                                                                new EquipmentQuantity("ECHO", 1),
                                                                new EquipmentQuantity("TENSIOMETRE", 1))),
                                new Room(0, "ROOM-102", "DEP-PEDIA", "CONSULT", "Salle 102 - Pédiatrie",
                                                List.of(new EquipmentQuantity("PESE_BEBE", 1),
                                                                new EquipmentQuantity("TENSIOMETRE", 1))),
                                new Room(0, "ROOM-201", "DEP-NEURO", "EXAM", "Salle 201 - Neuro & Polyvalente",
                                                List.of(new EquipmentQuantity("EEG", 1),
                                                                new EquipmentQuantity("TENSIOMETRE", 1))));

                // Fenêtres patients (chaque demande référence une fenêtre appartenant à son
                // patient -> FK composite V001)
                Window monAll = windowOf(monday, 0, 8, 0, 18, 0, zone);
                Window tueAll = windowOf(monday, 1, 8, 0, 18, 0, zone);
                Window wedMorning = windowOf(monday, 2, 8, 0, 12, 0, zone);
                Window thuAll = windowOf(monday, 3, 8, 0, 18, 0, zone);
                Window friAll = windowOf(monday, 4, 8, 0, 18, 0, zone);

                List<Patient> patients = List.of(
                                new Patient(0, "PAT-001", "Amina El Idrissi", "amina.idrissi@mail.ma",
                                                List.of(monAll, tueAll), List.of()),
                                new Patient(0, "PAT-002", "Youssef Alaoui", "youssef.alaoui@mail.ma",
                                                List.of(monAll, wedMorning), List.of()),
                                new Patient(0, "PAT-003", "Fatima Zahra Bennani", "fz.bennani@mail.ma",
                                                List.of(monAll, tueAll), List.of()),
                                new Patient(0, "PAT-004", "Omar Kabbaj", "omar.kabbaj@mail.ma", List.of(tueAll, thuAll),
                                                List.of()),
                                new Patient(0, "PAT-005", "Salma Chraibi", "salma.chraibi@mail.ma",
                                                List.of(monAll, tueAll), List.of()),
                                new Patient(0, "PAT-006", "Hassan Berrada", "hassan.berrada@mail.ma",
                                                List.of(thuAll, friAll), List.of()));

                Instant requestedAt = monday.minusDays(2).atTime(9, 0).atZone(zone).toInstant();

                // requiredRoomTypeCode=null pour compatibilité directe avec
                // CoreModelMapper.toProblem()
                List<Request> requests = List.of(
                                new Request(0, "REQ-001", "PAT-001", "CARDIOLOGIE", null, 30,
                                                Urgency.URGENT, requestedAt, RequestStatus.OPEN,
                                                List.of(monAll, tueAll), List.of(new EquipmentQuantity("ECG", 1))),
                                new Request(0, "REQ-002", "PAT-002", "PEDIATRIE", null, 30,
                                                Urgency.ROUTINE, requestedAt.plusSeconds(60), RequestStatus.OPEN,
                                                List.of(monAll, wedMorning),
                                                List.of(new EquipmentQuantity("PESE_BEBE", 1))),
                                new Request(0, "REQ-003", "PAT-003", "NEUROLOGIE", null, 60,
                                                Urgency.URGENT, requestedAt.plusSeconds(120), RequestStatus.OPEN,
                                                List.of(monAll, tueAll), List.of(new EquipmentQuantity("EEG", 1))),
                                new Request(0, "REQ-004", "PAT-004", "CARDIOLOGIE", null, 45,
                                                Urgency.PRIORITY, requestedAt.plusSeconds(180), RequestStatus.OPEN,
                                                List.of(tueAll, thuAll), List.of(new EquipmentQuantity("ECHO", 1))),
                                new Request(0, "REQ-005", "PAT-005", "PEDIATRIE", null, 30,
                                                Urgency.PRIORITY, requestedAt.plusSeconds(240), RequestStatus.OPEN,
                                                List.of(monAll, tueAll), List.of()),
                                new Request(0, "REQ-006", "PAT-006", "MEDECINE_GENERALE", null, 15,
                                                Urgency.ROUTINE, requestedAt.plusSeconds(300), RequestStatus.OPEN,
                                                List.of(thuAll, friAll),
                                                List.of(new EquipmentQuantity("TENSIOMETRE", 1))));

                return new HospitalWeek(
                                hospital, monday, departments, specialties, doctors,
                                roomTypes, equipment, rooms, patients, requests);
        }
}
