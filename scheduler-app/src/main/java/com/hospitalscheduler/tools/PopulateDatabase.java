package com.hospitalscheduler.tools;

import com.hospitalscheduler.service.*;
import com.hospitalscheduler.persistence.*;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.greedy.*;
import java.time.*;
import java.util.*;

/** Explicit local starter data; never substitutes generated records for a failed database read. */
public final class PopulateDatabase {
    private PopulateDatabase() { }

    public static void main(String[] args) throws Exception {
        LocalDate monday = LocalDate.now(ZoneId.of("Africa/Casablanca")).with(DayOfWeek.MONDAY);
        for (int i=0;i<args.length;i++) {
            if (args[i].equals("--week") && i+1<args.length) monday=LocalDate.parse(args[++i]);
            else if (!args[i].equals("--realistic")) throw new IllegalArgumentException("Use [--realistic] [--week YYYY-MM-DD]");
        }
        populate(new DatabaseProfiles().config(DatabaseProfiles.Profile.LOCAL),monday);
    }

    public static void populate(DatabaseConfig config, LocalDate monday) throws Exception {
        String host=java.net.URI.create(config.getJdbcUrl().substring(5)).getHost();
        if (!Set.of("127.0.0.1","localhost","[::1]","::1").contains(host))
            throw new IllegalArgumentException("Starter data can only be added to a local database.");
        HospitalWeek.requireMonday(monday);
        var source=config.createDataSource(); DatabaseConfig.testConnection(source);
        var hospitals=new HospitalRepositoryJdbc(source); var schedules=new ScheduleRepositoryJdbc(source);
        String hospitalCode=RealisticHospitalDataset.HOSPITAL_CODE;
        String code="ATLAS-INITIAL-"+monday;
        var existing=hospitals.loadWeek(hospitalCode,monday);
        var versions=schedules.loadWeek(hospitalCode,monday);
        if (existing.isPresent() && !existing.get().requests().isEmpty() && !versions.isEmpty()) {
            // A retry can finish a setup interrupted after saving its initial candidate.
            if (versions.size()==1 && versions.get(0).snapshot().code().equals(code)
                    && versions.get(0).status()==ScheduleSnapshot.Status.CANDIDATE)
                schedules.confirmCandidate(code,0);
            System.out.println("Existing hospital week preserved: "+hospitalCode+" / "+monday);
            return;
        }
        if (existing.isEmpty() || existing.get().requests().isEmpty())
            hospitals.saveWeek(RealisticHospitalDataset.create(monday));
        var week=hospitals.loadWeek(hospitalCode,monday).orElseThrow();
        var problem=new CoreModelMapper().toProblem(week); var evaluator=new DefaultFitnessEvaluator();
        var settings=new OptimizationConfiguration("greedy.v1",42,1000,Optional.of(Duration.ofSeconds(20)),OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1,1,1),"structural-seed.v1");
        var constructor=new GreedyScheduleConstructor(monday);
        var request=new OptimizationRequest(problem,settings.parameters(),evaluator,constructor.createSeed(problem,List.of()),
                Set.of(),settings.stoppingPolicy(),new RunControl());
        var result=new GreedyOptimizer(constructor).optimize(request,p->{});
        if (result.bestFitness().hardViolations()!=0)
            throw new IllegalStateException("Starter schedule has conflicts; no confirmation was made.");
        schedules.saveResult(new ScheduleSnapshot.RunMetadata(code,hospitalCode,monday,
                OptimizerRegistry.implemented().algorithm("greedy.v1"),new OptimizationConfigurationCodec().encode(settings),42),result,Set.of());
        schedules.confirmCandidate(code,0);
        System.out.println("Stored synthetic starter data: 12 doctors, 8 rooms, 120 patients, 150 confirmed appointments.");
    }
}
