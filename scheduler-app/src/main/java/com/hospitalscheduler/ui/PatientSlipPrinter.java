package com.hospitalscheduler.ui;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.service.HospitalWeekMapper;
import javafx.geometry.Insets;
import javafx.print.PrinterJob;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * Utilitaire d'impression d'une fiche de rendez-vous patient via javafx.print (PrinterJob).
 */
public final class PatientSlipPrinter {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEEE dd/MM/yyyy");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    private PatientSlipPrinter() { }

    // [NOTE] Construit le reçu visuel (fiche patient) prêt à être imprimé par javafx.print.PrinterJob.
    public static Node buildPatientSlipNode(HospitalWeek.Hospital hospital, Appointment appointment, boolean locked) {
        Objects.requireNonNull(appointment, "appointment");

        VBox slip = new VBox(8);
        slip.setPadding(new Insets(24));
        slip.setPrefWidth(420);
        slip.setStyle("-fx-background-color: #FFFFFF; -fx-border-color: #CBD5E1; -fx-border-width: 1;");

        String hospName = (hospital != null) ? hospital.name() : "Hospital Scheduler";
        Label header = new Label(hospName);
        header.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #0B63F6;");

        Label sub = new Label("FICHE DE CONVOCATION — RENDEZ-VOUS PATIENT");
        sub.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: #475569;");

        String dateStr = appointment.getTimeSlot().getStart().format(DATE_FMT);
        String timeStr = appointment.getTimeSlot().getStart().format(TIME_FMT)
                + " – " + appointment.getTimeSlot().getEnd().format(TIME_FMT)
                + " (" + appointment.getRequest().getDurationMinutes() + " min)";
        String urgencyStr = HospitalWeekMapper.fromCoreUrgency(appointment.getRequest().getUrgency()).name();

        slip.getChildren().addAll(
                header,
                sub,
                new Separator(),
                infoLine("Patient :", appointment.getRequest().getPatient().getName()),
                infoLine("Spécialité :", appointment.getRequest().getSpecialty()),
                infoLine("Médecin :", appointment.getDoctor().getName()),
                infoLine("Salle :", appointment.getRoom().getName()),
                infoLine("Date :", dateStr),
                infoLine("Horaire :", timeStr),
                infoLine("Priorité :", urgencyStr),
                infoLine("Statut :", locked ? "Confirmé (Verrouillé)" : "Planifié"),
                new Separator(),
                footerNote()
        );
        return slip;
    }

    // [NOTE] Ouvre la boîte de dialogue d'impression système (javafx.print) et imprime la fiche patient.
    public static boolean printAppointmentSlip(
            Window ownerWindow,
            HospitalWeek.Hospital hospital,
            Appointment appointment,
            boolean locked) {

        PrinterJob job = PrinterJob.createPrinterJob();
        if (job == null) {
            return false;
        }
        boolean proceed = job.showPrintDialog(ownerWindow);
        if (!proceed) {
            return false;
        }
        Node slipNode = buildPatientSlipNode(hospital, appointment, locked);
        boolean printed = job.printPage(slipNode);
        if (printed) {
            job.endJob();
        }
        return printed;
    }

    private static Label infoLine(String key, String value) {
        Label lbl = new Label(key + " " + (value != null ? value : "—"));
        lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: #0F172A;");
        lbl.setWrapText(true);
        return lbl;
    }

    private static Label footerNote() {
        Label note = new Label("Merci de vous présenter 15 minutes avant l'heure de votre consultation.");
        note.setStyle("-fx-font-size: 10.5px; -fx-text-fill: #64748B;");
        note.setWrapText(true);
        return note;
    }
}
