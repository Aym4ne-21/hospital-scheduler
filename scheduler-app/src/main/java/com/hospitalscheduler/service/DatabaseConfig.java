package com.hospitalscheduler.service;

import org.postgresql.ds.PGSimpleDataSource;
import javax.sql.DataSource;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

/** PostgreSQL JDBC configuration for local instances and TLS-protected Supabase endpoints. */
public final class DatabaseConfig {
    public static final String DEFAULT_URL="jdbc:postgresql://127.0.0.1:55432/hospital_scheduler";
    public static final String DEFAULT_USER="scheduler";
    private final String jdbcUrl,user,password;
    private final boolean remote;
    public DatabaseConfig(String url,String user,String password) { this(url,user,password,false); }
    public DatabaseConfig(String url,String user,String password,boolean remote) {
        String input=url==null||url.isBlank()?DEFAULT_URL:url.strip();
        String suppliedUser=user,suppliedPassword=password;
        if(input.startsWith("postgres://")||input.startsWith("postgresql://")) {
            URI uri=URI.create(input.replaceFirst("^postgres:","postgresql:"));
            if(uri.getRawUserInfo()!=null) {
                String[] auth=uri.getRawUserInfo().split(":",2);
                suppliedUser=decode(auth[0]);
                if(auth.length>1)suppliedPassword=decode(auth[1]);
            }
            input="jdbc:postgresql://"+uri.getHost()+(uri.getPort()<0?"":":"+uri.getPort())+uri.getRawPath()
                    +(uri.getRawQuery()==null?"":"?"+uri.getRawQuery());
        }
        if(!input.startsWith("jdbc:postgresql://"))throw new IllegalArgumentException("Utilisez une URL PostgreSQL ou JDBC PostgreSQL.");
        URI endpoint=URI.create(input.substring(5));
        if(endpoint.getHost()==null||endpoint.getRawUserInfo()!=null)throw new IllegalArgumentException("Renseignez l'utilisateur et le mot de passe dans leurs champs séparés.");
        this.remote=remote||endpoint.getHost().contains("supabase.");
        if(this.remote) {
            String mode=Arrays.stream(Optional.ofNullable(endpoint.getRawQuery()).orElse("").split("&"))
                    .filter(p->p.startsWith("sslmode=")).map(p->p.substring(8)).findFirst().orElse("");
            if(!mode.isEmpty()&&!Set.of("require","verify-ca","verify-full").contains(mode))
                throw new IllegalArgumentException("La connexion distante exige SSL (sslmode=require ou verify-full).");
            if(mode.isEmpty())input=option(input,"sslmode=require");
            if(endpoint.getPort()==6543&&!input.contains("prepareThreshold="))input=option(input,"prepareThreshold=0");
        }
        jdbcUrl=input;this.user=suppliedUser==null||suppliedUser.isBlank()?DEFAULT_USER:suppliedUser.strip();
        this.password=suppliedPassword==null?"":suppliedPassword;
    }
    private static String decode(String s){return URLDecoder.decode(s.replace("+","%2B"),StandardCharsets.UTF_8);}
    private static String option(String url,String option){return url+(url.contains("?")?"&":"?")+option;}
    public static DatabaseConfig fromEnvironment(){
        String url=System.getenv("JDBC_DATABASE_URL");if(url==null||url.isBlank())url=System.getenv("DATABASE_URL");
        return new DatabaseConfig(url,System.getenv("PGUSER"),System.getenv("PGPASSWORD"));
    }
    public String getJdbcUrl(){return jdbcUrl;} public String getUser(){return user;} public String getPassword(){return password;}
    public boolean isRemote(){return remote;}
    public String displayName(){return remote?"Supabase / distant":"PostgreSQL local";}
    public DataSource createDataSource(){
        var ds=new PGSimpleDataSource();ds.setURL(jdbcUrl);ds.setUser(user);ds.setPassword(password);
        ds.setConnectTimeout(5);ds.setSocketTimeout(30);ds.setApplicationName("Hospital Scheduler");return ds;
    }
    public static void testConnection(DataSource dataSource)throws SQLException{
        try(var c=dataSource.getConnection();var s=c.prepareStatement("SELECT to_regclass('hospital.hospital'),to_regclass('hospital.confirmed_appointment'),to_regclass('hospital.experiment')");var r=s.executeQuery()){
            if(!r.next()||r.getString(1)==null||r.getString(2)==null||r.getString(3)==null)
                throw new SQLException("La base ne contient pas le schéma complet. Appliquez V001 à V003.");
        }
    }
}
