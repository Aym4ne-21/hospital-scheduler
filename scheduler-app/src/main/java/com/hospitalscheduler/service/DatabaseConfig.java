package com.hospitalscheduler.service;

import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Configuration de connexion PostgreSQL conforme à scheduler-persistence/docs/database-setup.md.
 * Lit les variables d'environnement JDBC_DATABASE_URL, PGUSER et PGPASSWORD si présentes,
 * sans jamais coder en dur de mot de passe secret.
 */
public final class DatabaseConfig {

    public static final String DEFAULT_URL =
            "jdbc:postgresql://127.0.0.1:55432/project15_dev?currentSchema=hospital,public";
    public static final String DEFAULT_USER = "project15";

    private final String jdbcUrl;
    private final String user;
    private final String password;

    // [NOTE] Construit la configuration JDBC (URL, utilisateur, mot de passe) avec valeurs par défaut si vide.
    public DatabaseConfig(String jdbcUrl, String user, String password) {
        this.jdbcUrl = (jdbcUrl == null || jdbcUrl.isBlank()) ? DEFAULT_URL : jdbcUrl.trim();
        this.user = (user == null || user.isBlank()) ? DEFAULT_USER : user.trim();
        this.password = (password == null) ? "" : password;
    }

    // [NOTE] Lit les paramètres PostgreSQL depuis les variables d'environnement du PC (JDBC_DATABASE_URL, PGUSER, PGPASSWORD).
    public static DatabaseConfig fromEnvironment() {
        String envUrl = System.getenv("JDBC_DATABASE_URL");
        String envUser = System.getenv("PGUSER");
        String envPass = System.getenv("PGPASSWORD");
        return new DatabaseConfig(envUrl, envUser, envPass);
    }

    // [NOTE] Retourne l'URL JDBC active.
    public String getJdbcUrl() {
        return jdbcUrl;
    }

    // [NOTE] Retourne le nom d'utilisateur PostgreSQL.
    public String getUser() {
        return user;
    }

    // [NOTE] Retourne le mot de passe PostgreSQL saisi.
    public String getPassword() {
        return password;
    }

    // [NOTE] Fabrique un objet DataSource PostgreSQL prêt à être passé aux DAO d'Ilyass.
    public DataSource createDataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser(user);
        if (!password.isEmpty()) {
            ds.setPassword(password);
        }
        ds.setConnectTimeout(5);
        return ds;
    }

    /**
     * Teste l'ouverture d'une connexion JDBC et vérifie la présence du schéma hospital.
     */
    // [NOTE] Ouvre une connexion test et vérifie que le schéma SQL 'hospital' existe bien en base.
    public static void testConnection(DataSource dataSource) throws SQLException {
        String sql = "SELECT 1 FROM information_schema.schemata WHERE schema_name = 'hospital'";
        try (Connection c = dataSource.getConnection();
             PreparedStatement st = c.prepareStatement(sql);
             ResultSet rs = st.executeQuery()) {
            if (!rs.next()) {
                throw new SQLException("Connecté à PostgreSQL, mais le schéma 'hospital' est absent. Appliquez les migrations V001-V003.");
            }
        }
    }
}
