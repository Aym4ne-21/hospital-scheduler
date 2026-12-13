package com.hospitalscheduler.service;

import com.hospitalscheduler.persistence.*;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.model.*;
import org.postgresql.ds.PGSimpleDataSource;
import java.time.*;
import java.util.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit local PostgreSQL acceptance runner. Uses a disposable database and leaves the app database unchanged. */
public class RealisticDatabaseAcceptance {
 static final LocalDate MONDAY=LocalDate.of(2026,12,14);
 static final String CODE=RealisticHospitalDataset.HOSPITAL_CODE;
 static final List<String> checks=new ArrayList<>();
 static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);checks.add(label);System.out.println("PASS "+label);}
 static String engine(String id){return id.equals("ga.v1")||id.equals("memetic.v1")?"{\"populationSize\":12,\"eliteCount\":2,\"repairAttempts\":4,\"localEvaluationQuota\":4}":id.equals("hc.v1")?"{\"strategy\":\"FIRST_IMPROVEMENT\",\"maxRestarts\":0}":id.equals("sa.v1")?"{\"autoCalibrateT0\":true}":"{}";}
 static OptimizationConfiguration config(String id,int seconds){return new OptimizationConfiguration(id,42,30000,Optional.of(Duration.ofSeconds(seconds)),OptionalInt.empty(),new OptimizationConfiguration.Weights(1,1,1),"saved-schedule.v1",engine(id));}
 static OptimizationService.ExecutionPlan plan(HospitalDataService d,String id,int seconds){return d.planRegisteredRun(d.prepareCurrentWeekForRun(),"CHECK-RUN-"+UUID.randomUUID(),config(id,seconds));}
 static OptimizationResult run(HospitalDataService d,String id,int seconds){var p=plan(d,id,seconds);var r=p.optimizer().optimize(p.request(new RunControl()),x->{});d.acceptRun(p.completed(r));return r;}
 static void feasible(HospitalDataService d,OptimizationResult r,String label){check(r.bestFitness().hardViolations()==0 && ScheduleCompletenessValidator.isComplete(d.getCurrentProblem(),r.bestSchedule()),label);}
 static long confirmed(HospitalDataService d){return d.getSavedSchedules().stream().filter(s->s.status()==ScheduleSnapshot.Status.CONFIRMED).findFirst().orElseThrow().id();}
 public static void main(String[] args)throws Exception{
  var local=new DatabaseProfiles().config(DatabaseProfiles.Profile.LOCAL);var admin=local.createDataSource();
  String db="realistic_checks_"+UUID.randomUUID().toString().replace("-","");
  try(var c=admin.getConnection();var s=c.createStatement()){s.executeUpdate("CREATE DATABASE "+db);}
  try {
   var source=(PGSimpleDataSource)local.createDataSource();source.setDatabaseName(db);
   try(var c=source.getConnection();var s=c.createStatement()) {c.setAutoCommit(false);for(String f:List.of("V001__hospital.sql","V002__schedules.sql","V003__experiments.sql"))try(var in=RealisticDatabaseAcceptance.class.getResourceAsStream("/db/migration/"+f)){s.execute(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));}c.commit();}
   var hospitals=new HospitalRepositoryJdbc(source);hospitals.saveWeek(RealisticHospitalDataset.create(MONDAY));
   var data=new HospitalDataService();data.connectToPostgres(new DatabaseConfig(source.getURL(),local.getUser(),local.getPassword()));
   check(data.loadWeekFromRepository(CODE,MONDAY),"load realistic week from PostgreSQL");
   check(data.getRequests().size()==150&&data.getPatients().size()==120&&data.getDoctors().size()==12&&data.getRooms().size()==8,"150 requests / 120 patients / 12 doctors / 8 rooms restored");
   check(data.confirmedAppointmentsByDay().stream().mapToInt(Integer::intValue).sum()==0,"data population alone creates no confirmed bookings");
   var baseline=run(data,"greedy.v1",20);feasible(data,baseline,"greedy constructs all 150 appointments from the structural starting timetable");
   var saved=data.saveCompletedRun("BASELINE");
   check(data.confirmedAppointmentsByDay().stream().mapToInt(Integer::intValue).sum()==0,"saving a candidate does not change confirmed chart counts");
   data.confirmCurrentCandidate();check(data.confirmedAppointmentsByDay().equals(List.of(28,34,26,32,30)),"confirmation updates SQL chart counts to 28 / 34 / 26 / 32 / 30");
   var registry=data.getOptimizerRegistry();
   for(String id:List.of("greedy.v1","hc.v1","sa.v1","tabu.v1","ga.v1","memetic.v1")){
    data.setCurrentResult(baseline);var result=run(data,id,2);feasible(data,result,id+" retains a complete feasible 150-request result from the common greedy warm start");
    var record=data.saveCompletedRun("ENGINE-"+id);data.loadSavedSchedule(record.stored());
    check(record.result().history().equals(data.getCurrentResult().history())&&record.result().evaluationCount()==data.getCurrentResult().evaluationCount(),id+" saves and reopens its execution history");
   }
   data.setCurrentResult(baseline);
   var sa=plan(data,"sa.v1",1);var ga=plan(data,"ga.v1",1);var events=new AtomicInteger();
   try(var manager=new DefaultRunManager(2,4)){
    var a=manager.submit(sa.optimizer(),sa::request,e->events.incrementAndGet());var b=manager.submit(ga.optimizer(),ga::request,e->events.incrementAndGet());
    feasible(data,a.result().toCompletableFuture().get(10,TimeUnit.SECONDS),"parallel simulated annealing completes");
    feasible(data,b.result().toCompletableFuture().get(10,TimeUnit.SECONDS),"parallel genetic algorithm completes");
    check(events.get()>0,"parallel progress events emitted");
   }
   data.setCurrentResult(baseline);run(data,"greedy.v1",20);
   var first=data.getCurrentSchedule().getAppointments().get(0);data.toggleLock(first.getRequest().getId());
   boolean blocked=false;try{data.moveAppointment(first.getRequest().getId(),first.getTimeSlot().getStart().plusMinutes(15),new DefaultFitnessEvaluator());}catch(IllegalStateException expected){blocked=true;}
   check(blocked,"locked appointment cannot be dragged");data.toggleLock(first.getRequest().getId());
   var pair=data.getCurrentSchedule().getAppointments().stream().filter(a->a.getRequest().getId()!=first.getRequest().getId()&&a.getDoctor().getId()==first.getDoctor().getId()).findFirst().orElseThrow();
   long originalConfirmation=confirmed(data);
   data.moveAppointment(pair.getRequest().getId(),first.getTimeSlot().getStart(),new DefaultFitnessEvaluator());
   check(data.getCurrentFitness().hardViolations()>0,"dragging an overlapping appointment immediately reports conflicts");
   blocked=false;try{data.confirmCurrentCandidate();}catch(IllegalStateException expected){blocked=true;}
   check(blocked&&confirmed(data)==originalConfirmation,"conflicting timetable cannot replace the confirmed version");
   var conflict=data.saveCompletedRun("CONFLICT");check(conflict.stored().status()==ScheduleSnapshot.Status.CANDIDATE,"conflicting result may still be saved for review");
   check(conflict.stored().snapshot().algorithm().code().equals("manual.v1"),"manual edits are identified as manual results");
   data.setCurrentResult(baseline);
   var doctor=data.getDoctors().stream().filter(d->d.id()==first.getDoctor().getId()).findFirst().orElseThrow();
   int day=first.getTimeSlot().getStart().getDayOfWeek().getValue()-1;var c=config("greedy.v1",20);
   var absence=data.rescheduleDoctorAbsence(doctor.code(),day,registry.create("greedy.v1",MONDAY,"{}"),c.parameters(),new DefaultFitnessEvaluator(),c.stoppingPolicy(),c);
   feasible(data,absence.result(),"doctor absence is repaired on the realistic 150-request week");
   data.saveCompletedRun("ABSENCE");data.confirmCurrentCandidate();
   var urgent=data.rescheduleUrgentArrival("Patient urgence test",data.getSpecialties().get(0).code(),15,0,registry.create("greedy.v1",MONDAY,"{}"),c.parameters(),new DefaultFitnessEvaluator(),c.stoppingPolicy(),c);
   feasible(data,urgent.result(),"urgent arrival produces a feasible 151-request timetable");
   var urgentRecord=data.saveCompletedRun("URGENT");data.loadSavedSchedule(urgentRecord.stored());data.confirmCurrentCandidate();
   check(data.getCurrentSchedule().getAppointments().size()==151,"urgent result survives save / reload / confirmation");
   var report=data.experimentService().compare(data.getCurrentWeek(),List.of(6),List.of(config("greedy.v1",1)),m->{},()->false,false);
   check(report.rows().size()==20&&report.rows().stream().allMatch(r->r.succeeded()),"20-seed experiment persists all completed runs");
   check(report.equals(data.experimentService().load(report.code())),"experiment rows and histories reopen identically");
   check(data.experimentService().savedStatistics(report.code()).get(0).runCount()==20,"SQL aggregates count all 20 experiment runs");
   Path output=Path.of("scheduler-app/target/realistic-test");Files.createDirectories(output);
   Files.writeString(output.resolve("checks.txt"),String.join("\n",checks)+"\n");
   System.out.println("REALISTIC DATABASE CHECKS COMPLETE: "+checks.size());
  }finally{try(var c=admin.getConnection();var s=c.createStatement()){s.executeUpdate("DROP DATABASE "+db);}}
 }
}
