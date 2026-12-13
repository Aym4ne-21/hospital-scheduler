package com.hospitalscheduler.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import static org.junit.jupiter.api.Assertions.*;

class LocalDatabaseSetupTest {
    @TempDir Path temporary;

    @Test void generatesCredentialsOnceAndKeepsThemOnRerun() throws Exception {
        Path env=temporary.resolve(".env");
        var first=LocalDatabaseSetup.prepareEnvironment(env);
        String content=Files.readString(env);
        assertEquals("jdbc:postgresql://127.0.0.1:55432/hospital_scheduler",first.getJdbcUrl());
        assertEquals("scheduler",first.getUser());
        assertTrue(first.getPassword().matches("[A-Za-z0-9_-]{40,}"));
        var second=LocalDatabaseSetup.prepareEnvironment(env);
        assertEquals(first.getPassword(),second.getPassword());
        assertEquals(content,Files.readString(env));
        if (Files.getFileStore(env).supportsFileAttributeView("posix"))
            assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(env));
    }

    @Test void honorsExistingDatabasePortAndQuotedPassword() throws Exception {
        Path env=temporary.resolve(".env");
        Files.writeString(env,"POSTGRES_DB=custom_db\nPOSTGRES_USER=custom_user\nPOSTGRES_PASSWORD='a$literal#password'\nPROJECT15_DB_PORT=55439\n");
        var config=LocalDatabaseSetup.prepareEnvironment(env);
        assertEquals("jdbc:postgresql://127.0.0.1:55439/custom_db",config.getJdbcUrl());
        assertEquals("custom_user",config.getUser());
        assertEquals("a$literal#password",config.getPassword());
    }

    @Test void rejectsDuplicateSettingsAndInvalidPortsBeforeWriting() throws Exception {
        Path env=temporary.resolve(".env");
        Files.writeString(env,"POSTGRES_PASSWORD=a\nPOSTGRES_PASSWORD=b\n");
        assertThrows(IllegalArgumentException.class,()->LocalDatabaseSetup.prepareEnvironment(env));
        Files.writeString(env,"PROJECT15_DB_PORT=70000\n");
        assertThrows(IllegalArgumentException.class,()->LocalDatabaseSetup.prepareEnvironment(env));
        assertEquals("PROJECT15_DB_PORT=70000\n",Files.readString(env));
    }
}
