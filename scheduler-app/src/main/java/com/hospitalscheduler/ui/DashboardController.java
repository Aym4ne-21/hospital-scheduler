package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.service.*;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Contrôleur principal du Tableau de Bord — Périmètre J1-YO + J2-YO :
 * - Navigation complète vers les 5 vues (Vue d'ensemble, Données & Demandes, et vues squelettes
 *   Optimisation / Planning / Expériences prêtes pour J3-YO et J8-YO).
 * - Connexion PostgreSQL (Ilyass) / Mode Mémoire, sélecteur Hôpital & Semaine, KPIs et graphiques réels.
 */
public final class DashboardController {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", java.util.Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_DATE_FMT = DateTimeFormatter.ofPattern("dd/MM", java.util.Locale.ENGLISH);
    private static final DateTimeFormatter WIN_FMT = DateTimeFormatter.ofPattern("EEE dd/MM HH:mm", java.util.Locale.ENGLISH);
    private static final String[] DAY_NAMES = {"Mon", "Tue", "Wed", "Thu", "Fri"};

    @FXML
    private BorderPane mainLayout;
    private final BorderPane contentShell = new BorderPane();
    private final HospitalDataService dataService;
    private boolean uiBuilt = false;

    // Sous-contrôleurs (Données, Optimisation, Exécutions en direct, Calendrier, Labo)
    private final DataManagementController dataManagementController;
    private final AlgorithmSettingsController algorithmSettingsController = new AlgorithmSettingsController();
    private final LiveRunController liveRunController;
    private final ExperimentLabController experimentLabController;
    private final WeekCalendarCanvas calendarCanvas = new WeekCalendarCanvas();

    // Vues principales
    private final VBox overviewView = new VBox(18);
    private final VBox settingsView = new VBox(14);
    private final VBox planningView = new VBox(16);

    // Contrôles Optimisation & Calendrier
    private final Label dragScoreBanner = new Label("Select an appointment, then drag it to change its time.");
    private final ComboBox<String> calendarDoctorCombo = new ComboBox<>();
    private final ComboBox<String> calendarRoomCombo = new ComboBox<>();
    private final ComboBox<ScheduleSnapshot.Stored> savedVersionsCombo = new ComboBox<>();
    private final Map<String, Long> doctorLabelToId = new LinkedHashMap<>();
    private final Map<String, Long> roomLabelToId = new LinkedHashMap<>();
    private boolean updatingCalendarCombos = false;

    // En-tête DB & Semaine
    private final Label dbModeBadge = new Label();
    private final TextField hospitalCodeField = new TextField();
    private final DatePicker mondayDatePicker = new DatePicker();
    private final Label feedbackBanner = new Label();

    // 4 Cartes KPI (données réelles J1–J2)
    private final Label kpiRequestsVal = new Label("0");
    private final Label kpiRequestsSub = new Label("0 OPEN");
    private final Label kpiResourcesVal = new Label("0 / 0");
    private final Label kpiResourcesSub = new Label("Doctors / rooms");
    private final Label kpiPatientsVal = new Label("0");
    private final Label kpiPatientsSub = new Label("Registered patients");
    private final Label kpiDatasetVal = new Label("—");
    private final Label kpiDatasetSub = new Label("Connection required");

    // Graphique Vue d'ensemble (répartition des demandes Lun-Ven)
    private final BarChart<String, Number> weeklyActivityChart;

    // Carte bleue Hero (Dataset actif)
    private final Label dataContextLabel = new Label("Connect to PostgreSQL to load hospital data");

    // Listes dynamiques Vue d'ensemble (Demandes + Équipe Médicale)
    private final VBox overviewRequestsContainer = new VBox(8);
    private final VBox overviewAlertsContainer = new VBox(8);
    private final VBox overviewDoctorsContainer = new VBox(8);

    // Navigation latérale (vues J1-YO)
    private final Button btnOverview = new Button("Overview");
    private final Button btnData = new Button("Hospital data");
    private final Button btnSettings = new Button("Optimization");
    private final Button btnCalendar = new Button("Timetable");
    private final Button btnExperiments = new Button("Experiments");

    public DashboardController() {
        this(new HospitalDataService());
    }

    public DashboardController(HospitalDataService dataService) {
        this.dataService = (dataService != null) ? dataService : new HospitalDataService();
        this.dataManagementController = new DataManagementController(this.dataService);
        this.liveRunController = new LiveRunController(
                this.dataService,
                this.algorithmSettingsController,
                () -> showView(planningView, btnCalendar),
                msg -> setFeedback(msg, false));
        this.experimentLabController = new ExperimentLabController(this.dataService, algorithmSettingsController);

        CategoryAxis xWeek = new CategoryAxis();
        NumberAxis yWeek = new NumberAxis();
        yWeek.setMinorTickVisible(false);
        yWeek.setTickUnit(1);
        yWeek.setTickLabelFormatter(new NumberAxis.DefaultFormatter(yWeek) {
            @Override public String toString(Number value) { return value.doubleValue() == Math.rint(value.doubleValue()) ? String.valueOf(value.intValue()) : ""; }
        });
        this.weeklyActivityChart = new BarChart<>(xWeek, yWeek);
        this.weeklyActivityChart.setAnimated(false);
        this.weeklyActivityChart.setLegendVisible(false);
        weeklyActivityChart.setCategoryGap(48);
        weeklyActivityChart.setVerticalGridLinesVisible(false);
        weeklyActivityChart.getStyleClass().add("confirmed-activity-chart");
        this.weeklyActivityChart.setPrefHeight(230);

        this.dataService.addStateListener(() -> {
            if (javafx.application.Platform.isFxApplicationThread()) refreshAllBindings();
            else javafx.application.Platform.runLater(this::refreshAllBindings);
        });
    }

    // [NOTE] Appelé automatiquement par FXMLLoader à l'ouverture de Dashboard.fxml pour construire et remplir l'interface.
    @FXML
    public void initialize() {
        if (mainLayout == null) {
            mainLayout = new BorderPane();
        }
        if (!uiBuilt) {
            buildUI();
            uiBuilt = true;
        }
        refreshAllBindings();
    }

    public BorderPane getRoot() {
        if (!uiBuilt) {
            initialize();
        }
        return mainLayout;
    }

    // [NOTE] Arrête les exécutions en arrière-plan lors de la fermeture de la fenêtre principale.
    public void shutdown() {
        liveRunController.shutdown();
        experimentLabController.shutdown();
    }

    // [NOTE] Assemble la structure principale : barre latérale fixe à gauche + contenu (topbar, vue active, pied de page) à droite.
    private void buildUI() {
        mainLayout.setStyle("-fx-background-color: #F5F7F6;");
        mainLayout.setLeft(buildSidebar());

        contentShell.setStyle("-fx-background-color: #F5F7F6;");
        contentShell.setTop(buildTopBar());

        buildOverviewView();
        buildSettingsView();
        buildPlanningView();

        HBox bottomBar = new HBox(12);
        bottomBar.setAlignment(Pos.CENTER_LEFT);
        bottomBar.setStyle("-fx-background-color: #FFFFFF; -fx-padding: 7 20; -fx-border-color: #E2E8F0; -fx-border-width: 1 0 0 0;");
        Label statusTxt = new Label("Hospital Scheduler");
        statusTxt.setStyle("-fx-text-fill: #64748B; -fx-font-size: 11px;");
        bottomBar.getChildren().addAll(statusTxt, feedbackBanner);
        contentShell.setBottom(bottomBar);

        mainLayout.setCenter(contentShell);
        showView(overviewView, btnOverview);
    }

    // ==================== SIDEBAR STATIQUE SIMPLE ====================

    private static final double SIDEBAR_WIDTH = 244.0;

    // [NOTE] Construit la barre de navigation latérale fixe (sans animation).
    private VBox buildSidebar() {
        VBox sidebar = new VBox(6);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(SIDEBAR_WIDTH);
        sidebar.setMinWidth(SIDEBAR_WIDTH);
        sidebar.setMaxWidth(SIDEBAR_WIDTH);

        HBox brandBox = new HBox(10);
        brandBox.setAlignment(Pos.CENTER_LEFT);
        brandBox.setPadding(new Insets(0, 4, 14, 4));

        StackPane logoBadge = UiIcons.kpiBadge(UiIcons.PLUS_CROSS, "#ECF3F1", "#0F766E", 32);
        VBox brandTexts = new VBox(1);
        Label brandTitle = new Label("Hospital Scheduler");
        brandTitle.getStyleClass().add("sidebar-brand-title");
        Label brandSub = new Label("Outpatient appointments");
        brandSub.getStyleClass().add("sidebar-brand-sub");
        brandTexts.getChildren().addAll(brandTitle, brandSub);
        brandBox.getChildren().addAll(logoBadge, brandTexts);

        Label menuLbl = new Label("NAVIGATION");
        menuLbl.getStyleClass().add("sidebar-section-label");

        configureNavButton(btnOverview, UiIcons.DASHBOARD);
        configureNavButton(btnData, UiIcons.CLIPBOARD);
        configureNavButton(btnSettings, UiIcons.SLIDERS);
        configureNavButton(btnCalendar, UiIcons.CALENDAR);
        configureNavButton(btnExperiments, UiIcons.LAB);

        btnOverview.setOnAction(e -> showView(overviewView, btnOverview));
        btnData.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));
        btnSettings.setOnAction(e -> showView(settingsView, btnSettings));
        btnCalendar.setOnAction(e -> showView(planningView, btnCalendar));
        btnExperiments.setOnAction(e -> showView(experimentLabController.getRoot(), btnExperiments));

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        sidebar.getChildren().addAll(
                brandBox, menuLbl,
                btnOverview, btnData, btnSettings, btnCalendar, btnExperiments,
                spacer
        );
        return sidebar;
    }

    private void configureNavButton(Button btn, String svgIcon) {
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setUserData(svgIcon);
        btn.getStyleClass().add("nav-btn");
        btn.setGraphic(UiIcons.icon(svgIcon, 15, "#64748B"));
    }

    // [NOTE] Change la vue affichée au centre et met en surbrillance l'élément actif dans la barre latérale.
    private void showView(Node view, Button activeBtn) {
        ScrollPane sp = new ScrollPane(view);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("app-scroll");
        contentShell.setCenter(sp);

        for (Button b : List.of(btnOverview, btnData, btnSettings, btnCalendar, btnExperiments)) {
            b.getStyleClass().removeAll("nav-btn", "nav-btn-active");
            String svg = (String) b.getUserData();
            if (b == activeBtn) {
                b.getStyleClass().add("nav-btn-active");
                b.setGraphic(UiIcons.icon(svg, 15, "#0F766E"));
            } else {
                b.getStyleClass().add("nav-btn");
                b.setGraphic(UiIcons.icon(svg, 15, "#64748B"));
            }
        }
    }

    // ==================== TOP BAR BLANCHE ÉPURÉE ====================

    // [NOTE] Construit la barre supérieure blanche (+ Nouvelle Demande, sélecteur Hôpital/Semaine, badge et bouton PostgreSQL).
    private HBox buildTopBar() {
        HBox topBar = new HBox(12);
        topBar.getStyleClass().add("topbar");
        topBar.setAlignment(Pos.CENTER_LEFT);

        Button quickAddBtn = new Button("+ New request");
        quickAddBtn.getStyleClass().add("btn-teal");
        quickAddBtn.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));

        HBox weekPill = new HBox(8);
        weekPill.getStyleClass().add("week-pill");
        weekPill.setAlignment(Pos.CENTER_LEFT);

        hospitalCodeField.setPrefWidth(105);
        hospitalCodeField.setPromptText("Hospital");

        mondayDatePicker.setPrefWidth(128);
        mondayDatePicker.setOnAction(e -> {
            if (mondayDatePicker.getValue() != null) {
                mondayDatePicker.setValue(DemoInstanceFactory.ensureMonday(mondayDatePicker.getValue()));
            }
        });

        Button loadWeekBtn = new Button("Load");
        loadWeekBtn.getStyleClass().add("btn-soft");
        loadWeekBtn.setOnAction(e -> handleLoadWeek());

        Button saveWeekBtn = new Button("Save");
        saveWeekBtn.getStyleClass().add("btn-primary");
        saveWeekBtn.setOnAction(e -> handleSaveWeek());

        Label hospLbl = new Label("Hospital");
        hospLbl.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: #64748B;");
        Label monLbl = new Label("Week");
        monLbl.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: #64748B;");

        weekPill.getChildren().addAll(hospLbl, hospitalCodeField, monLbl, mondayDatePicker, loadWeekBtn, saveWeekBtn);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button dbConnectBtn = new Button("PostgreSQL");
        dbConnectBtn.getStyleClass().add("btn-soft");
        dbConnectBtn.setGraphic(UiIcons.icon(UiIcons.DATABASE, 14, "#334155"));
        dbConnectBtn.setOnAction(e -> showDatabaseDialog());

        topBar.getChildren().addAll(quickAddBtn, weekPill, spacer, dbModeBadge, dbConnectBtn);
        return topBar;
    }

    // ==================== VUE 1 : VUE D'ENSEMBLE ====================

    // [NOTE] Construit la Vue d'ensemble J1–J2 : 4 KPIs réels, graphique Lun-Ven + carte bleue Dataset, listes Demandes & Équipe.
    private void buildOverviewView() {
        overviewView.setPadding(new Insets(22, 26, 26, 26));

        HBox kpiRow = new HBox(16);
        kpiRow.getChildren().addAll(
                createModernKpiCard("Appointment requests", kpiRequestsVal, kpiRequestsSub, UiIcons.CLIPBOARD, "#0B63F6"),
                createModernKpiCard("Doctors and rooms", kpiResourcesVal, kpiResourcesSub, UiIcons.DOCTOR, "#14B8A6"),
                createModernKpiCard("Patients", kpiPatientsVal, kpiPatientsSub, UiIcons.CHECK_CIRCLE, "#7C3AED"),
                createModernKpiCard("Timetable quality", kpiDatasetVal, kpiDatasetSub, UiIcons.PULSE, "#F59E0B")
        );

        HBox middleRow = new HBox(18);
        middleRow.setAlignment(Pos.TOP_LEFT);

        VBox chartCard = buildOverviewChartCard();
        HBox.setHgrow(chartCard, Priority.ALWAYS);

        middleRow.getChildren().add(chartCard);

        HBox bottomRow = new HBox(18);
        bottomRow.setAlignment(Pos.TOP_LEFT);

        VBox requestsCard = buildOverviewRequestsCard();
        HBox.setHgrow(requestsCard, Priority.ALWAYS);

        VBox rightCard = buildOverviewDoctorsCard();
        HBox.setHgrow(rightCard, Priority.ALWAYS);

        bottomRow.getChildren().addAll(requestsCard, rightCard);

        Label heading = new Label("Dashboard");
        heading.getStyleClass().add("page-title");
        Label subtitle = new Label("Manage appointments, check resources and plan the week.");
        subtitle.getStyleClass().add("page-subtitle");
        overviewView.getChildren().addAll(new VBox(5, heading, subtitle, dataContextLabel), kpiRow, middleRow, bottomRow);
    }

    private HBox createModernKpiCard(String title, Label valLabel, Label subLabel, String iconSvg, String badgeHex) {
        HBox card = new HBox(10);
        card.getStyleClass().add("kpi-card");
        card.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(card, Priority.ALWAYS);

        valLabel.getStyleClass().add("kpi-value");
        Label titleLbl = new Label(title);
        titleLbl.getStyleClass().add("kpi-title");
        subLabel.getStyleClass().add("kpi-sub");

        VBox texts = new VBox(2, titleLbl, valLabel, subLabel);
        card.getChildren().add(texts);
        return card;
    }

    private VBox buildOverviewChartCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(16, 18, 12, 18));

        VBox titles = new VBox(2);
        Label cTitle = new Label("Confirmed appointments by day");
        cTitle.getStyleClass().add("card-title");
        Label cSub = new Label("Confirmed bookings stored in PostgreSQL for the selected week.");
        cSub.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #64748B;");
        titles.getChildren().addAll(cTitle, cSub);

        card.getChildren().addAll(titles, weeklyActivityChart);
        return card;
    }

    private VBox buildOverviewRequestsCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(18, 20, 18, 20));

        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Appointment requests");
        title.getStyleClass().add("card-title");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button seeAllBtn = new Button("View all →");
        seeAllBtn.getStyleClass().add("btn-ghost-link");
        seeAllBtn.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));
        header.getChildren().addAll(title, sp, seeAllBtn);

        card.getChildren().addAll(header, overviewRequestsContainer);
        return card;
    }

    private VBox buildOverviewDoctorsCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(18, 20, 18, 20));

        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Medical team and availability");
        title.getStyleClass().add("card-title");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button seeDocsBtn = new Button("Details →");
        seeDocsBtn.getStyleClass().add("btn-ghost-link");
        seeDocsBtn.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));
        header.getChildren().addAll(title, sp, seeDocsBtn);

        card.getChildren().addAll(header, overviewAlertsContainer, overviewDoctorsContainer);
        return card;
    }

    // ==================== VUE 3 : OPTIMISATION ====================

    // [NOTE] Construit l'écran Optimisation : paramètres des algorithmes + panneau Live Runs (LineChart, course parallèle, Pause/Resume/Stop).
    private void buildSettingsView() {
        settingsView.getChildren().addAll(
                algorithmSettingsController.getRoot(),
                liveRunController.getRoot());
    }

    // ==================== VUE 4 : PLANNING & CALENDRIER ====================

    // [NOTE] Construit l'écran Planning & Calendrier : filtres (Global/Médecin/Salle), légende, sauvegarde candidats et WeekCalendarCanvas.
    private void buildPlanningView() {
        planningView.setPadding(new Insets(20, 26, 26, 26));

        VBox headerBox = new VBox(3);
        Label title = new Label("Weekly timetable");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("View appointments, filter by doctor or room, and save or load a timetable.");
        subtitle.getStyleClass().add("page-subtitle");
        headerBox.getChildren().addAll(title, subtitle);

        // Barre d'actions + versions sauvegardées
        VBox toolbarCard = new VBox(12);
        toolbarCard.getStyleClass().add("card");
        toolbarCard.setPadding(new Insets(16, 18, 16, 18));

        Button runBtn = new Button("Run optimization");
        runBtn.getStyleClass().add("btn-primary");
        runBtn.setOnAction(e -> handleRunOptimization());

        Button saveCandBtn = new Button("Save candidate");
        saveCandBtn.getStyleClass().add("btn-success");
        saveCandBtn.setOnAction(e -> handleSaveCandidate());
        Button confirmBtn = new Button("Confirm timetable");
        confirmBtn.getStyleClass().add("btn-primary");
        confirmBtn.setOnAction(e -> handleConfirmCandidate());

        savedVersionsCombo.setPromptText("Choose a saved schedule...");
        savedVersionsCombo.setPrefWidth(430);
        savedVersionsCombo.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(ScheduleSnapshot.Stored version) {
                if (version == null) return "";
                String name = version.snapshot().algorithm().code().equals("manual.v1")
                        ? "Manual edit" : version.snapshot().algorithm().name();
                return name + " · " + version.createdAt().atZone(dataService.getCurrentWeek().hospital().timeZone())
                        .format(DateTimeFormatter.ofPattern("dd MMM HH:mm:ss", Locale.ENGLISH))
                        + " · " + version.status() + " · #" + version.id();
            }
            @Override public ScheduleSnapshot.Stored fromString(String value) { return null; }
        });
        savedVersionsCombo.setId("saved-schedules");

        Button loadCandBtn = new Button("Load schedule");
        loadCandBtn.setId("load-schedule");
        loadCandBtn.getStyleClass().add("btn-soft");
        loadCandBtn.setOnAction(e -> handleLoadCandidate());

        FlowPane actionRow = new FlowPane(10, 8);
        actionRow.setAlignment(Pos.CENTER_LEFT);
        actionRow.getChildren().addAll(runBtn, saveCandBtn, confirmBtn, new Label("Saved schedules:"), savedVersionsCombo, loadCandBtn);

        // Barre de filtres + légende
        Button allBtn = new Button("Show all");
        allBtn.getStyleClass().add("btn-soft");
        allBtn.setOnAction(e -> {
            updatingCalendarCombos = true;
            calendarDoctorCombo.getSelectionModel().clearSelection();
            calendarRoomCombo.getSelectionModel().clearSelection();
            updatingCalendarCombos = false;
            calendarCanvas.setViewAll();
        });

        calendarDoctorCombo.setPromptText("Filter by doctor...");
        calendarDoctorCombo.setPrefWidth(210);
        calendarDoctorCombo.setOnAction(e -> {
            if (updatingCalendarCombos) return;
            String sel = calendarDoctorCombo.getValue();
            if (sel != null && doctorLabelToId.containsKey(sel)) {
                updatingCalendarCombos = true;
                calendarRoomCombo.getSelectionModel().clearSelection();
                updatingCalendarCombos = false;
                calendarCanvas.setFilterDoctor(doctorLabelToId.get(sel));
            }
        });

        calendarRoomCombo.setPromptText("Filter by room...");
        calendarRoomCombo.setPrefWidth(210);
        calendarRoomCombo.setOnAction(e -> {
            if (updatingCalendarCombos) return;
            String sel = calendarRoomCombo.getValue();
            if (sel != null && roomLabelToId.containsKey(sel)) {
                updatingCalendarCombos = true;
                calendarDoctorCombo.getSelectionModel().clearSelection();
                updatingCalendarCombos = false;
                calendarCanvas.setFilterRoom(roomLabelToId.get(sel));
            }
        });

        FlowPane filterRow = new FlowPane(10, 8);
        filterRow.setAlignment(Pos.CENTER_LEFT);
        filterRow.getChildren().addAll(
                allBtn,
                new Label("Doctor:"), calendarDoctorCombo,
                new Label("Room:"), calendarRoomCombo
        );

        HBox legendRow = new HBox(10);
        legendRow.setAlignment(Pos.CENTER_LEFT);
        legendRow.getChildren().addAll(
                createLegendPill("URGENT", "badge-urgent"),
                createLegendPill("PRIORITY", "badge-priority"),
                createLegendPill("ROUTINE", "badge-routine"),
                createLegendPill("! CONFLICT (red border)", "badge-urgent")
        );

        // Barre Démo Staff : Verrouillage, Absence Médecin, Arrivée Urgente, Impression Fiche Patient
        Button lockToggleBtn = new Button("Lock / unlock");
        lockToggleBtn.getStyleClass().add("btn-soft");
        lockToggleBtn.setOnAction(e -> handleToggleLockSelected());

        Button printSlipBtn = new Button("Print appointment slip");
        printSlipBtn.getStyleClass().add("btn-teal");
        printSlipBtn.setOnAction(e -> handlePrintSelectedSlip());

        FlowPane staffDemoRow = new FlowPane(10, 8, lockToggleBtn, printSlipBtn);
        staffDemoRow.setAlignment(Pos.CENTER_LEFT);

        dragScoreBanner.setWrapText(true);
        dragScoreBanner.setStyle("-fx-font-size: 12px; -fx-text-fill: #334155; -fx-background-color: #F8FAFC; -fx-border-color: #E2E8F0; -fx-border-radius: 5px; -fx-padding: 7 10; -fx-background-radius: 5px;");

        toolbarCard.getChildren().addAll(actionRow, filterRow, staffDemoRow, legendRow, dragScoreBanner);

        // Branchement Glisser-Déposer (Drag-and-Drop) et sélection sur le calendrier
        calendarCanvas.setOnAppointmentSelected(appt -> {
            if (appt != null) {
                boolean locked = dataService.isLocked(appt.getRequest().getId());
                dragScoreBanner.setText("Selected: " + appt.getRequest().getPatient().getName()
                        + " (" + appt.getDoctor().getName() + " • " + appt.getRoom().getName() + ") "
                        + (locked ? "[LOCKED]" : "[Drag to move]"));
            }
        });
        calendarCanvas.setOnAppointmentDropped((appt, targetStart) -> handleAppointmentDrop(appt, targetStart));

        // Carte calendrier
        VBox calCard = new VBox(10);
        calCard.getStyleClass().add("card");
        calCard.setPadding(new Insets(14));
        ScrollPane calScroll = new ScrollPane(calendarCanvas);
        calScroll.setFitToWidth(false);
        calScroll.setPrefHeight(620);
        calScroll.setStyle("-fx-background-color: transparent;");
        calScroll.viewportBoundsProperty().addListener((obs, oldB, newB) -> {
            if (newB != null && newB.getWidth() > 0) {
                calendarCanvas.resizeWidth(newB.getWidth() - 12.0);
            }
        });
        calCard.getChildren().add(calScroll);

        planningView.getChildren().addAll(headerBox, toolbarCard, calCard);
    }

    private Label createLegendPill(String text, String styleClass) {
        Label pill = new Label(text);
        pill.getStyleClass().add(styleClass);
        return pill;
    }

    // [NOTE] Lance l'optimisation de façon asynchrone via DefaultOptimizationService + DefaultRunManager (LiveRunController).
    private void handleRunOptimization() {
        showView(settingsView, btnSettings);
        liveRunController.triggerSingleRun();
    }

    // [NOTE] Sauvegarde le planning optimisé courant dans le repository actif (PostgreSQL ou Mémoire).
    private void handleConfirmCandidate() {
        try {
            var stored = dataService.confirmCurrentCandidate();
            setFeedback("Timetable confirmed: " + stored.snapshot().code(), false);
        } catch (RuntimeException error) {
            showAlert(Alert.AlertType.ERROR, "Could not confirm timetable", error.getMessage());
        }
    }

    private void handleSaveCandidate() {
        if (dataService.getCurrentResult() == null) {
            showAlert(Alert.AlertType.INFORMATION, "No timetable", "Run an algorithm before saving a candidate.");
            return;
        }
        try {
            String code = "SCH-" + java.util.UUID.randomUUID();
            dataService.saveCompletedRun(code);
            setFeedback("Candidate saved: " + code, false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Could not save", ex.getMessage());
            setFeedback("Could not save candidate: " + ex.getMessage(), true);
        }
    }

    // [NOTE] Recharge la version candidate sélectionnée dans la liste déroulante pour l'afficher sur le calendrier.
    private void handleLoadCandidate() {
        var selected = savedVersionsCombo.getValue();
        if (selected == null) {
            setFeedback("Select a saved schedule first.", true);
            return;
        }
        try {
            // Ignore queued progress/completion events from the previous run before replacing its timetable.
            liveRunController.cancelForScheduleChange();
            dataService.loadSavedSchedule(selected);
            refreshCalendarView(dataService.getCurrentWeek());
            String message = "Loaded schedule #" + selected.id() + " · "
                    + dataService.getCurrentSchedule().getAppointments().size() + " appointments · "
                    + dataService.getCurrentFitness().hardViolations() + " conflicts";
            dragScoreBanner.setText(message);
            setFeedback(message, false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Could not load schedule", ex.getMessage());
            setFeedback("Could not load schedule: " + ex.getMessage(), true);
        }
    }

    // ==================== DÉMO STAFF : DRAG-AND-DROP, VERROUS, IMPRÉVUS & IMPRESSION ====================

    // [NOTE] Gère le dépôt d'un rendez-vous déplacé sur le calendrier et affiche immédiatement le score avant/après.
    private void handleAppointmentDrop(com.hospitalscheduler.model.Appointment appt, LocalDateTime targetStart) {
        try {
            FitnessEvaluator evaluator = algorithmSettingsController.buildFitnessEvaluator();
            HospitalDataService.MoveOutcome outcome =
                    dataService.moveAppointment(appt.getRequest().getId(), targetStart, evaluator);
            if (!outcome.moved()) return;

            FitnessBreakdown before = outcome.before();
            FitnessBreakdown after = outcome.after();
            String msg = String.format(
                    Locale.US,
                    "Moved %s → %s | Conflicts: %d → %d | Cost: %.2f → %.2f",
                    appt.getRequest().getPatient().getName(),
                    targetStart.format(WIN_FMT),
                    before.hardViolations(), after.hardViolations(),
                    before.softCost(), after.softCost());
            dragScoreBanner.setText(msg);
            setFeedback(msg, after.hardViolations() > 0);
        } catch (RuntimeException ex) {
            dragScoreBanner.setText("Could not move appointment: " + ex.getMessage());
            setFeedback(ex.getMessage(), true);
        }
    }

    // [NOTE] Verrouille ou déverrouille le rendez-vous actuellement sélectionné dans le calendrier.
    private void handleToggleLockSelected() {
        com.hospitalscheduler.model.Appointment sel = calendarCanvas.getSelectedAppointment();
        if (sel == null) {
            showAlert(Alert.AlertType.INFORMATION, "No appointment selected",
                    "Select an appointment in the timetable to lock or unlock it.");
            return;
        }
        boolean nowLocked = dataService.toggleLock(sel.getRequest().getId());
        String state = nowLocked ? "locked (kept in place during optimization)" : "unlocked";
        String msg = "Appointment for " + sel.getRequest().getPatient().getName() + " " + state + ".";
        dragScoreBanner.setText(msg);
        setFeedback(msg, false);
    }

    private void handlePrintSelectedSlip() {
        com.hospitalscheduler.model.Appointment sel = calendarCanvas.getSelectedAppointment();
        if (sel == null) {
            showAlert(Alert.AlertType.INFORMATION, "No appointment selected",
                    "Select an appointment in the timetable to print its slip.");
            return;
        }
        boolean locked = dataService.isLocked(sel.getRequest().getId());
        boolean printed = PatientSlipPrinter.printAppointmentSlip(
                mainLayout.getScene() != null ? mainLayout.getScene().getWindow() : null,
                dataService.getCurrentWeek().hospital(),
                sel,
                locked);
        if (printed) {
            setFeedback("Appointment slip sent to printer: " + sel.getRequest().getPatient().getName(), false);
        } else {
            setFeedback("Printing cancelled or no printer available.", false);
        }
    }

    // ==================== ACTIONS PERSISTANCE (J2-YO) ====================

    // [NOTE] Ouvre la fenêtre de connexion PostgreSQL (URL JDBC, user, password) ou bascule en Mode Mémoire.
    public void connectOnStartup() {
        try { connectDatabase(new DatabaseProfiles().startup(), null); }
        catch(RuntimeException error) { setFeedback("Configure a PostgreSQL connection: " + error.getMessage(), true); }
    }

    private void connectDatabase(DatabaseConfig config, DatabaseProfiles.Profile profile) {
        setFeedback("Connecting to " + config.displayName() + "…", false);
        var task = new javafx.concurrent.Task<Void>() {
            @Override protected Void call() throws Exception { dataService.connectToPostgres(config); return null; }
        };
        task.setOnSucceeded(e -> {
            try { if(profile != null) new DatabaseProfiles().save(profile,config); }
            catch(java.io.IOException error) { setFeedback("Connected, but could not save the connection profile.",true); return; }
            refreshAllBindings();
            setFeedback("Connected to " + config.displayName() + ". Data loaded from the database.", false);
        });
        task.setOnFailed(e -> setFeedback("Connection failed. Check the PostgreSQL profile: " + task.getException().getMessage(),true));
        Thread worker = new Thread(task,"database-connection");worker.setDaemon(true);worker.start();
    }

    private void showDatabaseDialog() {
        var profiles = new DatabaseProfiles();
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Database");
        dialog.setHeaderText("Choose local PostgreSQL or Supabase. Each profile keeps its connection settings.");
        ButtonType connect = new ButtonType("Connect",ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(connect,ButtonType.CANCEL);
        ComboBox<DatabaseProfiles.Profile> choice = new ComboBox<>();
        choice.getItems().setAll(DatabaseProfiles.Profile.values());choice.setValue(profiles.active());
        TextField url = new TextField();url.setPrefWidth(520);
        TextField user = new TextField();PasswordField password = new PasswordField();
        Runnable fill = () -> {
            var config=profiles.config(choice.getValue());
            url.setText(choice.getValue()==DatabaseProfiles.Profile.SUPABASE&&!profiles.configured(choice.getValue())?"":config.getJdbcUrl());
            user.setText(choice.getValue()==DatabaseProfiles.Profile.SUPABASE&&!profiles.configured(choice.getValue())?"postgres":config.getUser());
            password.setText(config.getPassword());
            url.setPromptText("jdbc:postgresql://host:5432/postgres");
        };
        choice.setOnAction(e->fill.run());fill.run();
        GridPane grid=new GridPane();grid.setHgap(12);grid.setVgap(12);grid.setPadding(new Insets(16));
        grid.addRow(0,new Label("Profile"),choice);grid.addRow(1,new Label("PostgreSQL connection"),url);
        grid.addRow(2,new Label("Username"),user);grid.addRow(3,new Label("Password"),password);
        Label help=new Label("Supabase: copy the direct or session pooler connection from Connect. SSL is enabled for this profile.");
        help.setWrapText(true);help.setMaxWidth(520);grid.add(help,1,4);
        dialog.getDialogPane().setContent(grid);
        if(dialog.showAndWait().orElse(ButtonType.CANCEL)==connect) {
            try {
                if(url.getText().isBlank())throw new IllegalArgumentException("Enter the PostgreSQL address.");
                connectDatabase(new DatabaseConfig(url.getText(),user.getText(),password.getText(),choice.getValue()==DatabaseProfiles.Profile.SUPABASE),choice.getValue());
            } catch(RuntimeException error) { setFeedback(error.getMessage(),true); }
        }
    }

    // [NOTE] Charge la semaine demandée (code hôpital + lundi) depuis le repository actif via HospitalDataService.
    private void handleLoadWeek() {
        String code = hospitalCodeField.getText().trim();
        LocalDate monday = DemoInstanceFactory.ensureMonday(mondayDatePicker.getValue());
        mondayDatePicker.setValue(monday);
        if (code.isEmpty()) {
            setFeedback("Enter a hospital code (e.g. HOSPITAL).", true);
            return;
        }
        try {
            boolean found = dataService.loadWeekFromRepository(code, monday);
            if (found) {
                setFeedback("Week loaded (" + code + " / " + monday.format(DATE_FMT) + ").", false);
            } else {
                showAlert(Alert.AlertType.INFORMATION, "Week not found",
                        "No hospital '" + code + "' found for the week starting " + monday + ".");
            }
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Could not load database records", ex.getMessage());
            setFeedback("Could not load: " + ex.getMessage(), true);
        }
    }

    // [NOTE] Sauvegarde la semaine courante dans PostgreSQL ou en mémoire via HospitalDataService.
    private void handleSaveWeek() {
        try {
            dataService.saveCurrentWeekToRepository();
            setFeedback("Week saved (" + (dataService.isPostgresConnected() ? "PostgreSQL" : "Memory") + ").", false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Could not save to database", ex.getMessage());
            setFeedback("Could not save: " + ex.getMessage(), true);
        }
    }

    // ==================== SYNCHRONISATION UI ====================

    // [NOTE] Synchronise tous les composants UI (badge DB, 4 KPI, carte Hero, graphique et listes) dès que les données changent.
    private void refreshAllBindings() {
        HospitalWeek week = dataService.getCurrentWeek();
        settingsView.setDisable(!dataService.isReady());
        planningView.setDisable(!dataService.isReady());
        dataManagementController.getRoot().setDisable(!dataService.isReady());
        experimentLabController.getRoot().setDisable(!dataService.isReady());

        dbModeBadge.getStyleClass().removeAll("badge-db-on", "badge-db-off");
        if (dataService.isPostgresConnected()) {
            dbModeBadge.setText("● " + dataService.getActiveDbConfig().displayName());
            dbModeBadge.getStyleClass().add("badge-db-on");
        } else {
            dbModeBadge.setText("● Disconnected");
            dbModeBadge.getStyleClass().add("badge-db-off");
        }

        if (week != null) {
            hospitalCodeField.setText(week.hospital().code());
            mondayDatePicker.setValue(week.startsOn());

            int totalReqs = week.requests().size();
            int openCount = 0;
            int urgentCount = 0;
            for (HospitalWeek.Request r : week.requests()) {
                if (r.status() == HospitalWeek.RequestStatus.OPEN) openCount++;
                if (r.urgency() == HospitalWeek.Urgency.URGENT) urgentCount++;
            }

            kpiRequestsVal.setText(String.valueOf(totalReqs));
            kpiRequestsSub.setText(openCount + " OPEN • " + urgentCount + " urgent");

            kpiResourcesVal.setText(week.doctors().size() + " / " + week.rooms().size());
            kpiResourcesSub.setText(week.doctors().size() + " doctors • " + week.rooms().size() + " rooms");

            kpiPatientsVal.setText(String.valueOf(week.patients().size()));
            kpiPatientsSub.setText(week.specialties().size() + " specialties • " + week.equipment().size() + " equipment types");

            kpiDatasetVal.setText(dataService.getCurrentFitness() == null ? "Needs scheduling" : dataService.getCurrentFitness().hardViolations() == 0 ? "No conflicts" : dataService.getCurrentFitness().hardViolations() + " conflicts");
            kpiDatasetSub.setText(dataService.getLockedRequestIds().size() + " locked appointments");

            dataContextLabel.setText(week.hospital().name() + " · " + week.hospital().code() + " · week starting " + week.startsOn()
                    + (dataService.isPostgresConnected() ? " · PostgreSQL data" : " · no database connected"));
        }

        refreshOverviewChart(week);
        refreshOverviewRequestsList(week);
        refreshOverviewDoctors(week);
        refreshCalendarView(week);
    }

    // [NOTE] Met à jour les filtres Médecin/Salle, la liste des candidats sauvegardés et redessine le calendrier.
    private void refreshCalendarView(HospitalWeek week) {
        if (week == null) return;
        OptimizationProblem problem = dataService.getCurrentProblem();

        String selectedDoctor = calendarDoctorCombo.getValue();
        String selectedRoom = calendarRoomCombo.getValue();
        var selectedVersion = savedVersionsCombo.getValue();
        updatingCalendarCombos = true;
        doctorLabelToId.clear();
        roomLabelToId.clear();
        if (problem != null) {
            for (var doctor : problem.getDoctors())
                doctorLabelToId.put(doctor.getName() + " (" + doctor.getSpecialty() + ")", doctor.getId());
            for (var room : problem.getRooms()) roomLabelToId.put(room.getName(), room.getId());
        }
        calendarDoctorCombo.getItems().setAll(doctorLabelToId.keySet());
        calendarRoomCombo.getItems().setAll(roomLabelToId.keySet());
        if (doctorLabelToId.containsKey(selectedDoctor)) calendarDoctorCombo.setValue(selectedDoctor);
        if (roomLabelToId.containsKey(selectedRoom)) calendarRoomCombo.setValue(selectedRoom);
        savedVersionsCombo.getItems().setAll(dataService.getSavedSchedules());
        if (selectedVersion != null) savedVersionsCombo.getItems().stream()
                .filter(v -> v.id() == selectedVersion.id()).findFirst().ifPresent(savedVersionsCombo::setValue);
        updatingCalendarCombos = false;
        if (calendarDoctorCombo.getValue() != null) calendarCanvas.setFilterDoctor(doctorLabelToId.get(calendarDoctorCombo.getValue()));
        else if (calendarRoomCombo.getValue() != null) calendarCanvas.setFilterRoom(roomLabelToId.get(calendarRoomCombo.getValue()));
        else calendarCanvas.setViewAll();

        calendarCanvas.setLockedRequestIds(dataService.getLockedRequestIds());
        calendarCanvas.setWeekContext(
                week.startsOn(),
                problem,
                dataService.getCurrentSchedule(),
                algorithmSettingsController.buildFitnessEvaluator());
    }

    // [NOTE] Alimente le graphique AreaChart de répartition des demandes par jour (Lun–Ven).
    private void refreshOverviewChart(HospitalWeek week) {
        weeklyActivityChart.getData().clear();
        if (week == null) return;

        var counts = dataService.confirmedAppointmentsByDay();
        XYChart.Series<String,Number> series = new XYChart.Series<>();
        series.setName("Confirmed appointments");
        for(int i=0;i<5;i++) {
            var point = new XYChart.Data<String,Number>(DAY_NAMES[i],counts.get(i));
            final int count=counts.get(i);
            point.nodeProperty().addListener((o,old,node)->{if(node!=null)Tooltip.install(node,new Tooltip(count + " confirmed appointments"));});
            series.getData().add(point);
        }
        weeklyActivityChart.getData().add(series);
    }

    // [NOTE] Remplit la carte "Appointment requests" de la Vue d'ensemble avec les demandes réelles et leurs badges d'urgence.
    private void refreshOverviewRequestsList(HospitalWeek week) {
        overviewRequestsContainer.getChildren().clear();
        if (week == null || week.requests().isEmpty()) {
            Label empty = new Label("No appointment requests for this week.");
            empty.setStyle("-fx-text-fill: #94A3B8; -fx-font-style: italic; -fx-padding: 12 0;");
            overviewRequestsContainer.getChildren().add(empty);
            return;
        }

        Map<String, String> patientNames = new HashMap<>();
        for (HospitalWeek.Patient p : week.patients()) {
            patientNames.put(p.code(), p.displayName());
        }
        ZoneId zone = week.hospital().timeZone();

        int maxShown = Math.min(6, week.requests().size());
        for (int i = 0; i < maxShown; i++) {
            HospitalWeek.Request req = week.requests().get(i);
            String patName = patientNames.getOrDefault(req.patientCode(), req.patientCode());
            String winStr = req.availability().isEmpty() ? "—"
                    : LocalDateTime.ofInstant(req.availability().get(0).startsAt(), zone).format(WIN_FMT);

            HBox row = new HBox(11);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setStyle("-fx-background-color: #FAFBFD; -fx-padding: 8 11; -fx-background-radius: 10px; -fx-border-color: #EDF2F9; -fx-border-radius: 10px;");

            StackPane avatar = UiIcons.initialsAvatar(patName, "#F1F5F9", "#334155", 32);

            VBox info = new VBox(1);
            Label nameLbl = new Label(patName);
            nameLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px; -fx-text-fill: #0F172A;");
            Label metaLbl = new Label(req.specialtyCode() + " • " + req.durationMinutes() + " min");
            metaLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748B;");
            info.getChildren().addAll(nameLbl, metaLbl);

            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);

            Label winLbl = new Label("Available: " + winStr);
            winLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #475569;");

            Label urgBadge = new Label(req.urgency().name());
            if (req.urgency() == HospitalWeek.Urgency.URGENT) {
                urgBadge.getStyleClass().add("badge-urgent");
            } else if (req.urgency() == HospitalWeek.Urgency.PRIORITY) {
                urgBadge.getStyleClass().add("badge-priority");
            } else {
                urgBadge.getStyleClass().add("badge-routine");
            }

            row.getChildren().addAll(avatar, info, sp, winLbl, urgBadge);
            overviewRequestsContainer.getChildren().add(row);
        }

        if (week.requests().size() > maxShown) {
            Label more = new Label("+ " + (week.requests().size() - maxShown) + " more requests (click 'View all →')");
            more.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748B; -fx-padding: 4 0 0 4;");
            overviewRequestsContainer.getChildren().add(more);
        }
    }

    // [NOTE] Remplit la carte "Medical team and availability" avec les médecins réels et leurs pauses/absences.
    private void refreshOverviewDoctors(HospitalWeek week) {
        overviewAlertsContainer.getChildren().clear();
        overviewDoctorsContainer.getChildren().clear();
        if (week == null) return;

        int absences = 0;
        for (HospitalWeek.Doctor doc : week.doctors()) {
            absences += doc.absences().size();
        }
        HBox infoBox = new HBox(11);
        infoBox.setAlignment(Pos.CENTER_LEFT);
        infoBox.setStyle("-fx-background-color: #F8FAFC; -fx-border-color: #E2E8F0; -fx-border-radius: 6px; -fx-padding: 9 12; -fx-background-radius: 6px;");
        StackPane iconWrap = new StackPane(UiIcons.icon(UiIcons.PULSE, 16, "#0F766E"));
        VBox texts = new VBox(1);
        Label h = new Label(week.requests().size() + " requests and " + week.doctors().size() + " doctors loaded");
        h.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #0F766E;");
        Label d = new Label(absences + " doctor absences this week • " + week.rooms().size() + " rooms available.");
        d.setStyle("-fx-font-size: 11px; -fx-text-fill: #334155;");
        texts.getChildren().addAll(h, d);
        infoBox.getChildren().addAll(iconWrap, texts);
        overviewAlertsContainer.getChildren().add(infoBox);

        String[] avatarBgs = {"#ECF3F1", "#F1F5F9", "#ECF3F1", "#F1F5F9"};
        String[] avatarFgs = {"#0F766E", "#475569", "#0F766E", "#475569"};

        int maxDocs = Math.min(4, week.doctors().size());
        for (int i = 0; i < maxDocs; i++) {
            HospitalWeek.Doctor doc = week.doctors().get(i);

            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setStyle("-fx-background-color: #FAFBFD; -fx-padding: 7 11; -fx-background-radius: 10px; -fx-border-color: #EDF2F9; -fx-border-radius: 10px;");

            StackPane avatar = UiIcons.initialsAvatar(doc.displayName(), avatarBgs[i % avatarBgs.length], avatarFgs[i % avatarFgs.length], 32);

            VBox info = new VBox(1);
            Label nameLbl = new Label(doc.displayName());
            nameLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px; -fx-text-fill: #0F172A;");
            Label specLbl = new Label(String.join(", ", doc.specialtyCodes())
                    + " • " + doc.breaks().size() + " breaks • " + doc.absences().size() + " abs.");
            specLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748B;");
            info.getChildren().addAll(nameLbl, specLbl);

            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);

            Label deptPill = new Label(doc.departmentCode());
            deptPill.setStyle("-fx-background-color: #F1F5F9; -fx-text-fill: #475569; -fx-font-size: 10.5px; -fx-padding: 3 8; -fx-background-radius: 4px;");

            row.getChildren().addAll(avatar, info, sp, deptPill);
            overviewDoctorsContainer.getChildren().add(row);
        }
    }

    private void setFeedback(String message, boolean error) {
        feedbackBanner.setText("  •  " + message);
        feedbackBanner.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: " + (error ? "#DC2626;" : "#059669;"));
    }

    private static void showAlert(Alert.AlertType type, String title, String content) {
        Alert alert = new Alert(type);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(content);
        alert.showAndWait();
    }
}
