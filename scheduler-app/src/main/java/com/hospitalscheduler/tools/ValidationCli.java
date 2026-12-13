package com.hospitalscheduler.tools;

import com.hospitalscheduler.experiments.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.repository.HospitalWeek.*;
import com.hospitalscheduler.service.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Headless entry points used by the professor's reproducibility, benchmark and experiment checks. */
public final class ValidationCli {
    private ValidationCli() {}
    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Use datasets, benchmark, baseline, or report");
        switch(args[0]) {
            case "datasets" -> generate();
            case "baseline" -> baseline(Path.of(args[1]));
            case "benchmark" -> benchmark(args[1], Path.of(args[2]), args.length>3?Path.of(args[3]):null);
            case "report" -> report(Path.of(args[1]));
            default -> throw new IllegalArgumentException("Use datasets, benchmark <algorithm> <output> [baseline], or report <output>");
        }
    }
    private static String engine(String id) {
        if(id.equals("ga.v1")||id.equals("memetic.v1")) return "{\"populationSize\":8,\"eliteCount\":2,\"repairAttempts\":2,\"localEvaluationQuota\":5}";
        if(id.equals("sa.v1")) return "{\"autoCalibrateT0\":true}";
        if(id.equals("hc.v1")) return "{\"strategy\":\"FIRST_IMPROVEMENT\",\"maxRestarts\":1}";
        return "{}";
    }
    private static OptimizationResult execute(String id, HospitalWeek week, int iterations, Optional<Duration> time) {
        var problem=HospitalWeekMapper.toOptimizationProblem(week);
        var evaluator=new DefaultFitnessEvaluator();
        var seed=new GreedyScheduleConstructor(week.startsOn()).construct(problem,evaluator);
        var request=new OptimizationRequest(problem,new OptimizationParameters(42,iterations),evaluator,seed,Set.of(),
                new StoppingPolicy(iterations,time,OptionalInt.empty()),new RunControl());
        return OptimizerRegistry.implemented().create(id,week.startsOn(),engine(id)).optimize(request,p->{});
    }
    private static void baseline(Path output) throws Exception {
        Files.createDirectories(output.toAbsolutePath().getParent());
        StringBuilder csv = new StringBuilder("algorithm,instance,hard_violations,soft_cost,runtime_ms\n");
        for (var algorithm : OptimizerRegistry.implemented().algorithms()) {
            var files = algorithm.code().equals("bb.v1") ? List.of("exact-reference-6.json", "exact-reference-8.json", "exact-reference-10.json")
                    : List.of("exact-reference-6.json", "reference-30.json", "reference-150.json");
            for (var file : files) {
                var result = execute(algorithm.code(), HospitalWeekJsonCodec.readFile(Path.of("datasets", file)).week(), 0, Optional.empty());
                csv.append(algorithm.code()).append(',').append(file).append(',').append(result.bestFitness().hardViolations())
                        .append(',').append(result.bestFitness().softCost()).append(",0\n");
            }
        }
        Files.writeString(output, csv);
    }

    private static void benchmark(String id, Path output, Path baseline) throws Exception {
        Files.createDirectories(output);
        var reference=HospitalWeekJsonCodec.readFile(Path.of("datasets/exact-reference-6.json")).week();
        var first=execute(id,reference,100,Optional.empty());
        var second=execute(id,reference,100,Optional.empty());
        if(!CanonicalScheduleSerializer.serialize(first.bestSchedule()).equals(CanonicalScheduleSerializer.serialize(second.bestSchedule())))
            throw new IllegalStateException("Same-seed reproducibility failed for "+id);
        var inputs=id.equals("bb.v1")?List.of("exact-reference-6.json","exact-reference-8.json","exact-reference-10.json")
                :List.of("exact-reference-6.json","reference-30.json","reference-150.json");
        StringBuilder results=new StringBuilder("algorithm,instance,hard_violations,soft_cost,runtime_ms\n");
        StringBuilder history=new StringBuilder("algorithm,instance,point,hard_violations,soft_cost\n");
        for(String file:inputs) {
            var week=HospitalWeekJsonCodec.readFile(Path.of("datasets",file)).week();
            var result=execute(id,week,10000,Optional.of(Duration.ofSeconds(1)));
            if(result.bestFitness().hardViolations()!=0)throw new IllegalStateException(id+" returned conflicts on "+file);
            if(baseline!=null&&Files.exists(baseline)) {
                for(var row:CsvExporter.parseTable(Files.readString(baseline))) {
                    if(row.size()>=4&&row.get(0).equals(id)&&row.get(1).equals(file)
                            &&result.bestFitness().softCost()>Double.parseDouble(row.get(3))+1e-8)
                        throw new IllegalStateException("Fitness regression on "+id+" / "+file);
                }
            }
            results.append(id).append(',').append(file).append(',').append(result.bestFitness().hardViolations()).append(',')
                    .append(result.bestFitness().softCost()).append(',').append(result.wallElapsed().toMillis()).append('\n');
            for(int i=0;i<result.history().size();i++) history.append(id).append(',').append(file).append(',').append(i)
                    .append(',').append(result.history().get(i).hardViolations()).append(',').append(result.history().get(i).softCost()).append('\n');
        }
        Files.writeString(output.resolve("results.csv"),results);
        Files.writeString(output.resolve("history.csv"),history);
        System.out.println(id+" reproducible; all three reference instances feasible.");
    }
    private static void report(Path output) throws Exception {
        Files.createDirectories(output);
        var hospitals=new InMemoryHospitalRepository();
        var schedules=new InMemoryScheduleRepository();
        var experiments=new InMemoryExperimentRepository(schedules);
        var configs=OptimizerRegistry.implemented().algorithms().stream().map(a ->
                new OptimizationConfiguration(a.code(),42,10000,Optional.of(Duration.ofMillis(100)),OptionalInt.empty(),
                        new OptimizationConfiguration.Weights(1,1,1),"saved-schedule.v1",engine(a.code()))).toList();
        var report=new ExperimentService(hospitals,schedules,experiments).compare(
                DemoInstanceFactory.createDemoWeek(LocalDate.of(2026,11,30)),List.of(6,30,75,150),configs,
                message->{},()->false,false);
        CsvExporter.writeRawRuns(output.resolve("runs.csv"),report.rows());
        CsvExporter.writeSummaries(output.resolve("summary.csv"),report.summaries());
        Files.writeString(output.resolve("protocol.txt"),
                "20 seeds 1001..1020; sizes 6,30,75,150; exact <=15 only; 100 ms active budget / run; max 10000 iterations.\n"
                +"Shared greedy initial schedule. Default fitness weights (1,1,1). Sequential execution.\n"
                +"Code: "+System.getenv().getOrDefault("CIRCLE_SHA1","local working tree")+"; Java "+System.getProperty("java.version")+"\n");
        if(report.rows().size()!=500)throw new IllegalStateException("Expected 500 comparisons, found "+report.rows().size());
        System.out.println("Saved "+report.rows().size()+" real runs; failures: "+report.rows().stream().filter(r->!r.succeeded()).count());
    }
    private static void generate() throws Exception {
        var base=DemoInstanceFactory.createDemoWeek(LocalDate.of(2026,11,30));
        for(int n:List.of(30,150)) {
            var generated = new InstanceGenerator(n,2026,InstanceGenerator.Profile.FAISABLE).generateWeek(base);
            var windows = java.util.stream.IntStream.range(0,5).mapToObj(day ->
                    DemoInstanceFactory.windowOf(base.startsOn(),day,8,0,18,0,base.hospital().timeZone())).toList();
            var patients = generated.patients().stream().map(p -> new Patient(p.id(),p.code(),p.displayName(),p.email(),windows,p.preferences())).toList();
            var requests = generated.requests().stream().map(r -> new Request(r.id(),r.code(),r.patientCode(),r.specialtyCode(),r.requiredRoomTypeCode(),
                    r.durationMinutes(),r.urgency(),r.requestedAt(),r.status(),windows,r.equipment())).toList();
            var week = new HospitalWeek(generated.hospital(),generated.startsOn(),generated.departments(),generated.specialties(),generated.doctors(),
                    generated.roomTypes(),generated.equipment(),generated.rooms(),patients,requests);
            HospitalWeekJsonCodec.writeFile(Path.of("datasets/reference-"+n+".json"),week,
                    new HospitalWeekJsonCodec.DatasetMetadata("ValidationCli",n,2026L,"FAISABLE"));
        }
        var six=HospitalWeekJsonCodec.readFile(Path.of("datasets/exact-reference-6.json")).week();
        for(int n:List.of(8,10)) {
            var window=new Window(Instant.parse("2026-11-30T09:00:00Z"),Instant.parse("2026-11-30T09:00:00Z").plusSeconds(n*900L));
            List<Patient> patients=new ArrayList<>(); List<Request> requests=new ArrayList<>();
            for(int i=0;i<n;i++) {
                patients.add(new Patient(i+1,"reference.patient."+i,"Patient "+(i+1),null,List.of(window),List.of()));
                requests.add(new Request(i+1,"reference.request."+i,"reference.patient."+i,"CARDIOLOGY",null,15,
                        i<n/3?Urgency.URGENT:i<2*n/3?Urgency.PRIORITY:Urgency.ROUTINE,window.startsAt().minusSeconds(86400),
                        RequestStatus.OPEN,List.of(window),List.of()));
            }
            var doctor=six.doctors().get(0);
            var week=new HospitalWeek(six.hospital(),six.startsOn(),six.departments(),six.specialties(),
                    List.of(new Doctor(1,doctor.code(),doctor.departmentCode(),doctor.displayName(),null,doctor.specialtyCodes(),List.of(window),List.of(),List.of())),
                    six.roomTypes(),six.equipment(),six.rooms(),patients,requests);
            HospitalWeekJsonCodec.writeFile(Path.of("datasets/exact-reference-"+n+".json"),week,
                    new HospitalWeekJsonCodec.DatasetMetadata("ValidationCli",n,42L,"EXACT_REFERENCE"));
        }
    }
}
