package com.hospitalscheduler.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseProfilesTest {
    @TempDir Path temporary;
    @Test void defaultServiceHasNoDemoRecords() {
        var data=new HospitalDataService();
        assertFalse(data.isPostgresConnected());assertFalse(data.isReady());
        assertTrue(data.getRequests().isEmpty());assertTrue(data.getPatients().isEmpty());
        assertTrue(data.getDoctors().isEmpty());assertTrue(data.getRooms().isEmpty());
        assertEquals(List.of(0,0,0,0,0),data.confirmedAppointmentsByDay());
    }
    @Test void switchingProfilesPreservesBothSetsOfSettings() throws Exception {
        Path file=temporary.resolve("databases.properties");var profiles=new DatabaseProfiles(file);
        var local=new DatabaseConfig("jdbc:postgresql://127.0.0.1:55432/hospital_scheduler","scheduler","local-secret");
        var remote=new DatabaseConfig("jdbc:postgresql://db.example.supabase.co:5432/postgres","postgres","remote-secret",true);
        profiles.save(DatabaseProfiles.Profile.LOCAL,local);profiles.save(DatabaseProfiles.Profile.SUPABASE,remote);
        var reload=new DatabaseProfiles(file);
        assertEquals(DatabaseProfiles.Profile.SUPABASE,reload.active());
        assertEquals(local.getJdbcUrl(),reload.config(DatabaseProfiles.Profile.LOCAL).getJdbcUrl());
        assertEquals("local-secret",reload.config(DatabaseProfiles.Profile.LOCAL).getPassword());
        assertEquals("remote-secret",reload.config(DatabaseProfiles.Profile.SUPABASE).getPassword());
        assertTrue(reload.config(DatabaseProfiles.Profile.SUPABASE).getJdbcUrl().contains("sslmode=require"));
        reload.save(DatabaseProfiles.Profile.LOCAL,local);
        assertEquals(DatabaseProfiles.Profile.LOCAL,new DatabaseProfiles(file).active());
        assertEquals(remote.getJdbcUrl(),new DatabaseProfiles(file).config(DatabaseProfiles.Profile.SUPABASE).getJdbcUrl());
    }
    @Test void supabaseUrlsSupportDirectSessionAndTransactionConnections() {
        var session=new DatabaseConfig("postgresql://postgres.project:p%40ss+word@aws-0-region.pooler.supabase.com:5432/postgres","postgres","old-value");
        assertEquals("postgres.project",session.getUser());assertEquals("p@ss+word",session.getPassword());
        assertFalse(session.getJdbcUrl().contains("p%40ss"));assertTrue(session.getJdbcUrl().contains("sslmode=require"));
        var transaction=new DatabaseConfig("jdbc:postgresql://aws-0-region.pooler.supabase.com:6543/postgres","postgres.project","secret",true);
        assertTrue(transaction.getJdbcUrl().contains("prepareThreshold=0"));
        assertThrows(IllegalArgumentException.class,()->new DatabaseConfig("jdbc:postgresql://db.example.supabase.co/postgres?sslmode=disable","postgres","secret"));
        var verified=new DatabaseConfig("jdbc:postgresql://db.example.supabase.co/postgres?sslmode=verify-full","postgres","secret");
        assertTrue(verified.getJdbcUrl().contains("sslmode=verify-full"));
    }
}
