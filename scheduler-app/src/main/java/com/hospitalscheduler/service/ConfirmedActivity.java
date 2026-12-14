package com.hospitalscheduler.service;

import com.hospitalscheduler.repository.HospitalWeek;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Counts operational reservations, never patient availability or unsaved optimisation previews. */
public final class ConfirmedActivity {
    private ConfirmedActivity() {}
    public static List<Integer> load(DataSource source,HospitalWeek week)throws SQLException {
        var counts=new ArrayList<>(Collections.nCopies(5,0));
        try(var c=source.getConnection();var s=c.prepareStatement("""
                SELECT extract(isodow FROM timezone(?,a.starts_at))::integer AS iso_day,count(*) AS total
                FROM hospital.confirmed_appointment a
                JOIN hospital.candidate_assignment ca ON ca.id=a.candidate_assignment_id
                JOIN hospital.schedule s ON s.id=ca.schedule_id
                JOIN hospital.schedule_week w ON w.id=s.schedule_week_id
                JOIN hospital.hospital h ON h.id=w.hospital_id
                WHERE h.code=? AND a.starts_at>=? AND a.starts_at<?
                GROUP BY 1 ORDER BY 1
                """)) {
            s.setString(1,week.hospital().timeZone().getId());s.setString(2,week.hospital().code());
            s.setObject(3,week.start().atOffset(java.time.ZoneOffset.UTC));s.setObject(4,week.end().atOffset(java.time.ZoneOffset.UTC));
            try(var rows=s.executeQuery()){while(rows.next()){int day=rows.getInt("iso_day");if(day>=1&&day<=5)counts.set(day-1,rows.getInt("total"));}}
        }
        return List.copyOf(counts);
    }
}
