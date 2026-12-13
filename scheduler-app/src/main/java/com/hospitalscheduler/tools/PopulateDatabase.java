package com.hospitalscheduler.tools;

import com.hospitalscheduler.service.*;
import com.hospitalscheduler.persistence.*;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.repository.HospitalWeek.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.greedy.*;
import java.time.*;
import java.util.*;

/** Explicit one-time starter data. The desktop never generates or substitutes data on startup. */
public final class PopulateDatabase {
    public static void main(String[] args) throws Exception {
        var config=new DatabaseProfiles().startup();var source=config.createDataSource();DatabaseConfig.testConnection(source);
        var hospitals=new HospitalRepositoryJdbc(source);var schedules=new ScheduleRepositoryJdbc(source);
        LocalDate monday=LocalDate.now().with(DayOfWeek.MONDAY);
        var existing=hospitals.loadWeek("HOSPITAL",monday);
        if(existing.isPresent()&&!existing.get().requests().isEmpty()) { System.out.println("Hospital data already present; nothing replaced.");return; }
        hospitals.saveWeek(initialWeek(monday));
        var week=hospitals.loadWeek("HOSPITAL",monday).orElseThrow();
        var problem=new CoreModelMapper().toProblem(week);var evaluator=new DefaultFitnessEvaluator();
        var settings=new OptimizationConfiguration("greedy.v1",42,1000,Optional.of(Duration.ofSeconds(20)),OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1,1,1),"structural-seed.v1");
        var seed=new GreedyScheduleConstructor(monday).createSeed(problem,List.of());
        var request=new OptimizationRequest(problem,settings.parameters(),evaluator,seed,Set.of(),settings.stoppingPolicy(),new RunControl());
        var result=new GreedyOptimizer(new GreedyScheduleConstructor(monday)).optimize(request,p->{});
        if(result.bestFitness().hardViolations()!=0)throw new IllegalStateException("Starter schedule has conflicts; no confirmation was made");
        String code="INITIAL-"+monday;
        schedules.saveResult(new ScheduleSnapshot.RunMetadata(code,"HOSPITAL",monday,OptimizerRegistry.implemented().algorithm("greedy.v1"),
                new OptimizationConfigurationCodec().encode(settings),42),result,Set.of());
        schedules.confirmCandidate(code,0);
        System.out.println("Stored 6 doctors, 6 rooms, 60 patients and 60 requests; confirmed 60 appointments for "+monday+".");
        System.out.println("Initial records are synthetic, for application testing; no real patient records were supplied.");
    }
    public static HospitalWeek initialWeek(LocalDate monday) {
        var zone=ZoneId.of("Africa/Casablanca");
        var departments=List.of(new Department(0,"DEP-MED","Médecine générale"),new Department(0,"DEP-CARD","Cardiologie"),new Department(0,"DEP-PED","Pédiatrie"));
        var specs=List.of(new Specialty(0,"MED","DEP-MED","Médecine générale"),new Specialty(0,"CARD","DEP-CARD","Cardiologie"),new Specialty(0,"PED","DEP-PED","Pédiatrie"));
        List<Window> windows=new ArrayList<>();List<DoctorBreak> breaks=new ArrayList<>();
        for(int day=0;day<5;day++){windows.add(window(monday,day,8,18,zone));breaks.add(new DoctorBreak(window(monday,day,12,13,zone),"Pause déjeuner"));}
        List<Doctor> doctors=new ArrayList<>();List<Room> rooms=new ArrayList<>();
        for(int i=0;i<6;i++) {
            var spec=specs.get(i%3);
            doctors.add(new Doctor(0,"DR-"+(i+1),spec.departmentCode(),"Médecin "+spec.name()+" "+(i/3+1),null,List.of(spec.code()),windows,List.of(),breaks));
            rooms.add(new Room(0,"ROOM-"+(i+1),spec.departmentCode(),"CONSULTATION","Consultation "+(i+1),List.of(new EquipmentQuantity("ECG",1))));
        }
        int[] daily={8,14,10,16,12};List<Patient> patients=new ArrayList<>();List<Request> requests=new ArrayList<>();
        int index=0;
        for(int day=0;day<5;day++)for(int j=0;j<daily[day];j++){
            index++;String patient=String.format(Locale.ROOT,"PAT-%03d",index);var availability=List.of(windows.get(day));
            patients.add(new Patient(0,patient,"Patient "+String.format(Locale.ROOT,"%03d",index),null,availability,List.of()));
            requests.add(new Request(0,String.format(Locale.ROOT,"REQ-%03d",index),patient,specs.get(index%3).code(),null,
                    index%4==0?45:30,index%5==0?Urgency.URGENT:index%3==0?Urgency.PRIORITY:Urgency.ROUTINE,
                    monday.minusDays(2).atTime(9,0).atZone(zone).toInstant(),RequestStatus.OPEN,availability,List.of()));
        }
        return new HospitalWeek(new Hospital(0,"HOSPITAL","Centre hospitalier",zone),monday,departments,specs,doctors,
                List.of(new RoomType(0,"CONSULTATION","Consultation")),List.of(new Equipment(0,"ECG","Électrocardiographe")),rooms,patients,requests);
    }
    private static Window window(LocalDate monday,int day,int from,int to,ZoneId zone){
        return new Window(monday.plusDays(day).atTime(from,0).atZone(zone).toInstant(),monday.plusDays(day).atTime(to,0).atZone(zone).toInstant());
    }
}
