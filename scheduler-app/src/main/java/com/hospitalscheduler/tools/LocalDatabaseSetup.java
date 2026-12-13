package com.hospitalscheduler.tools;

import com.hospitalscheduler.service.DatabaseConfig;
import com.hospitalscheduler.service.DatabaseProfiles;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Explicit, cross-platform Docker setup invoked by launch --setup-local. */
public final class LocalDatabaseSetup {
    private LocalDatabaseSetup() { }

    public static void setup(Path root) throws Exception {
        root = root.toAbsolutePath().normalize();
        Path persistence = root.resolve("scheduler-persistence").toAbsolutePath().normalize();
        if (!Files.isRegularFile(persistence.resolve("compose.yaml")))
            throw new IllegalStateException("Run --setup-local from the cloned repository root. See README.md.");
        run(root, List.of("docker", "compose", "version"));
        var config = prepareEnvironment(persistence.resolve(".env"));
        var compose = new ArrayList<>(List.of("docker", "compose", "--project-directory", persistence.toString(),
                "--env-file", persistence.resolve(".env").toString(), "-f", persistence.resolve("compose.yaml").toString()));
        System.out.println("Starting local PostgreSQL (Docker must be running)...");
        run(root, command(compose, "up", "-d", "--wait", "--wait-timeout", "120", "postgres"));
        run(root, command(compose, "exec", "-T", "postgres", "bash", "/workspace/scripts/migrate-database.sh"));
        var monday = LocalDate.now(ZoneId.of("Africa/Casablanca")).with(DayOfWeek.MONDAY);
        PopulateDatabase.populate(config, monday);
        // Save the profile only after the database and starter timetable are ready.
        new DatabaseProfiles().save(DatabaseProfiles.Profile.LOCAL, config);
        System.out.println("Local setup complete. Opening HOSPITAL-ATLAS for week " + monday + ".");
    }

    private static List<String> command(List<String> prefix, String... arguments) {
        var result = new ArrayList<>(prefix); result.addAll(List.of(arguments)); return result;
    }

    private static void run(Path root, List<String> command) throws Exception {
        Process process;
        try { process = new ProcessBuilder(command).directory(root.toFile()).inheritIO().start(); }
        catch (IOException error) { throw new IOException("Install Docker with Compose v2, start Docker, then retry --setup-local.", error); }
        if (!process.waitFor(180, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Docker setup timed out. Check Docker and your internet connection, then retry.");
        }
        if (process.exitValue() != 0)
            throw new IOException("Docker setup failed. Check Docker, the local database port and scheduler-persistence/.env, then retry.");
    }

    static DatabaseConfig prepareEnvironment(Path file) throws IOException {
        var values = new LinkedHashMap<String,String>();
        List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file)) : new ArrayList<>();
        for (String line : lines) {
            String clean = line.strip();
            if (clean.isEmpty() || clean.startsWith("#")) continue;
            int separator = clean.indexOf('=');
            if (separator < 1) throw new IllegalArgumentException("Invalid .env entry; use NAME=value.");
            String key = clean.substring(0,separator).strip(), value = clean.substring(separator+1).strip();
            if (value.length() >= 2 && (value.startsWith("'") && value.endsWith("'") || value.startsWith("\"") && value.endsWith("\"")))
                value = value.substring(1,value.length()-1);
            if (values.putIfAbsent(key,value) != null) throw new IllegalArgumentException("Duplicate .env setting: " + key);
        }
        byte[] secret = new byte[32]; new SecureRandom().nextBytes(secret);
        var defaults = Map.of("POSTGRES_DB","hospital_scheduler","POSTGRES_USER","scheduler",
                "POSTGRES_PASSWORD",Base64.getUrlEncoder().withoutPadding().encodeToString(secret),"PROJECT15_DB_PORT","55432");
        boolean changed = !Files.exists(file);
        for (var entry : defaults.entrySet()) {
            if (values.getOrDefault(entry.getKey(),"").isBlank()) {
                lines.removeIf(line -> line.contains("=") && line.substring(0,line.indexOf('=')).strip().equals(entry.getKey()));
                lines.add(entry.getKey()+"="+entry.getValue()); values.put(entry.getKey(),entry.getValue()); changed = true;
            }
        }
        String database=values.get("POSTGRES_DB"), user=values.get("POSTGRES_USER");
        if (!database.matches("[A-Za-z_][A-Za-z0-9_]*") || !user.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw new IllegalArgumentException("Local database and user names must use letters, digits and underscores.");
        int port = Integer.parseInt(values.get("PROJECT15_DB_PORT"));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Choose a local database port between 1 and 65535.");
        if (changed) {
            try { Files.createFile(file,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); }
            catch (FileAlreadyExistsException ignored) { }
            catch (UnsupportedOperationException ignored) { if (!Files.exists(file)) Files.createFile(file); }
            Files.write(file,lines);
        }
        try { Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------")); }
        catch (UnsupportedOperationException ignored) { }
        return new DatabaseConfig("jdbc:postgresql://127.0.0.1:"+port+"/"+database,user,values.get("POSTGRES_PASSWORD"));
    }
}
