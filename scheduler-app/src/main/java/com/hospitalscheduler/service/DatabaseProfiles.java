package com.hospitalscheduler.service;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** Private per-user local/remote connection profiles; never stored in the repository. */
public final class DatabaseProfiles {
    public enum Profile { LOCAL, SUPABASE }
    private final Path file;
    private final Properties values = new Properties();
    public DatabaseProfiles() { this(defaultPath()); }
    public DatabaseProfiles(Path file) {
        this.file = file;
        if (Files.isRegularFile(file)) try (var input=Files.newInputStream(file)) { values.load(input); }
        catch (IOException e) { throw new IllegalStateException("Impossible de lire les profils PostgreSQL",e); }
    }
    public static Path defaultPath() {
        return Path.of(System.getProperty("scheduler.database.config", Path.of(System.getProperty("user.home"),".config","hospital-scheduler","databases.properties").toString()));
    }
    public Profile active() { return Profile.valueOf(values.getProperty("active","LOCAL")); }
    public boolean configured(Profile profile) { return values.containsKey(profile.name().toLowerCase(Locale.ROOT)+".url"); }
    public DatabaseConfig config(Profile profile) {
        String prefix=profile.name().toLowerCase(Locale.ROOT)+".";
        String defaultUrl=profile==Profile.LOCAL?DatabaseConfig.DEFAULT_URL:"jdbc:postgresql://db.YOUR_PROJECT_REF.supabase.co:5432/postgres";
        return new DatabaseConfig(values.getProperty(prefix+"url",defaultUrl),values.getProperty(prefix+"user",DatabaseConfig.DEFAULT_USER),
                values.getProperty(prefix+"password",""),profile==Profile.SUPABASE);
    }
    public DatabaseConfig startup() {
        if (System.getenv("JDBC_DATABASE_URL")!=null || System.getenv("DATABASE_URL")!=null) return DatabaseConfig.fromEnvironment();
        return config(active());
    }
    public void save(Profile profile, DatabaseConfig config) throws IOException {
        String prefix=profile.name().toLowerCase(Locale.ROOT)+".";
        values.setProperty(prefix+"url",config.getJdbcUrl());values.setProperty(prefix+"user",config.getUser());
        values.setProperty(prefix+"password",config.getPassword());values.setProperty("active",profile.name());
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temporary=Files.createTempFile(file.toAbsolutePath().getParent(),"database-profiles-",".tmp");
        try {
            try { Files.setPosixFilePermissions(temporary,PosixFilePermissions.fromString("rw-------")); } catch(UnsupportedOperationException ignored) { }
            try(var output=Files.newOutputStream(temporary)) { values.store(output,"Hospital Scheduler database profiles - private"); }
            Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
}
