package com.hospitalscheduler.service;

import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;
import java.time.*;
import java.util.*;

/** Reproducible synthetic outpatient data with varied constraints, for demonstrations and acceptance tests. */
public final class RealisticHospitalDataset {
    public static final String HOSPITAL_CODE = "HOSPITAL-ATLAS";
    public static final int REQUEST_COUNT = 150;
    public static final int PATIENT_COUNT = 120;
    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private RealisticHospitalDataset() { }

    public static HospitalWeek create(LocalDate monday) {
        HospitalWeek.requireMonday(monday);
        List<Department> departments = List.of(
                new Department(0,"ATLAS-GEN","Médecine générale"),
                new Department(0,"ATLAS-CARD","Cardiologie"),
                new Department(0,"ATLAS-PED","Pédiatrie"),
                new Department(0,"ATLAS-NEURO","Neurologie"));
        List<Specialty> specialties = List.of(
                new Specialty(0,"ATLAS-MED","ATLAS-GEN","Médecine générale"),
                new Specialty(0,"ATLAS-CARDIO","ATLAS-CARD","Cardiologie"),
                new Specialty(0,"ATLAS-PEDIA","ATLAS-PED","Pédiatrie"),
                new Specialty(0,"ATLAS-NEUROLOGIE","ATLAS-NEURO","Neurologie"));
        String[] names = {"Dr. Lina Benali","Dr. Adam El Mansouri","Dr. Salma Amrani",
                "Dr. Yassine Haddad","Dr. Mariam Alaoui","Dr. Omar Berrada",
                "Dr. Ines Chraibi","Dr. Sami Tazi","Dr. Nour Idrissi",
                "Dr. Rania Fassi","Dr. Anas Kabbaj","Dr. Hiba Naciri"};
        List<Doctor> doctors = new ArrayList<>();
        for (int i=0;i<12;i++) {
            int department=i/3, shift=i%3;
            int start=shift==0?8*60:shift==1?9*60:8*60+30;
            int end=shift==0?16*60:shift==1?17*60+30:17*60;
            int lunch=shift==0?12*60:shift==1?13*60:12*60+30;
            List<Window> hours=new ArrayList<>();List<DoctorBreak> breaks=new ArrayList<>();
            List<Absence> absences=new ArrayList<>();
            for(int day=0;day<5;day++) {
                hours.add(window(monday,day,start,end));
                breaks.add(new DoctorBreak(window(monday,day,lunch,lunch+(shift==2?45:60)),"Pause déjeuner"));
                if(shift==2 && day==department%5) absences.add(new Absence(window(monday,day,start,end),"Journée de formation"));
            }
            if(i==1)absences.add(new Absence(window(monday,2,10*60,11*60),"Réunion de service"));
            List<String> qualifications=i==4?List.of("ATLAS-CARDIO","ATLAS-MED"):List.of(specialties.get(department).code());
            doctors.add(new Doctor(0,String.format(Locale.ROOT,"ATLAS-DR-%02d",i+1),departments.get(department).code(),names[i],null,qualifications,hours,absences,breaks));
        }
        List<Equipment> equipment=List.of(new Equipment(0,"ATLAS-BP","Tensiomètre"),new Equipment(0,"ATLAS-ECG","Électrocardiographe"),
                new Equipment(0,"ATLAS-ECHO","Échographe"),new Equipment(0,"ATLAS-INFANT-SCALE","Pèse-bébé"),new Equipment(0,"ATLAS-EEG","Électroencéphalographe"));
        List<Room> rooms=new ArrayList<>();
        for(int i=0;i<8;i++) {
            int department=i/2;
            List<EquipmentQuantity> installed=new ArrayList<>();installed.add(new EquipmentQuantity("ATLAS-BP",1));
            if(department==1){installed.add(new EquipmentQuantity("ATLAS-ECG",1));if(i%2==0)installed.add(new EquipmentQuantity("ATLAS-ECHO",1));}
            if(department==2)installed.add(new EquipmentQuantity("ATLAS-INFANT-SCALE",1));
            if(department==3&&i%2==0)installed.add(new EquipmentQuantity("ATLAS-EEG",1));
            rooms.add(new Room(0,"ATLAS-ROOM-"+(i+1),departments.get(department).code(),i%2==0?"ATLAS-EXAM":"ATLAS-CONSULT",
                    (i%2==0?"Exploration ":"Consultation ")+specialties.get(department).name(),installed));
        }
        List<List<Window>> patientWindows=new ArrayList<>();List<List<Preference>> preferences=new ArrayList<>();
        for(int i=0;i<PATIENT_COUNT;i++){patientWindows.add(new ArrayList<>());preferences.add(new ArrayList<>());}
        List<Request> requests=new ArrayList<>();int index=0;
        int[] daily={28,34,26,32,30};
        for(int day=0;day<5;day++)for(int dailyIndex=0;dailyIndex<daily[day];dailyIndex++) {
            int i=index++, patient=i%PATIENT_COUNT, specialty=(i*7+i/5)%4;
            int start=i%4==0?9*60:i%4==1?14*60:9*60;
            int end=i%4==0?12*60:i%4==1?17*60:17*60;
            Window availability=window(monday,day,start,end);patientWindows.get(patient).add(availability);
            if(i%5==0)preferences.get(patient).add(new Preference(monday.plusDays(day).getDayOfWeek(),
                    LocalTime.of(i%4==1?14:10,i%4==1?30:0),LocalTime.of(i%4==1?16:11,30),1+i%2));
            int duration=specialty==3?(i%3==0?60:45):specialty==2?30:specialty==1?(i%3==0?45:30):(i%3==0?15:30);
            Urgency urgency=i%10==0?Urgency.URGENT:i%4==0?Urgency.PRIORITY:Urgency.ROUTINE;
            String requirement=specialty==1?(i%3==0?"ATLAS-ECHO":"ATLAS-ECG"):specialty==2?"ATLAS-INFANT-SCALE":specialty==3&&i%2==0?"ATLAS-EEG":"ATLAS-BP";
            requests.add(new Request(0,String.format(Locale.ROOT,"ATLAS-%s-REQ-%03d",monday,i+1),patientCode(patient),specialties.get(specialty).code(),null,duration,urgency,
                    monday.minusDays(7).atTime(8,30).atZone(ZONE).toInstant().plusSeconds(i*3600L),RequestStatus.OPEN,List.of(availability),List.of(new EquipmentQuantity(requirement,1))));
        }
        String[] first={"Amine","Sara","Youssef","Imane","Hamza","Aya","Mehdi","Salma","Omar","Lina","Anas","Hiba"};
        String[] last={"Benomar","El Fassi","Mansouri","Alaoui","Haddad","Amrani","Berrada","Naciri","Idrissi","Chraibi"};
        List<Patient> patients=new ArrayList<>();
        for(int i=0;i<PATIENT_COUNT;i++)patients.add(new Patient(0,patientCode(i),first[i%first.length]+" "+last[i/first.length],null,
                List.copyOf(new LinkedHashSet<>(patientWindows.get(i))),preferences.get(i)));
        return new HospitalWeek(new Hospital(0,HOSPITAL_CODE,"Centre hospitalier Atlas",ZONE),monday,departments,specialties,doctors,
                List.of(new RoomType(0,"ATLAS-CONSULT","Consultation"),new RoomType(0,"ATLAS-EXAM","Exploration fonctionnelle")),equipment,rooms,patients,requests);
    }
    private static String patientCode(int index){return String.format(Locale.ROOT,"ATLAS-PAT-%03d",index+1);}
    private static Window window(LocalDate monday,int day,int start,int end){
        LocalDate date=monday.plusDays(day);
        return new Window(date.atTime(start/60,start%60).atZone(ZONE).toInstant(),date.atTime(end/60,end%60).atZone(ZONE).toInstant());
    }
}
