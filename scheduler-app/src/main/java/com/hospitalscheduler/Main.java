package com.hospitalscheduler;

import com.hospitalscheduler.ui.HospitalSchedulerApp;

/**
 * Point d'entrée principal du module scheduler-app.
 * Délègue au lanceur JavaFX HospitalSchedulerApp.
 */
public final class Main {
    // [NOTE] Lance l'application JavaFX en appelant le point d'entrée HospitalSchedulerApp.
    public static void main(String[] args) {
        boolean setup = java.util.Arrays.asList(args).contains("--setup-local");
        boolean setupOnly = java.util.Arrays.asList(args).contains("--setup-only");
        if (setup || setupOnly) {
            try {
                if (System.getenv("DATABASE_URL") != null || System.getenv("JDBC_DATABASE_URL") != null)
                    throw new IllegalArgumentException("Unset DATABASE_URL and JDBC_DATABASE_URL before choosing --setup-local.");
                com.hospitalscheduler.tools.LocalDatabaseSetup.setup(java.nio.file.Path.of(""));
            } catch (Exception error) {
                System.err.println("Setup failed: " + error.getMessage());
                System.exit(1);
            }
        }
        if (!setupOnly) HospitalSchedulerApp.main(args);
    }
}
