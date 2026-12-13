package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalRepository;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;

import java.time.LocalDate;
import java.util.*;

/**
 * Implémentation en mémoire de HospitalRepository (contrat d'Ilyass).
 * Utilise uniquement des HashMap, ArrayList et boucles for classiques.
 */
public final class InMemoryHospitalRepository implements HospitalRepository {

    private final Map<String, HospitalWeek> storage = new HashMap<>();
    private final Map<String, Long> codeToId = new HashMap<>();
    private final CoreModelMapper mapper = new CoreModelMapper();
    private long nextId = 1;

    // [NOTE] Construit la clé interne "CODE_HOPITAL::LUNDI" pour retrouver une semaine en mémoire.
    private String key(String hospitalCode, LocalDate startsOn) {
        return hospitalCode + "::" + startsOn;
    }

    // [NOTE] Simule l'auto-incrément PostgreSQL : attribue un ID positif stable à chaque entité id=0.
    private long assignId(String prefix, String code, long currentId) {
        String mapKey = prefix + ":" + code;
        if (currentId > 0) {
            nextId = Math.max(nextId, currentId + 1);
            codeToId.put(mapKey, currentId);
            return currentId;
        }
        if (codeToId.containsKey(mapKey)) {
            return codeToId.get(mapKey);
        }
        long generated = nextId;
        nextId++;
        codeToId.put(mapKey, generated);
        return generated;
    }

    // [NOTE] Charge la semaine en mémoire et la convertit directement en OptimizationProblem Core.
    @Override
    public synchronized Optional<OptimizationProblem> loadProblem(String hospitalCode, LocalDate startsOn) {
        Optional<HospitalWeek> weekOpt = loadWeek(hospitalCode, startsOn);
        if (weekOpt.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(mapper.toProblem(weekOpt.get()));
    }

    // [NOTE] Retourne la semaine sauvegardée en mémoire pour un hôpital et un lundi donné.
    @Override
    public synchronized Optional<HospitalWeek> loadWeek(String hospitalCode, LocalDate startsOn) {
        Objects.requireNonNull(hospitalCode);
        HospitalWeek.requireMonday(startsOn);
        HospitalWeek found = storage.get(key(hospitalCode, startsOn));
        return Optional.ofNullable(found);
    }

    // [NOTE] Sauvegarde une semaine en mémoire en attribuant des IDs positifs à toutes ses entités.
    @Override
    public synchronized void saveWeek(HospitalWeek week) {
        Objects.requireNonNull(week);
        Hospital h = week.hospital();
        Hospital savedHospital = new Hospital(assignId("H", h.code(), h.id()), h.code(), h.name(), h.timeZone());

        List<Department> depts = new ArrayList<>();
        for (Department d : week.departments()) {
            depts.add(new Department(assignId("DEP", d.code(), d.id()), d.code(), d.name()));
        }

        List<Specialty> specs = new ArrayList<>();
        for (Specialty s : week.specialties()) {
            specs.add(new Specialty(assignId("SP", s.code(), s.id()), s.code(), s.departmentCode(), s.name()));
        }

        List<RoomType> roomTypes = new ArrayList<>();
        for (RoomType rt : week.roomTypes()) {
            roomTypes.add(new RoomType(assignId("RT", rt.code(), rt.id()), rt.code(), rt.name()));
        }

        List<Equipment> equip = new ArrayList<>();
        for (Equipment e : week.equipment()) {
            equip.add(new Equipment(assignId("EQ", e.code(), e.id()), e.code(), e.name()));
        }

        List<Doctor> doctors = new ArrayList<>();
        for (Doctor d : week.doctors()) {
            doctors.add(new Doctor(assignId("DOC", d.code(), d.id()), d.code(), d.departmentCode(),
                    d.displayName(), d.email(), d.specialtyCodes(), d.availability(), d.absences(), d.breaks()));
        }

        List<Room> rooms = new ArrayList<>();
        for (Room r : week.rooms()) {
            rooms.add(new Room(assignId("RM", r.code(), r.id()), r.code(), r.departmentCode(),
                    r.roomTypeCode(), r.name(), r.equipment()));
        }

        List<Patient> patients = new ArrayList<>();
        for (Patient p : week.patients()) {
            patients.add(new Patient(assignId("PAT", p.code(), p.id()), p.code(), p.displayName(),
                    p.email(), p.availability(), p.preferences()));
        }

        List<Request> requests = new ArrayList<>();
        for (Request r : week.requests()) {
            requests.add(new Request(assignId("REQ", r.code(), r.id()), r.code(), r.patientCode(),
                    r.specialtyCode(), r.requiredRoomTypeCode(), r.durationMinutes(), r.urgency(),
                    r.requestedAt(), r.status(), r.availability(), r.equipment()));
        }

        HospitalWeek persisted = new HospitalWeek(
                savedHospital, week.startsOn(), depts, specs, doctors, roomTypes, equip, rooms, patients, requests);
        storage.put(key(savedHospital.code(), persisted.startsOn()), persisted);
    }

    @Override
    public synchronized boolean deleteHospital(String hospitalCode) {
        boolean removed = false;
        Iterator<Map.Entry<String, HospitalWeek>> it = storage.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, HospitalWeek> entry = it.next();
            if (entry.getValue().hospital().code().equals(hospitalCode)) {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    @Override
    public synchronized boolean deleteDepartment(String hospitalCode, String departmentCode) {
        boolean changed = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            if (!w.hospital().code().equals(hospitalCode)) continue;

            List<Department> kept = new ArrayList<>();
            for (Department d : w.departments()) {
                if (!d.code().equals(departmentCode)) kept.add(d);
            }
            if (kept.size() != w.departments().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), kept, w.specialties(), w.doctors(),
                        w.roomTypes(), w.equipment(), w.rooms(), w.patients(), w.requests()));
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public synchronized boolean deleteSpecialty(String hospitalCode, String specialtyCode) {
        boolean changed = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            if (!w.hospital().code().equals(hospitalCode)) continue;

            List<Specialty> kept = new ArrayList<>();
            for (Specialty s : w.specialties()) {
                if (!s.code().equals(specialtyCode)) kept.add(s);
            }
            if (kept.size() != w.specialties().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), kept, w.doctors(),
                        w.roomTypes(), w.equipment(), w.rooms(), w.patients(), w.requests()));
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public synchronized boolean deleteDoctor(String hospitalCode, String doctorCode) {
        boolean changed = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            if (!w.hospital().code().equals(hospitalCode)) continue;

            List<Doctor> kept = new ArrayList<>();
            for (Doctor d : w.doctors()) {
                if (!d.code().equals(doctorCode)) kept.add(d);
            }
            if (kept.size() != w.doctors().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), w.specialties(), kept,
                        w.roomTypes(), w.equipment(), w.rooms(), w.patients(), w.requests()));
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public synchronized boolean deleteRoom(String hospitalCode, String roomCode) {
        boolean changed = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            if (!w.hospital().code().equals(hospitalCode)) continue;

            List<Room> kept = new ArrayList<>();
            for (Room r : w.rooms()) {
                if (!r.code().equals(roomCode)) kept.add(r);
            }
            if (kept.size() != w.rooms().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), w.specialties(), w.doctors(),
                        w.roomTypes(), w.equipment(), kept, w.patients(), w.requests()));
                changed = true;
            }
        }
        return changed;
    }

    // [NOTE] Supprime une demande précise en mémoire (implémentation du contrat HospitalRepository d'Ilyass).
    @Override
    public synchronized boolean deleteRequest(String hospitalCode, String requestCode) {
        boolean changed = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            if (!w.hospital().code().equals(hospitalCode)) continue;

            List<Request> kept = new ArrayList<>();
            for (Request r : w.requests()) {
                if (!r.code().equals(requestCode)) kept.add(r);
            }
            if (kept.size() != w.requests().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), w.specialties(), w.doctors(),
                        w.roomTypes(), w.equipment(), w.rooms(), w.patients(), kept));
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public synchronized boolean deletePatient(String patientCode) {
        boolean deleted = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            List<Patient> kept = new ArrayList<>();
            for (Patient p : w.patients()) {
                if (!p.code().equals(patientCode)) kept.add(p);
            }
            if (kept.size() != w.patients().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(),
                        w.specialties(), w.doctors(), w.roomTypes(), w.equipment(), w.rooms(), kept, w.requests()));
                deleted = true;
            }
        }
        return deleted;
    }

    @Override
    public synchronized boolean deleteRoomType(String roomTypeCode) {
        boolean deleted = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            List<RoomType> kept = new ArrayList<>();
            for (RoomType rt : w.roomTypes()) {
                if (!rt.code().equals(roomTypeCode)) kept.add(rt);
            }
            if (kept.size() != w.roomTypes().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(),
                        w.specialties(), w.doctors(), kept, w.equipment(), w.rooms(), w.patients(), w.requests()));
                deleted = true;
            }
        }
        return deleted;
    }

    @Override
    public synchronized boolean deleteEquipment(String equipmentCode) {
        boolean deleted = false;
        for (String k : new ArrayList<>(storage.keySet())) {
            HospitalWeek w = storage.get(k);
            List<Equipment> kept = new ArrayList<>();
            for (Equipment eq : w.equipment()) {
                if (!eq.code().equals(equipmentCode)) kept.add(eq);
            }
            if (kept.size() != w.equipment().size()) {
                storage.put(k, new HospitalWeek(w.hospital(), w.startsOn(), w.departments(),
                        w.specialties(), w.doctors(), w.roomTypes(), kept, w.rooms(), w.patients(), w.requests()));
                deleted = true;
            }
        }
        return deleted;
    }
}
