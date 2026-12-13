package com.hospitalscheduler.service;

import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

/**
 * J1-YO / J2-YO — Format JSON versionné (schemaVersion = 1) pour exporter et importer
 * un jeu de données HospitalWeek complet (sans dépendance externe, 100 % Java standard).
 */
public final class HospitalWeekJsonCodec {

    public static final int SCHEMA_VERSION = 1;

    public record DatasetMetadata(String source, int requestCount, Long seed, String profile) {
        public DatasetMetadata {
            source = (source == null || source.isBlank()) ? "manual" : source;
            profile = (profile == null || profile.isBlank()) ? "CUSTOM" : profile;
        }
    }

    public record VersionedDataset(int schemaVersion, DatasetMetadata metadata, HospitalWeek week) {
        public VersionedDataset {
            if (schemaVersion != SCHEMA_VERSION) {
                throw new IllegalArgumentException(
                        "Version de schéma JSON non supportée : " + schemaVersion + " (attendu : " + SCHEMA_VERSION + ")");
            }
            Objects.requireNonNull(metadata);
            Objects.requireNonNull(week);
        }
    }

    private HospitalWeekJsonCodec() {}

    // [NOTE] Convertit une semaine HospitalWeek et ses métadonnées en chaîne JSON versionnée (schemaVersion = 1).
    public static Map<String, Object> parseObjectJson(String json) {
        Object value = new JsonParser(json).parseValue();
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException("JSON object required");
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        map.forEach((key, entry) -> result.put((String) key, entry));
        return result;
    }

    public static String quoteJson(String value) { return q(value); }

    public static String toJson(HospitalWeek week, DatasetMetadata metadata) {
        Objects.requireNonNull(week);
        DatasetMetadata meta = metadata != null
                ? metadata
                : new DatasetMetadata("hospital-scheduler", week.requests().size(), null, "CUSTOM");

        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n");
        sb.append("  \"metadata\": {\n");
        sb.append("    \"source\": ").append(q(meta.source())).append(",\n");
        sb.append("    \"requestCount\": ").append(week.requests().size()).append(",\n");
        sb.append("    \"seed\": ").append(meta.seed() == null ? "null" : meta.seed()).append(",\n");
        sb.append("    \"profile\": ").append(q(meta.profile())).append("\n");
        sb.append("  },\n");

        Hospital h = week.hospital();
        sb.append("  \"hospital\": {")
                .append("\"id\": ").append(h.id())
                .append(", \"code\": ").append(q(h.code()))
                .append(", \"name\": ").append(q(h.name()))
                .append(", \"timeZone\": ").append(q(h.timeZone().getId()))
                .append("},\n");
        sb.append("  \"startsOn\": ").append(q(week.startsOn().toString())).append(",\n");

        // Departments
        sb.append("  \"departments\": [\n");
        for (int i = 0; i < week.departments().size(); i++) {
            Department d = week.departments().get(i);
            sb.append("    {\"id\": ").append(d.id())
                    .append(", \"code\": ").append(q(d.code()))
                    .append(", \"name\": ").append(q(d.name())).append("}")
                    .append(comma(i, week.departments().size())).append("\n");
        }
        sb.append("  ],\n");

        // Specialties
        sb.append("  \"specialties\": [\n");
        for (int i = 0; i < week.specialties().size(); i++) {
            Specialty s = week.specialties().get(i);
            sb.append("    {\"id\": ").append(s.id())
                    .append(", \"code\": ").append(q(s.code()))
                    .append(", \"departmentCode\": ").append(q(s.departmentCode()))
                    .append(", \"name\": ").append(q(s.name())).append("}")
                    .append(comma(i, week.specialties().size())).append("\n");
        }
        sb.append("  ],\n");

        // RoomTypes
        sb.append("  \"roomTypes\": [\n");
        for (int i = 0; i < week.roomTypes().size(); i++) {
            RoomType rt = week.roomTypes().get(i);
            sb.append("    {\"id\": ").append(rt.id())
                    .append(", \"code\": ").append(q(rt.code()))
                    .append(", \"name\": ").append(q(rt.name())).append("}")
                    .append(comma(i, week.roomTypes().size())).append("\n");
        }
        sb.append("  ],\n");

        // Equipment catalog
        sb.append("  \"equipment\": [\n");
        for (int i = 0; i < week.equipment().size(); i++) {
            Equipment eq = week.equipment().get(i);
            sb.append("    {\"id\": ").append(eq.id())
                    .append(", \"code\": ").append(q(eq.code()))
                    .append(", \"name\": ").append(q(eq.name())).append("}")
                    .append(comma(i, week.equipment().size())).append("\n");
        }
        sb.append("  ],\n");

        // Doctors
        sb.append("  \"doctors\": [\n");
        for (int i = 0; i < week.doctors().size(); i++) {
            Doctor d = week.doctors().get(i);
            sb.append("    {\"id\": ").append(d.id())
                    .append(", \"code\": ").append(q(d.code()))
                    .append(", \"departmentCode\": ").append(q(d.departmentCode()))
                    .append(", \"displayName\": ").append(q(d.displayName()))
                    .append(", \"email\": ").append(q(d.email()))
                    .append(", \"specialtyCodes\": ").append(stringArray(d.specialtyCodes()))
                    .append(", \"availability\": ").append(windowsArray(d.availability()))
                    .append(", \"absences\": ").append(absencesArray(d.absences()))
                    .append(", \"breaks\": ").append(breaksArray(d.breaks()))
                    .append("}").append(comma(i, week.doctors().size())).append("\n");
        }
        sb.append("  ],\n");

        // Rooms
        sb.append("  \"rooms\": [\n");
        for (int i = 0; i < week.rooms().size(); i++) {
            Room r = week.rooms().get(i);
            sb.append("    {\"id\": ").append(r.id())
                    .append(", \"code\": ").append(q(r.code()))
                    .append(", \"departmentCode\": ").append(q(r.departmentCode()))
                    .append(", \"roomTypeCode\": ").append(q(r.roomTypeCode()))
                    .append(", \"name\": ").append(q(r.name()))
                    .append(", \"equipment\": ").append(equipQtyArray(r.equipment()))
                    .append("}").append(comma(i, week.rooms().size())).append("\n");
        }
        sb.append("  ],\n");

        // Patients
        sb.append("  \"patients\": [\n");
        for (int i = 0; i < week.patients().size(); i++) {
            Patient p = week.patients().get(i);
            sb.append("    {\"id\": ").append(p.id())
                    .append(", \"code\": ").append(q(p.code()))
                    .append(", \"displayName\": ").append(q(p.displayName()))
                    .append(", \"email\": ").append(q(p.email()))
                    .append(", \"availability\": ").append(windowsArray(p.availability()))
                    .append(", \"preferences\": ").append(preferencesArray(p.preferences()))
                    .append("}").append(comma(i, week.patients().size())).append("\n");
        }
        sb.append("  ],\n");

        // Requests
        sb.append("  \"requests\": [\n");
        for (int i = 0; i < week.requests().size(); i++) {
            Request r = week.requests().get(i);
            sb.append("    {\"id\": ").append(r.id())
                    .append(", \"code\": ").append(q(r.code()))
                    .append(", \"patientCode\": ").append(q(r.patientCode()))
                    .append(", \"specialtyCode\": ").append(q(r.specialtyCode()))
                    .append(", \"requiredRoomTypeCode\": ").append(q(r.requiredRoomTypeCode()))
                    .append(", \"durationMinutes\": ").append(r.durationMinutes())
                    .append(", \"urgency\": ").append(q(r.urgency().name()))
                    .append(", \"requestedAt\": ").append(q(r.requestedAt().toString()))
                    .append(", \"status\": ").append(q(r.status().name()))
                    .append(", \"availability\": ").append(windowsArray(r.availability()))
                    .append(", \"equipment\": ").append(equipQtyArray(r.equipment()))
                    .append("}").append(comma(i, week.requests().size())).append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    // [NOTE] Écrit le JSON versionné d'une semaine dans un fichier sur disque (UTF-8).
    public static void writeFile(Path path, HospitalWeek week, DatasetMetadata metadata) throws IOException {
        Objects.requireNonNull(path);
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(path, toJson(week, metadata), StandardCharsets.UTF_8);
    }

    // [NOTE] Lit un fichier JSON depuis le disque et reconstruit le dataset versionné.
    public static VersionedDataset readFile(Path path) throws IOException {
        Objects.requireNonNull(path);
        return fromJson(Files.readString(path, StandardCharsets.UTF_8));
    }

    // [NOTE] Analyse une chaîne JSON, vérifie schemaVersion = 1 et reconstruit l'objet HospitalWeek complet.
    @SuppressWarnings("unchecked")
    public static VersionedDataset fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Contenu JSON vide.");
        }
        Object parsed = new JsonParser(json).parseValue();
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("La racine JSON doit être un objet.");
        }
        Map<String, Object> root = (Map<String, Object>) parsed;

        int version = requireInt(root, "schemaVersion");
        if (version != SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Version de schéma JSON non supportée : " + version + " (attendu : " + SCHEMA_VERSION + ")");
        }

        Map<String, Object> metaMap = optMap(root, "metadata");
        String metaSource = (metaMap != null) ? optString(metaMap, "source") : "imported";
        int metaRequestCount = 0;
        Long metaSeed = null;
        String metaProfile = "IMPORTED";
        if (metaMap != null) {
            if (metaMap.get("requestCount") instanceof Number) {
                metaRequestCount = ((Number) metaMap.get("requestCount")).intValue();
            }
            if (metaMap.get("seed") instanceof Number) {
                metaSeed = ((Number) metaMap.get("seed")).longValue();
            }
            metaProfile = optString(metaMap, "profile");
        }
        DatasetMetadata metadata = new DatasetMetadata(metaSource, metaRequestCount, metaSeed, metaProfile);

        Map<String, Object> hMap = requireMap(root, "hospital");
        Hospital hospital = new Hospital(
                requireLong(hMap, "id"),
                requireString(hMap, "code"),
                requireString(hMap, "name"),
                ZoneId.of(requireString(hMap, "timeZone")));
        LocalDate startsOn = LocalDate.parse(requireString(root, "startsOn"));

        List<Department> departments = new ArrayList<>();
        for (Object o : requireList(root, "departments")) {
            Map<String, Object> m = asMap(o);
            departments.add(new Department(
                    requireLong(m, "id"), requireString(m, "code"), requireString(m, "name")));
        }

        List<Specialty> specialties = new ArrayList<>();
        for (Object o : requireList(root, "specialties")) {
            Map<String, Object> m = asMap(o);
            specialties.add(new Specialty(
                    requireLong(m, "id"), requireString(m, "code"),
                    requireString(m, "departmentCode"), requireString(m, "name")));
        }

        List<RoomType> roomTypes = new ArrayList<>();
        for (Object o : requireList(root, "roomTypes")) {
            Map<String, Object> m = asMap(o);
            roomTypes.add(new RoomType(
                    requireLong(m, "id"), requireString(m, "code"), requireString(m, "name")));
        }

        List<Equipment> equipment = new ArrayList<>();
        for (Object o : requireList(root, "equipment")) {
            Map<String, Object> m = asMap(o);
            equipment.add(new Equipment(
                    requireLong(m, "id"), requireString(m, "code"), requireString(m, "name")));
        }

        List<Doctor> doctors = new ArrayList<>();
        for (Object o : requireList(root, "doctors")) {
            Map<String, Object> m = asMap(o);
            doctors.add(new Doctor(
                    requireLong(m, "id"),
                    requireString(m, "code"),
                    requireString(m, "departmentCode"),
                    requireString(m, "displayName"),
                    optString(m, "email"),
                    parseStrings(requireList(m, "specialtyCodes")),
                    parseWindows(requireList(m, "availability")),
                    parseAbsences(requireList(m, "absences")),
                    parseBreaks(requireList(m, "breaks"))));
        }

        List<Room> rooms = new ArrayList<>();
        for (Object o : requireList(root, "rooms")) {
            Map<String, Object> m = asMap(o);
            rooms.add(new Room(
                    requireLong(m, "id"),
                    requireString(m, "code"),
                    requireString(m, "departmentCode"),
                    requireString(m, "roomTypeCode"),
                    requireString(m, "name"),
                    parseEquipQty(requireList(m, "equipment"))));
        }

        List<Patient> patients = new ArrayList<>();
        for (Object o : requireList(root, "patients")) {
            Map<String, Object> m = asMap(o);
            patients.add(new Patient(
                    requireLong(m, "id"),
                    requireString(m, "code"),
                    requireString(m, "displayName"),
                    optString(m, "email"),
                    parseWindows(requireList(m, "availability")),
                    parsePreferences(requireList(m, "preferences"))));
        }

        List<Request> requests = new ArrayList<>();
        for (Object o : requireList(root, "requests")) {
            Map<String, Object> m = asMap(o);
            requests.add(new Request(
                    requireLong(m, "id"),
                    requireString(m, "code"),
                    requireString(m, "patientCode"),
                    requireString(m, "specialtyCode"),
                    optString(m, "requiredRoomTypeCode"),
                    requireInt(m, "durationMinutes"),
                    Urgency.valueOf(requireString(m, "urgency")),
                    Instant.parse(requireString(m, "requestedAt")),
                    RequestStatus.valueOf(requireString(m, "status")),
                    parseWindows(requireList(m, "availability")),
                    parseEquipQty(requireList(m, "equipment"))));
        }

        HospitalWeek week = new HospitalWeek(
                hospital, startsOn, departments, specialties, doctors,
                roomTypes, equipment, rooms, patients, requests);
        return new VersionedDataset(version, metadata, week);
    }

    // ==================== HELPERS DE SÉRIALISATION ====================

    private static String comma(int i, int size) { return i + 1 < size ? "," : ""; }

    private static String q(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:   sb.append(c);      break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String stringArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(q(items.get(i)));
        }
        return sb.append("]").toString();
    }

    private static String windowsArray(List<Window> windows) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < windows.size(); i++) {
            if (i > 0) sb.append(", ");
            Window w = windows.get(i);
            sb.append("{\"startsAt\": ").append(q(w.startsAt().toString()))
                    .append(", \"endsAt\": ").append(q(w.endsAt().toString())).append("}");
        }
        return sb.append("]").toString();
    }

    private static String absencesArray(List<Absence> absences) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < absences.size(); i++) {
            if (i > 0) sb.append(", ");
            Absence a = absences.get(i);
            sb.append("{\"startsAt\": ").append(q(a.window().startsAt().toString()))
                    .append(", \"endsAt\": ").append(q(a.window().endsAt().toString()))
                    .append(", \"reason\": ").append(q(a.reason())).append("}");
        }
        return sb.append("]").toString();
    }

    private static String breaksArray(List<DoctorBreak> breaks) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < breaks.size(); i++) {
            if (i > 0) sb.append(", ");
            DoctorBreak b = breaks.get(i);
            sb.append("{\"startsAt\": ").append(q(b.window().startsAt().toString()))
                    .append(", \"endsAt\": ").append(q(b.window().endsAt().toString()))
                    .append(", \"label\": ").append(q(b.label())).append("}");
        }
        return sb.append("]").toString();
    }

    private static String equipQtyArray(List<EquipmentQuantity> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            EquipmentQuantity e = list.get(i);
            sb.append("{\"equipmentCode\": ").append(q(e.equipmentCode()))
                    .append(", \"quantity\": ").append(e.quantity()).append("}");
        }
        return sb.append("]").toString();
    }

    private static String preferencesArray(List<Preference> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            Preference p = list.get(i);
            sb.append("{\"weekday\": ").append(q(p.weekday().name()))
                    .append(", \"startsAt\": ").append(q(p.startsAt().toString()))
                    .append(", \"endsAt\": ").append(q(p.endsAt().toString()))
                    .append(", \"weight\": ").append(p.weight()).append("}");
        }
        return sb.append("]").toString();
    }

    // ==================== HELPERS DE DÉSÉRIALISATION ====================

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map)) {
            throw new IllegalArgumentException("Objet JSON attendu.");
        }
        return (Map<String, Object>) o;
    }

    private static Map<String, Object> requireMap(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) throw new IllegalArgumentException("Champ JSON obligatoire manquant : " + key);
        return asMap(v);
    }

    private static Map<String, Object> optMap(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : asMap(v);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> requireList(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof List)) {
            throw new IllegalArgumentException("Tableau JSON attendu pour : " + key);
        }
        return (List<Object>) v;
    }

    private static String requireString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof String)) {
            throw new IllegalArgumentException("Chaîne JSON obligatoire manquante : " + key);
        }
        return (String) v;
    }

    private static String optString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof String) {
            return (String) v;
        }
        return null;
    }

    private static long requireLong(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof Number)) {
            throw new IllegalArgumentException("Entier JSON obligatoire manquant : " + key);
        }
        return ((Number) v).longValue();
    }

    private static int requireInt(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof Number)) {
            throw new IllegalArgumentException("Entier JSON obligatoire manquant : " + key);
        }
        return ((Number) v).intValue();
    }

    private static List<String> parseStrings(List<Object> list) {
        List<String> result = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof String)) {
                throw new IllegalArgumentException("Chaîne attendue dans tableau.");
            }
            result.add((String) o);
        }
        return result;
    }

    private static List<Window> parseWindows(List<Object> list) {
        List<Window> result = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            result.add(new Window(
                    Instant.parse(requireString(m, "startsAt")),
                    Instant.parse(requireString(m, "endsAt"))));
        }
        return result;
    }

    private static List<Absence> parseAbsences(List<Object> list) {
        List<Absence> result = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            Window w = new Window(
                    Instant.parse(requireString(m, "startsAt")),
                    Instant.parse(requireString(m, "endsAt")));
            result.add(new Absence(w, requireString(m, "reason")));
        }
        return result;
    }

    private static List<DoctorBreak> parseBreaks(List<Object> list) {
        List<DoctorBreak> result = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            Window w = new Window(
                    Instant.parse(requireString(m, "startsAt")),
                    Instant.parse(requireString(m, "endsAt")));
            result.add(new DoctorBreak(w, requireString(m, "label")));
        }
        return result;
    }

    private static List<EquipmentQuantity> parseEquipQty(List<Object> list) {
        List<EquipmentQuantity> result = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            result.add(new EquipmentQuantity(
                    requireString(m, "equipmentCode"),
                    requireInt(m, "quantity")));
        }
        return result;
    }

    private static List<Preference> parsePreferences(List<Object> list) {
        List<Preference> result = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            result.add(new Preference(
                    DayOfWeek.valueOf(requireString(m, "weekday")),
                    LocalTime.parse(requireString(m, "startsAt")),
                    LocalTime.parse(requireString(m, "endsAt")),
                    requireInt(m, "weight")));
        }
        return result;
    }

    // ==================== PARSEUR JSON MINIMAL CONFORME RFC 8259 ====================

    private static final class JsonParser {
        private final String s;
        private int pos = 0;

        JsonParser(String s) { this.s = s; }

        Object parseValue() {
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("Fin de JSON inattendue.");
            char c = s.charAt(pos);
            switch (c) {
                case '{': return parseObject();
                case '[': return parseArray();
                case '"': return parseString();
                case 't': return parseLiteral("true", Boolean.TRUE);
                case 'f': return parseLiteral("false", Boolean.FALSE);
                case 'n': return parseLiteral("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw new IllegalArgumentException("Caractère JSON inattendu '" + c + "' à l'index " + pos);
            }
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek('}')) { pos++; return map; }
                expect(',');
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) { pos++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(']')) { pos++; return list; }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Échappement JSON incomplet.");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"':
                        case '\\':
                        case '/':
                            sb.append(esc);
                            break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            String hex = s.substring(pos, pos + 4);
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Échappement JSON invalide : \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Chaîne JSON non fermée.");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            boolean isFloat = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            String num = s.substring(start, pos);
            return isFloat ? Double.parseDouble(num) : Long.parseLong(num);
        }

        private Object parseLiteral(String lit, Object value) {
            if (!s.startsWith(lit, pos)) throw new IllegalArgumentException("Mot-clé JSON invalide à " + pos);
            pos += lit.length();
            return value;
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private boolean peek(char c) { return pos < s.length() && s.charAt(pos) == c; }

        private void expect(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new IllegalArgumentException("Attendu '" + c + "' à l'index " + pos);
            }
            pos++;
        }
    }
}
