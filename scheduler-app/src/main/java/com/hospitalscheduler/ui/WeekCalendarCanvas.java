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
import java.util.function.BiConsumer;
import java.util.function.Consumer;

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

    private static final String[] DAY_LABELS = {"Mon", "Tue", "Wed", "Thu", "Fri"};
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM", java.util.Locale.ENGLISH);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ENGLISH);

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
    private Set<Long> lockedRequestIds = Set.of();

    // Sélection & Glisser-Déposer (Drag-and-Drop)
    private Appointment selectedAppointment = null;
    private Appointment pressedAppointment = null;
    private double pressX = 0;
    private double pressY = 0;
    private boolean dragging = false;
    private LocalDateTime dragPreviewStart = null;
    private BiConsumer<Appointment, LocalDateTime> onAppointmentDropped;
    private Consumer<Appointment> onAppointmentSelected;

    public WeekCalendarCanvas() {
        setWidth(1120);
        setHeight(HEADER_HEIGHT + (END_HOUR - START_HOUR) * HOUR_HEIGHT + 24);
        setupMouseInteractions();
        draw();
    }

    public void setOnAppointmentDropped(BiConsumer<Appointment, LocalDateTime> handler) {
        this.onAppointmentDropped = handler;
    }

    public void setOnAppointmentSelected(Consumer<Appointment> handler) {
        this.onAppointmentSelected = handler;
    }

    public void setLockedRequestIds(Set<Long> lockedIds) {
        this.lockedRequestIds = (lockedIds != null) ? new HashSet<>(lockedIds) : Set.of();
        draw();
    }

    public Appointment getSelectedAppointment() {
        return selectedAppointment;
    }

    // [NOTE] Gère le survol (zoom), la sélection au clic et le glisser-déposer (drag-and-drop) sur la grille 15 min.
    private void setupMouseInteractions() {
        setOnMouseMoved(e -> {
            if (dragging) return;
            PlacedBlock found = findBlockAt(e.getX(), e.getY());
            if (found != hoveredBlock) {
                hoveredBlock = found;
                draw();
            }
        });
        setOnMouseExited(e -> {
            if (!dragging && hoveredBlock != null) {
                hoveredBlock = null;
                draw();
            }
        });
        setOnMousePressed(e -> {
            PlacedBlock found = findBlockAt(e.getX(), e.getY());
            pressedAppointment = (found != null) ? found.appointment : null;
            selectedAppointment = pressedAppointment;
            pressX = e.getX();
            pressY = e.getY();
            dragging = false;
            dragPreviewStart = null;
            if (onAppointmentSelected != null) {
                onAppointmentSelected.accept(selectedAppointment);
            }
            draw();
        });
        setOnMouseDragged(e -> {
            if (pressedAppointment == null) return;
            if (lockedRequestIds.contains(pressedAppointment.getRequest().getId())) {
                return; // Un rendez-vous verrouillé ne peut pas être déplacé
            }
            double dist = Math.hypot(e.getX() - pressX, e.getY() - pressY);
            if (!dragging && dist > 6.0) {
                dragging = true;
                hoveredBlock = null;
            }
            if (dragging) {
                LocalDateTime snapped = pixelToDateTime(e.getX(), e.getY());
                if (!Objects.equals(snapped, dragPreviewStart)) {
                    dragPreviewStart = snapped;
                    draw();
                }
            }
        });
        setOnMouseReleased(e -> {
            if (dragging && pressedAppointment != null && dragPreviewStart != null && onAppointmentDropped != null) {
                Appointment moved = pressedAppointment;
                LocalDateTime target = dragPreviewStart;
                dragging = false;
                dragPreviewStart = null;
                pressedAppointment = null;
                onAppointmentDropped.accept(moved, target);
                return;
            }
            dragging = false;
            dragPreviewStart = null;
            pressedAppointment = null;
            draw();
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
        if (this.schedule != schedule) {
            hoveredBlock = null;
            selectedAppointment = null;
            pressedAppointment = null;
            dragging = false;
            dragPreviewStart = null;
        }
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

        // 2. En-tête sobre gris clair + séparateur fin
        gc.setFill(Color.web("#F8FAFC"));
        gc.fillRect(0, 0, w, HEADER_HEIGHT);
        gc.setFill(Color.web("#CBD5E1"));
        gc.fillRect(0, HEADER_HEIGHT - 1.5, w, 1.5);

        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 12));
        gc.setFill(Color.web("#64748B"));
        gc.fillText("Time", 14, 27);

        gc.setFill(Color.web("#334155"));
        for (int day = 0; day < DAYS_COUNT; day++) {
            double x = dayToX(day);
            LocalDate date = weekStartMonday.plusDays(day);
            String label = DAY_LABELS[day] + " " + date.format(DATE_FMT);
            gc.fillText(label, x + dayColWidth / 2.0 - 32, 27);

            gc.setStroke(Color.web("#E2E8F0"));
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

        // 8. Aperçu fantôme pendant un glisser-déposer (Drag-and-Drop)
        if (dragging && pressedAppointment != null && dragPreviewStart != null) {
            drawDragPreview(gc, pressedAppointment, dragPreviewStart, dayColWidth);
        }

        // 9. Si un rendez-vous est survolé par la souris, le redessiner en grand au premier plan
        if (!dragging && hoveredBlock != null) {
            drawExpandedHoverCard(gc, hoveredBlock, lastViolatingIds.contains(hoveredBlock.appointment.getRequest().getId()));
        }
    }

    // [NOTE] Dessine un rectangle fantôme semi-transparent à l'emplacement cible lors du glisser-déposer.
    private void drawDragPreview(GraphicsContext gc, Appointment appt, LocalDateTime targetStart, double dayColWidth) {
        long dayIdx = ChronoUnit.DAYS.between(weekStartMonday, targetStart.toLocalDate());
        if (dayIdx < 0 || dayIdx >= DAYS_COUNT) return;
        double x = dayToX((int) dayIdx) + 4.0;
        double y = timeToY(targetStart.toLocalTime()) + 1.0;
        double w = dayColWidth - 8.0;
        double h = Math.max(22.0, (appt.getRequest().getDurationMinutes() / 60.0) * HOUR_HEIGHT - 2.0);

        gc.save();
        gc.setFill(Color.web("#0F766E", 0.14));
        gc.fillRoundRect(x, y, w, h, 6, 6);
        gc.setStroke(Color.web("#0F766E"));
        gc.setLineWidth(2.0);
        gc.setLineDashes(6, 4);
        gc.strokeRoundRect(x, y, w, h, 6, 6);
        gc.setLineDashes(0);
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 11));
        gc.setFill(Color.web("#0F766E"));
        gc.fillText("Drop at " + targetStart.format(TIME_FMT) + " — " + appt.getRequest().getPatient().getName(), x + 8, y + 16);
        gc.restore();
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
                ? Color.web("#DC2626")
                : Color.web(HospitalWeekMapper.urgencyColorHex(urgency));

        gc.save();
        DropShadow shadow = new DropShadow(16.0, 0.0, 6.0, Color.rgb(15, 23, 42, 0.25));
        gc.setEffect(shadow);
        gc.setFill(Color.web("#FFFFFF"));
        gc.fillRoundRect(cx, cy, cardW, cardH, 10, 10);
        gc.restore();

        // Bordure colorée + barre d'accent gauche
        gc.setStroke(accentColor);
        gc.setLineWidth(inConflict ? 2.8 : 2.0);
        gc.strokeRoundRect(cx, cy, cardW, cardH, 10, 10);

        gc.setFill(accentColor);
        gc.fillRoundRect(cx, cy, 6.0, cardH, 4, 4);

        // Badge urgence / conflit / verrou en haut à droite
        boolean isLocked = lockedRequestIds.contains(appt.getRequest().getId());
        String badgeText;
        if (inConflict) {
            badgeText = "! CONFLICT";
        } else if (isLocked) {
            badgeText = "LOCKED";
        } else if (urgency == 3) {
            badgeText = "URGENT";
        } else if (urgency == 2) {
            badgeText = "PRIORITY";
        } else {
            badgeText = "ROUTINE";
        }
        double badgeW = inConflict ? 70.0 : 64.0;
        Color badgeBg = inConflict ? Color.web("#DC2626")
                : (isLocked ? Color.web("#1E3A8A") : Color.web(HospitalWeekMapper.urgencyBgColorHex(urgency)));
        gc.setFill(badgeBg);
        gc.fillRoundRect(cx + cardW - badgeW - 8, cy + 8, badgeW, 18, 9, 9);
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 9.5));
        gc.setFill((inConflict || isLocked) ? Color.web("#FFFFFF") : accentColor);
        gc.fillText(badgeText, cx + cardW - badgeW - 1, cy + 20);

        // Détails complets lisibles sans troncature
        double tx = cx + 14.0;
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 12.5));
        gc.setFill(Color.web("#0F172A"));
        gc.fillText(truncate(appt.getRequest().getPatient().getName(), 24), tx, cy + 22);

        gc.setFont(Font.font("Segoe UI", FontWeight.SEMI_BOLD, 11));
        gc.setFill(Color.web("#0F766E"));
        String timeLine = slot.getStart().format(TIME_FMT) + " – " + slot.getEnd().format(TIME_FMT)
                + "  (" + appt.getRequest().getDurationMinutes() + " min)";
        gc.fillText(timeLine, tx, cy + 40);

        gc.setFont(Font.font("Segoe UI", FontWeight.NORMAL, 11));
        gc.setFill(Color.web("#334155"));
        gc.fillText("Specialty: " + appt.getRequest().getSpecialty(), tx, cy + 58);
        gc.fillText("Doctor: " + appt.getDoctor().getName(), tx, cy + 75);
        gc.fillText("Room: " + appt.getRoom().getName(), tx, cy + 92);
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
        boolean isLocked = lockedRequestIds.contains(appt.getRequest().getId());
        boolean isSelected = selectedAppointment != null
                && selectedAppointment.getRequest().getId() == appt.getRequest().getId();

        Color accentColor = inConflict
                ? Color.web("#DC2626")
                : Color.web(HospitalWeekMapper.urgencyColorHex(urgency));

        gc.setFill(Color.web(HospitalWeekMapper.urgencyBgColorHex(urgency)));
        if (inConflict) {
            gc.setStroke(Color.web("#DC2626"));
            gc.setLineWidth(2.6);
        } else if (isSelected) {
            gc.setStroke(Color.web("#0B63F6"));
            gc.setLineWidth(2.2);
        } else if (isLocked) {
            gc.setStroke(Color.web("#1E3A8A"));
            gc.setLineWidth(2.0);
        } else {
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

        // Ligne 1 : horaire + patient (avec ! si conflit ou [V] si verrouillé)
        gc.setFont(Font.font("Segoe UI", FontWeight.BOLD, 10));
        gc.setFill(inConflict ? Color.web("#991B1B") : Color.web("#0F172A"));
        String prefix = inConflict ? "! " : (isLocked ? "[V] " : "");
        String line1 = prefix + slot.getStart().format(TIME_FMT) + " " + appt.getRequest().getPatient().getName();
        gc.fillText(truncate(line1, maxChars), x + 7, y + 12);

        // Ligne 2 (si hauteur >= 30 px) : médecin + salle
        if (blockH >= 30) {
            gc.setFont(Font.font("Segoe UI", FontWeight.NORMAL, 9.5));
            gc.setFill(inConflict ? Color.web("#B91C1C") : Color.web("#475569"));
            String line2 = appt.getDoctor().getName() + " • " + appt.getRoom().getName();
            if (inConflict) {
                line2 = "! CONFLICT • " + line2;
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

        // Pastille ronde rouge "!" en haut à droite si la demande est en conflit
        if (inConflict && blockW >= 28 && blockH >= 16) {
            double r = 7.0;
            double bx = x + blockW - r * 2 - 3;
            double by = y + 2;
            gc.setFill(Color.web("#DC2626"));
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
            String label = (endMin - startMin <= 60) ? "Lunch break" : "Unavailable / absent";
            gc.fillText(label, x + 8, y + 16);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }
}
