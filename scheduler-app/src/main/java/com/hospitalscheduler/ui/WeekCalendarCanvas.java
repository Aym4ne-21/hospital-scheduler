package com.hospitalscheduler.ui;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.service.DemoInstanceFactory;
import com.hospitalscheduler.service.HospitalWeekMapper;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.DropShadow;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Calendrier hebdomadaire (Lundi-Vendredi, 08:00-18:00, grille de 15 minutes).
 * - Place côte à côte les rendez-vous simultanés (aucun chevauchement ni rendez-vous caché)
 * - Mapping explicite pixel <-> créneau (dayToX, timeToY, pixelToDateTime)
 * - Affiche les pauses/absences du médecin filtré, les couleurs d'urgence et les conflits en rouge
 * - Info-bulle au survol de chaque rendez-vous
 */
public final class WeekCalendarCanvas extends Canvas {

    public static final double TIME_COL_WIDTH = 72.0;
    public static final double HEADER_HEIGHT = 44.0;
    public static final double HOUR_HEIGHT = 80.0; // 1 heure = 80 px (20 px par créneau de 15 min)
    public static final int START_HOUR = 8;
    public static final int END_HOUR = 18;
    public static final int DAYS_COUNT = 5;

    private static final String[] DAY_LABELS = {"Lun", "Mar", "Mer", "Jeu", "Ven"};
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    /** Bloc rectangulaire calculé pour un rendez-vous (utilisé pour le dessin et le survol). */
    private static final class PlacedBlock {
        final Appointment appointment;
        final double x;
        final double y;
        final double width;
        final double height;

        PlacedBlock(Appointment appointment, double x, double y, double width, double height) {
            this.appointment = appointment;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    private LocalDate weekStartMonday = DemoInstanceFactory.defaultMonday();
    private OptimizationProblem problem;
    private Schedule schedule = new Schedule(List.of());
    private FitnessEvaluator evaluator = new DefaultFitnessEvaluator();

    private Long selectedDoctorId = null;
    private Long selectedRoomId = null;
    private boolean filterByDoctor = true;

    private final List<PlacedBlock> renderedBlocks = new ArrayList<>();
    private PlacedBlock hoveredBlock = null;
    private Set<Long> lastViolatingIds = Set.of();

    public WeekCalendarCanvas() {
        setWidth(1120);
        setHeight(HEADER_HEIGHT + (END_HOUR - START_HOUR) * HOUR_HEIGHT + 24);
        setupHoverZoom();
        draw();
    }

    // [NOTE] Agrandit automatiquement le rendez-vous survolé par la souris pour afficher toutes ses informations.
    private void setupHoverZoom() {
        setOnMouseMoved(e -> {
            PlacedBlock found = findBlockAt(e.getX(), e.getY());
            if (found != hoveredBlock) {
                hoveredBlock = found;
                draw();
            }
        });
        setOnMouseExited(e -> {
            if (hoveredBlock != null) {
                hoveredBlock = null;
                draw();
            }
        });
    }

    // [NOTE] Adapte la largeur du calendrier à l'espace disponible (ex: quand la barre latérale se replie).
    public void resizeWidth(double newWidth) {
        double target = Math.max(980.0, newWidth);
        if (Math.abs(getWidth() - target) > 2.0) {
            setWidth(target);
            hoveredBlock = null;
            draw();
        }
    }

    // ==================== MAPPING PIXEL <-> CRÉNEAU (J3-YO) ====================

    // [NOTE] Retourne la largeur en pixels d'une colonne jour (Lun..Ven) pour une largeur de canvas donnée.
    public static double computeDayColumnWidth(double canvasWidth) {
        return (canvasWidth - TIME_COL_WIDTH - 20.0) / DAYS_COUNT;
    }

    // [NOTE] Retourne la largeur en pixels d'une colonne jour (Lun..Ven).
    public double getDayColumnWidth() {
        return computeDayColumnWidth(getWidth());
    }

    // [NOTE] Convertit un indice de jour (0=Lundi .. 4=Vendredi) en coordonnée X (pixels).
    public static double dayToX(int dayIndex, double canvasWidth) {
        return TIME_COL_WIDTH + dayIndex * computeDayColumnWidth(canvasWidth);
    }

    // [NOTE] Convertit un indice de jour (0=Lundi .. 4=Vendredi) en coordonnée X (pixels).
    public double dayToX(int dayIndex) {
        return dayToX(dayIndex, getWidth());
    }

    // [NOTE] Convertit une heure locale (08:00 .. 18:00) en coordonnée Y (pixels).
    public static double timeToY(LocalTime time) {
        double minutesFromStart = (time.getHour() - START_HOUR) * 60.0 + time.getMinute();
        return HEADER_HEIGHT + (minutesFromStart / 60.0) * HOUR_HEIGHT;
    }

    // [NOTE] Convertit des coordonnées (x, y) en LocalDateTime aligné sur la grille de 15 min (null si hors grille).
    public static LocalDateTime pixelToDateTime(LocalDate weekStartMonday, double canvasWidth, double x, double y) {
        double dayColWidth = computeDayColumnWidth(canvasWidth);
        if (x < TIME_COL_WIDTH || x >= TIME_COL_WIDTH + DAYS_COUNT * dayColWidth) {
            return null;
        }
        double gridBottom = HEADER_HEIGHT + (END_HOUR - START_HOUR) * HOUR_HEIGHT;
        if (y < HEADER_HEIGHT || y >= gridBottom) {
            return null;
        }
        int dayIndex = (int) ((x - TIME_COL_WIDTH) / dayColWidth);
        if (dayIndex < 0 || dayIndex >= DAYS_COUNT) {
            return null;
        }
        double rawMinutes = ((y - HEADER_HEIGHT) / HOUR_HEIGHT) * 60.0;
        int snappedMinutes = ((int) (rawMinutes / 15.0)) * 15;
        int totalMinutes = START_HOUR * 60 + snappedMinutes;
        if (totalMinutes < START_HOUR * 60 || totalMinutes >= END_HOUR * 60) {
            return null;
        }
        LocalDate date = weekStartMonday.plusDays(dayIndex);
        LocalTime time = LocalTime.of(totalMinutes / 60, totalMinutes % 60);
        return LocalDateTime.of(date, time);
    }

    // [NOTE] Convertit des coordonnées souris (x, y) en LocalDateTime aligné sur la grille de 15 min (null si hors grille).
    public LocalDateTime pixelToDateTime(double x, double y) {
        return pixelToDateTime(this.weekStartMonday, getWidth(), x, y);
    }

    private PlacedBlock findBlockAt(double x, double y) {
        for (int i = renderedBlocks.size() - 1; i >= 0; i--) {
            PlacedBlock b = renderedBlocks.get(i);
            if (x >= b.x && x <= b.x + b.width && y >= b.y && y <= b.y + b.height) {
                return b;
            }
        }
        return null;
    }

    // [NOTE] Retourne le rendez-vous situé sous le curseur (x, y), ou null s'il n'y en a aucun.
    public Appointment findAppointmentAt(double x, double y) {
        PlacedBlock b = findBlockAt(x, y);
        return (b != null) ? b.appointment : null;
    }

    // ==================== CONTEXTE & FILTRES ====================

    // [NOTE] Reçoit la semaine, le problème, le planning et l'évaluateur de fitness puis redessine le calendrier.
    public void setWeekContext(
            LocalDate weekStartMonday,
            OptimizationProblem problem,
            Schedule schedule,
            FitnessEvaluator evaluator) {
        this.weekStartMonday = DemoInstanceFactory.ensureMonday(weekStartMonday);
        this.problem = problem;
        this.schedule = (schedule != null) ? schedule : new Schedule(List.of());
        if (evaluator != null) {
            this.evaluator = evaluator;
        }
        draw();
    }

    // [NOTE] Filtre l'affichage du calendrier sur un seul médecin (et affiche ses pauses/absences en gris).
    public void setFilterDoctor(Long doctorId) {
        this.selectedDoctorId = doctorId;
        this.selectedRoomId = null;
        this.filterByDoctor = true;
        draw();
    }

    // [NOTE] Filtre l'affichage du calendrier sur une seule salle.
    public void setFilterRoom(Long roomId) {
        this.selectedRoomId = roomId;
        this.selectedDoctorId = null;
        this.filterByDoctor = false;
        draw();
    }

    public void setViewAll() {
        this.selectedDoctorId = null;
        this.selectedRoomId = null;
        draw();
    }

    // [NOTE] Retourne les rendez-vous visibles selon le filtre actif (Global, Médecin ou Salle).
    public List<Appointment> getVisibleAppointments() {
        List<Appointment> visible = new ArrayList<>();
        for (Appointment appt : schedule.getAppointments()) {
            if (filterByDoctor && selectedDoctorId != null && appt.getDoctor().getId() != selectedDoctorId) {
                continue;
            }
            if (!filterByDoctor && selectedRoomId != null && appt.getRoom().getId() != selectedRoomId) {
                continue;
            }
            visible.add(appt);
        }
        return visible;
    }

    // ==================== DESSIN SANS CHEVAUCHEMENT ====================

    // [NOTE] Dessine la grille horaire, les absences/pauses et les consultations placées côte à côte si simultanées.
    public void draw() {
        GraphicsContext gc = getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        renderedBlocks.clear();

        // 1. Fond blanc
        gc.setFill(Color.web("#FFFFFF"));
        gc.fillRect(0, 0, w, h);

        double dayColWidth = getDayColumnWidth();
        int totalHours = END_HOUR - START_HOUR;

        // 2. En-tête bleu clair + barre d'accent
        gc.setFill(Color.web("#EFF6FF"));
        gc.fillRoundRect(0, 0, w, HEADER_HEIGHT, 8, 8);
        gc.setFill(Color.web("#0B63F6"));
        gc.fillRect(0, HEADER_HEIGHT - 2.5, w, 2.5);

        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 12));
        gc.setFill(Color.web("#64748B"));
        gc.fillText("Horaire", 14, 27);

        gc.setFill(Color.web("#0B63F6"));
        for (int day = 0; day < DAYS_COUNT; day++) {
            double x = dayToX(day);
            LocalDate date = weekStartMonday.plusDays(day);
            String label = DAY_LABELS[day] + " " + date.format(DATE_FMT);
            gc.fillText(label, x + dayColWidth / 2.0 - 32, 27);

            gc.setStroke(Color.web("#DBEAFE"));
            gc.setLineWidth(1.0);
            gc.strokeLine(x, 6, x, HEADER_HEIGHT - 6);
        }

        // 3. Grille des heures et demi-heures
        for (int i = 0; i <= totalHours; i++) {
            double y = HEADER_HEIGHT + i * HOUR_HEIGHT;
            int hour = START_HOUR + i;

            gc.setStroke(Color.web("#E2E8F0"));
            gc.setLineWidth(1.0);
            gc.strokeLine(TIME_COL_WIDTH, y, w - 10, y);

            if (i < totalHours) {
                gc.setFont(Font.font("Segoe UI", FontWeight.SEMI_BOLD, 11));
                gc.setFill(Color.web("#64748B"));
                gc.fillText(String.format("%02d:00", hour), 15, y + 14);

                double halfY = y + (HOUR_HEIGHT / 2.0);
                gc.setStroke(Color.web("#F1F5F9"));
                gc.strokeLine(TIME_COL_WIDTH, halfY, w - 10, halfY);
            }
        }

        // Séparateurs verticaux entre les jours
        for (int day = 0; day <= DAYS_COUNT; day++) {
            double x = dayToX(day);
            gc.setStroke(Color.web("#E2E8F0"));
            gc.setLineWidth(1.0);
            gc.strokeLine(x, HEADER_HEIGHT, x, HEADER_HEIGHT + totalHours * HOUR_HEIGHT);
        }

        // 4. Si filtre par médecin actif, dessiner ses plages indisponibles (pauses + absences)
        if (filterByDoctor && selectedDoctorId != null && problem != null) {
            for (Doctor doc : problem.getDoctors()) {
                if (doc.getId() == selectedDoctorId) {
                    drawUnavailableSlots(gc, doc, dayColWidth);
                    break;
                }
            }
        }

        // 5. Détecter les demandes en conflit via l'évaluateur de fitness officiel
        Set<Long> violatingIds = findViolatingRequestIds();
        this.lastViolatingIds = violatingIds;

        // 6. Regrouper les rendez-vous visibles par jour (0..4)
        List<List<Appointment>> byDay = new ArrayList<>();
        for (int d = 0; d < DAYS_COUNT; d++) {
            byDay.add(new ArrayList<>());
        }
        for (Appointment appt : getVisibleAppointments()) {
            long dayOffset = ChronoUnit.DAYS.between(weekStartMonday, appt.getTimeSlot().getStart().toLocalDate());
            if (dayOffset >= 0 && dayOffset < DAYS_COUNT) {
                byDay.get((int) dayOffset).add(appt);
            }
        }

        // 7. Pour chaque jour, calculer des sous-colonnes côte à côte (comme Google Calendar)
        for (int day = 0; day < DAYS_COUNT; day++) {
            List<Appointment> dayAppts = byDay.get(day);
            if (dayAppts.isEmpty()) continue;

            // Tri par heure de début croissante, puis durée décroissante
            dayAppts.sort(new Comparator<Appointment>() {
                @Override
                public int compare(Appointment a, Appointment b) {
                    int cmp = a.getTimeSlot().getStart().compareTo(b.getTimeSlot().getStart());
                    if (cmp != 0) return cmp;
                    return b.getTimeSlot().getEnd().compareTo(a.getTimeSlot().getEnd());
                }
            });

            // Découper en groupes (clusters) de rendez-vous qui se chevauchent dans le temps
            List<List<Appointment>> clusters = buildOverlapClusters(dayAppts);
            for (List<Appointment> cluster : clusters) {
                drawClusterSideBySide(gc, day, dayColWidth, cluster, violatingIds);
            }
        }

        // 8. Si un rendez-vous est survolé par la souris, le redessiner en grand au premier plan
        if (hoveredBlock != null) {
            drawExpandedHoverCard(gc, hoveredBlock, lastViolatingIds.contains(hoveredBlock.appointment.getRequest().getId()));
        }
    }

    // [NOTE] Dessine une version agrandie et ombrée du rendez-vous survolé afin que toutes ses données soient lisibles.
    private void drawExpandedHoverCard(GraphicsContext gc, PlacedBlock block, boolean inConflict) {
        Appointment appt = block.appointment;
        TimeSlot slot = appt.getTimeSlot();
        int urgency = appt.getRequest().getUrgency();

        double cardW = Math.max(block.width + 24.0, 260.0);
        double cardH = Math.max(block.height + 16.0, 108.0);

        // Centre l'agrandissement sur le bloc tout en restant dans les limites visibles du canvas
        double cx = block.x - (cardW - block.width) / 2.0;
        double cy = block.y - 6.0;
        if (cx < TIME_COL_WIDTH + 4.0) cx = TIME_COL_WIDTH + 4.0;
        if (cx + cardW > getWidth() - 10.0) cx = getWidth() - cardW - 10.0;
        if (cy < HEADER_HEIGHT + 4.0) cy = HEADER_HEIGHT + 4.0;
        if (cy + cardH > getHeight() - 8.0) cy = getHeight() - cardH - 8.0;

        Color accentColor = inConflict
                ? Color.web("#9333EA")
                : Color.web(HospitalWeekMapper.urgencyColorHex(urgency));

        gc.save();
        DropShadow shadow = new DropShadow(16.0, 0.0, 6.0, Color.rgb(15, 23, 42, 0.25));
        gc.setEffect(shadow);
        gc.setFill(Color.web("#FFFFFF"));
        gc.fillRoundRect(cx, cy, cardW, cardH, 10, 10);
        gc.restore();

        // Bordure colorée + barre d'accent gauche
        gc.setStroke(accentColor);
        gc.setLineWidth(2.0);
        gc.strokeRoundRect(cx, cy, cardW, cardH, 10, 10);

        gc.setFill(accentColor);
        gc.fillRoundRect(cx, cy, 6.0, cardH, 4, 4);

        // Badge urgence / conflit en haut à droite
        String badgeText;
        if (inConflict) {
            badgeText = "! CONFLIT";
        } else if (urgency == 3) {
            badgeText = "URGENT";
        } else if (urgency == 2) {
            badgeText = "PRIORITY";
        } else {
            badgeText = "ROUTINE";
        }
        double badgeW = inConflict ? 70.0 : 62.0;
        gc.setFill(inConflict ? Color.web("#9333EA") : Color.web(HospitalWeekMapper.urgencyBgColorHex(urgency)));
        gc.fillRoundRect(cx + cardW - badgeW - 8, cy + 8, badgeW, 18, 9, 9);
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 9.5));
        gc.setFill(inConflict ? Color.web("#FFFFFF") : accentColor);
        gc.fillText(badgeText, cx + cardW - badgeW - 1, cy + 20);

        // Détails complets lisibles sans troncature
        double tx = cx + 14.0;
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 12.5));
        gc.setFill(Color.web("#0F172A"));
        gc.fillText(truncate(appt.getRequest().getPatient().getName(), 24), tx, cy + 22);

        gc.setFont(Font.font("Segoe UI", FontWeight.SEMI_BOLD, 11));
        gc.setFill(Color.web("#0B63F6"));
        String timeLine = slot.getStart().format(TIME_FMT) + " – " + slot.getEnd().format(TIME_FMT)
                + "  (" + appt.getRequest().getDurationMinutes() + " min)";
        gc.fillText(timeLine, tx, cy + 40);

        gc.setFont(Font.font("Segoe UI", FontWeight.NORMAL, 11));
        gc.setFill(Color.web("#334155"));
        gc.fillText("Spécialité : " + appt.getRequest().getSpecialty(), tx, cy + 58);
        gc.fillText("Médecin : " + appt.getDoctor().getName(), tx, cy + 75);
        gc.fillText("Salle : " + appt.getRoom().getName(), tx, cy + 92);
    }

    // [NOTE] Regroupe les rendez-vous d'une journée qui se chevauchent dans le temps afin de les placer côte à côte.
    private List<List<Appointment>> buildOverlapClusters(List<Appointment> sortedDayAppts) {
        List<List<Appointment>> clusters = new ArrayList<>();
        List<Appointment> currentCluster = new ArrayList<>();
        LocalDateTime clusterMaxEnd = null;

        for (Appointment appt : sortedDayAppts) {
            LocalDateTime start = appt.getTimeSlot().getStart();
            LocalDateTime end = appt.getTimeSlot().getEnd();
            if (currentCluster.isEmpty()) {
                currentCluster.add(appt);
                clusterMaxEnd = end;
            } else if (start.isBefore(clusterMaxEnd)) {
                currentCluster.add(appt);
                if (end.isAfter(clusterMaxEnd)) {
                    clusterMaxEnd = end;
                }
            } else {
                clusters.add(currentCluster);
                currentCluster = new ArrayList<>();
                currentCluster.add(appt);
                clusterMaxEnd = end;
            }
        }
        if (!currentCluster.isEmpty()) {
            clusters.add(currentCluster);
        }
        return clusters;
    }

    // [NOTE] Attribue une sous-colonne libre à chaque rendez-vous d'un groupe simultané puis le dessine proprement.
    private void drawClusterSideBySide(
            GraphicsContext gc,
            int day,
            double dayColWidth,
            List<Appointment> cluster,
            Set<Long> violatingIds) {

        // Chaque sous-colonne mémorise l'heure de fin de son dernier rendez-vous
        List<LocalDateTime> columnEndTimes = new ArrayList<>();
        int[] assignedCol = new int[cluster.size()];

        for (int i = 0; i < cluster.size(); i++) {
            Appointment appt = cluster.get(i);
            LocalDateTime start = appt.getTimeSlot().getStart();
            LocalDateTime end = appt.getTimeSlot().getEnd();

            int placedCol = -1;
            for (int c = 0; c < columnEndTimes.size(); c++) {
                if (!start.isBefore(columnEndTimes.get(c))) {
                    placedCol = c;
                    columnEndTimes.set(c, end);
                    break;
                }
            }
            if (placedCol == -1) {
                placedCol = columnEndTimes.size();
                columnEndTimes.add(end);
            }
            assignedCol[i] = placedCol;
        }

        int totalCols = Math.max(1, columnEndTimes.size());
        double usableWidth = dayColWidth - 6.0;
        double subColWidth = usableWidth / totalCols;

        for (int i = 0; i < cluster.size(); i++) {
            Appointment appt = cluster.get(i);
            int col = assignedCol[i];
            TimeSlot slot = appt.getTimeSlot();

            double x = dayToX(day) + 3.0 + col * subColWidth;
            double y = timeToY(slot.getStart().toLocalTime()) + 1.0;
            double durationMin = Duration.between(slot.getStart(), slot.getEnd()).toMinutes();
            double blockW = Math.max(24.0, subColWidth - 2.5);
            double blockH = Math.max(17.0, (durationMin / 60.0) * HOUR_HEIGHT - 2.0);

            renderedBlocks.add(new PlacedBlock(appt, x, y, blockW, blockH));
            drawAppointmentBlock(gc, appt, x, y, blockW, blockH, violatingIds.contains(appt.getRequest().getId()));
        }
    }

    // [NOTE] Dessine une carte de rendez-vous avec clip interne pour éviter tout débordement de texte.
    private void drawAppointmentBlock(
            GraphicsContext gc,
            Appointment appt,
            double x, double y, double blockW, double blockH,
            boolean inConflict) {

        int urgency = appt.getRequest().getUrgency();
        Color accentColor = inConflict
                ? Color.web("#9333EA")
                : Color.web(HospitalWeekMapper.urgencyColorHex(urgency));

        if (inConflict) {
            gc.setFill(Color.web("#F3E8FF"));
            gc.setStroke(accentColor);
            gc.setLineWidth(2.0);
        } else {
            gc.setFill(Color.web(HospitalWeekMapper.urgencyBgColorHex(urgency)));
            gc.setStroke(Color.web("#CBD5E1"));
            gc.setLineWidth(1.0);
        }

        gc.fillRoundRect(x, y, blockW, blockH, 6, 6);
        gc.strokeRoundRect(x, y, blockW, blockH, 6, 6);

        // Barre d'accent gauche
        gc.setFill(accentColor);
        gc.fillRoundRect(x, y, 4.0, blockH, 3, 3);

        // Clip strict à l'intérieur de la carte : le texte ne déborde jamais sur le bloc voisin !
        gc.save();
        gc.beginPath();
        gc.rect(x + 5, y + 1, Math.max(0, blockW - 7), Math.max(0, blockH - 2));
        gc.clip();

        TimeSlot slot = appt.getTimeSlot();
        int maxChars = Math.max(6, (int) ((blockW - 10) / 5.8));

        // Ligne 1 : horaire + patient (avec ! si conflit)
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 10));
        gc.setFill(inConflict ? Color.web("#6B21A8") : Color.web("#0F172A"));
        String prefix = inConflict ? "! " : "";
        String line1 = prefix + slot.getStart().format(TIME_FMT) + " " + appt.getRequest().getPatient().getName();
        gc.fillText(truncate(line1, maxChars), x + 7, y + 12);

        // Ligne 2 (si hauteur >= 30 px) : médecin + salle
        if (blockH >= 30) {
            gc.setFont(Font.font("Segoe UI", FontWeight.NORMAL, 9.5));
            gc.setFill(inConflict ? Color.web("#7E22CE") : Color.web("#475569"));
            String line2 = appt.getDoctor().getName() + " • " + appt.getRoom().getName();
            if (inConflict) {
                line2 = "! CONFLIT • " + line2;
            }
            gc.fillText(truncate(line2, maxChars + 2), x + 7, y + 25);
        }

        // Ligne 3 (si hauteur >= 46 px) : spécialité + horaire fin
        if (blockH >= 46) {
            gc.setFont(Font.font("Segoe UI", FontWeight.NORMAL, 9));
            gc.setFill(Color.web("#64748B"));
            String line3 = appt.getRequest().getSpecialty() + " (" + slot.getStart().format(TIME_FMT)
                    + "-" + slot.getEnd().format(TIME_FMT) + ")";
            gc.fillText(truncate(line3, maxChars + 2), x + 7, y + 38);
        }

        gc.restore();

        // Pastille ronde "!" en haut à droite si la demande est en conflit
        if (inConflict && blockW >= 28 && blockH >= 16) {
            double r = 7.0;
            double bx = x + blockW - r * 2 - 3;
            double by = y + 2;
            gc.setFill(Color.web("#9333EA"));
            gc.fillOval(bx, by, r * 2, r * 2);
            gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 10));
            gc.setFill(Color.web("#FFFFFF"));
            gc.fillText("!", bx + 5.2, by + 10.5);
        }
    }

    // [NOTE] Récupère tous les IDs de demandes impliquées dans au moins une violation dure.
    private Set<Long> findViolatingRequestIds() {
        Set<Long> ids = new HashSet<>();
        if (problem == null || schedule == null || schedule.getAppointments().isEmpty()) {
            return ids;
        }
        FitnessBreakdown fit = evaluator.evaluate(problem, schedule);
        for (FitnessBreakdown.ViolationDetail detail : fit.violationDetails()) {
            ids.addAll(detail.requestIds());
        }
        return ids;
    }

    // [NOTE] Dessine en gris les plages indisponibles (pauses déjeuner + absences) du médecin filtré.
    private void drawUnavailableSlots(GraphicsContext gc, Doctor doc, double dayColWidth) {
        for (TimeSlot unavail : doc.getUnavailableSlots()) {
            long dayOffset = ChronoUnit.DAYS.between(weekStartMonday, unavail.getStart().toLocalDate());
            if (dayOffset < 0 || dayOffset >= DAYS_COUNT) continue;

            double startMin = Math.max(0, (unavail.getStart().getHour() - START_HOUR) * 60.0 + unavail.getStart().getMinute());
            double endMin = Math.min((END_HOUR - START_HOUR) * 60.0,
                    (unavail.getEnd().getHour() - START_HOUR) * 60.0 + unavail.getEnd().getMinute());
            if (endMin <= startMin) continue;

            double x = dayToX((int) dayOffset) + 2;
            double y = HEADER_HEIGHT + (startMin / 60.0) * HOUR_HEIGHT;
            double bw = dayColWidth - 4;
            double bh = ((endMin - startMin) / 60.0) * HOUR_HEIGHT;

            gc.setFill(Color.web("#E2E8F0", 0.75));
            gc.fillRect(x, y, bw, bh);
            gc.setStroke(Color.web("#94A3B8"));
            gc.setLineWidth(1.0);
            gc.strokeRect(x, y, bw, bh);

            gc.setFont(Font.font("Segoe UI", FontWeight.SEMI_BOLD, 10));
            gc.setFill(Color.web("#64748B"));
            String label = (endMin - startMin <= 60) ? "Pause déjeuner" : "Indisponible / Absence";
            gc.fillText(label, x + 8, y + 16);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }
}
