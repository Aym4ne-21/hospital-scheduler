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

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter SHORT_DATE_FMT = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter WIN_FMT = DateTimeFormatter.ofPattern("EEE dd/MM HH:mm");
    private static final String[] DAY_NAMES = {"Lun", "Mar", "Mer", "Jeu", "Ven"};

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
    private final Label dragScoreBanner = new Label("Cliquez sur un rendez-vous pour le sélectionner, glissez-déposez pour tester un déplacement.");
    private final ComboBox<String> calendarDoctorCombo = new ComboBox<>();
    private final ComboBox<String> calendarRoomCombo = new ComboBox<>();
    private final ComboBox<String> savedVersionsCombo = new ComboBox<>();
    private final Map<String, Long> doctorLabelToId = new LinkedHashMap<>();
    private final Map<String, Long> roomLabelToId = new LinkedHashMap<>();
    private final Map<String, ScheduleSnapshot.Stored> savedVersionByLabel = new LinkedHashMap<>();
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
    private final Label kpiResourcesSub = new Label("Médecins / Salles");
    private final Label kpiPatientsVal = new Label("0");
    private final Label kpiPatientsSub = new Label("Patients enregistrés");
    private final Label kpiDatasetVal = new Label("—");
    private final Label kpiDatasetSub = new Label("Connexion requise");

    // Graphique Vue d'ensemble (répartition des demandes Lun-Ven)
    private final BarChart<String, Number> weeklyActivityChart;

    // Carte bleue Hero (Dataset actif)
    private final Label dataContextLabel = new Label("Connexion à PostgreSQL requise");

    // Listes dynamiques Vue d'ensemble (Demandes + Équipe Médicale)
    private final VBox overviewRequestsContainer = new VBox(8);
    private final VBox overviewAlertsContainer = new VBox(8);
    private final VBox overviewDoctorsContainer = new VBox(8);

    // Navigation latérale (vues J1-YO)
    private final Button btnOverview = new Button("Vue d'ensemble");
    private final Button btnData = new Button("Données & Demandes");
    private final Button btnSettings = new Button("Optimisation");
    private final Button btnCalendar = new Button("Planning & Calendrier");
    private final Button btnExperiments = new Button("Expériences (Labo)");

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
        Label brandSub = new Label("Consultations hospitalières");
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

        Button quickAddBtn = new Button("+ Nouvelle Demande");
        quickAddBtn.getStyleClass().add("btn-teal");
        quickAddBtn.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));

        HBox weekPill = new HBox(8);
        weekPill.getStyleClass().add("week-pill");
        weekPill.setAlignment(Pos.CENTER_LEFT);

        hospitalCodeField.setPrefWidth(105);
        hospitalCodeField.setPromptText("Hôpital");

        mondayDatePicker.setPrefWidth(128);
        mondayDatePicker.setOnAction(e -> {
            if (mondayDatePicker.getValue() != null) {
                mondayDatePicker.setValue(DemoInstanceFactory.ensureMonday(mondayDatePicker.getValue()));
            }
        });

        Button loadWeekBtn = new Button("Charger");
        loadWeekBtn.getStyleClass().add("btn-soft");
        loadWeekBtn.setOnAction(e -> handleLoadWeek());

        Button saveWeekBtn = new Button("Sauver");
        saveWeekBtn.getStyleClass().add("btn-primary");
        saveWeekBtn.setOnAction(e -> handleSaveWeek());

        Label hospLbl = new Label("Hôpital");
        hospLbl.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: #64748B;");
        Label monLbl = new Label("Semaine");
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
                createModernKpiCard("Demandes Actives", kpiRequestsVal, kpiRequestsSub, UiIcons.CLIPBOARD, "#0B63F6"),
                createModernKpiCard("Médecins & Salles", kpiResourcesVal, kpiResourcesSub, UiIcons.DOCTOR, "#14B8A6"),
                createModernKpiCard("Patients", kpiPatientsVal, kpiPatientsSub, UiIcons.CHECK_CIRCLE, "#7C3AED"),
                createModernKpiCard("Qualité du planning", kpiDatasetVal, kpiDatasetSub, UiIcons.PULSE, "#F59E0B")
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

        Label heading = new Label("Tableau de bord");
        heading.getStyleClass().add("page-title");
        Label subtitle = new Label("Organisez les consultations, suivez les ressources et préparez la semaine.");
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
        Label cTitle = new Label("Rendez-vous confirmés par jour");
        cTitle.getStyleClass().add("card-title");
        Label cSub = new Label("Nombre de réservations confirmées dans PostgreSQL pour la semaine sélectionnée.");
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
        Label title = new Label("Demandes de Consultation");
        title.getStyleClass().add("card-title");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button seeAllBtn = new Button("Voir tout →");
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
        Label title = new Label("Équipe Médicale & Disponibilités");
        title.getStyleClass().add("card-title");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button seeDocsBtn = new Button("Détails →");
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
        Label title = new Label("Planning Hebdomadaire & Calendrier");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("Visualisez les consultations planifiées, filtrez par médecin ou par salle et sauvegardez vos versions.");
        subtitle.getStyleClass().add("page-subtitle");
        headerBox.getChildren().addAll(title, subtitle);

        // Barre d'actions + versions sauvegardées
        VBox toolbarCard = new VBox(12);
        toolbarCard.getStyleClass().add("card");
        toolbarCard.setPadding(new Insets(16, 18, 16, 18));

        Button runBtn = new Button("Lancer Optimisation");
        runBtn.getStyleClass().add("btn-primary");
        runBtn.setOnAction(e -> handleRunOptimization());

        Button saveCandBtn = new Button("Sauver Candidat");
        saveCandBtn.getStyleClass().add("btn-success");
        saveCandBtn.setOnAction(e -> handleSaveCandidate());
        Button confirmBtn = new Button("Confirmer");
        confirmBtn.getStyleClass().add("btn-primary");
        confirmBtn.setOnAction(e -> handleConfirmCandidate());

        savedVersionsCombo.setPromptText("Versions sauvegardées...");
        savedVersionsCombo.setPrefWidth(240);

        Button loadCandBtn = new Button("Charger Version");
        loadCandBtn.getStyleClass().add("btn-soft");
        loadCandBtn.setOnAction(e -> handleLoadCandidate());

        FlowPane actionRow = new FlowPane(10, 8);
        actionRow.setAlignment(Pos.CENTER_LEFT);
        actionRow.getChildren().addAll(runBtn, saveCandBtn, confirmBtn, new Label("Historique :"), savedVersionsCombo, loadCandBtn);

        // Barre de filtres + légende
        Button allBtn = new Button("Vue Globale");
        allBtn.getStyleClass().add("btn-soft");
        allBtn.setOnAction(e -> {
            updatingCalendarCombos = true;
            calendarDoctorCombo.getSelectionModel().clearSelection();
            calendarRoomCombo.getSelectionModel().clearSelection();
            updatingCalendarCombos = false;
            calendarCanvas.setViewAll();
        });

        calendarDoctorCombo.setPromptText("Filtrer par médecin...");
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

        calendarRoomCombo.setPromptText("Filtrer par salle...");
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
                new Label("Médecin :"), calendarDoctorCombo,
                new Label("Salle :"), calendarRoomCombo
        );

        HBox legendRow = new HBox(10);
        legendRow.setAlignment(Pos.CENTER_LEFT);
        legendRow.getChildren().addAll(
                createLegendPill("URGENT", "badge-urgent"),
                createLegendPill("PRIORITY", "badge-priority"),
                createLegendPill("ROUTINE", "badge-routine"),
                createLegendPill("! CONFLIT (cadre rouge)", "badge-urgent")
        );

        // Barre Démo Staff : Verrouillage, Absence Médecin, Arrivée Urgente, Impression Fiche Patient
        Button lockToggleBtn = new Button("Verrouiller / Déverrouiller");
        lockToggleBtn.getStyleClass().add("btn-soft");
        lockToggleBtn.setOnAction(e -> handleToggleLockSelected());

        Button absenceBtn = new Button("Simuler Absence Médecin");
        absenceBtn.getStyleClass().add("btn-amber");
        absenceBtn.setOnAction(e -> handleSimulateDoctorAbsence());

        Button urgentBtn = new Button("Arrivée Urgente");
        urgentBtn.getStyleClass().add("btn-danger");
        urgentBtn.setOnAction(e -> handleSimulateUrgentArrival());

        Button printSlipBtn = new Button("Imprimer Fiche Patient");
        printSlipBtn.getStyleClass().add("btn-teal");
        printSlipBtn.setOnAction(e -> handlePrintSelectedSlip());

        FlowPane staffDemoRow = new FlowPane(10, 8, lockToggleBtn, absenceBtn, urgentBtn, printSlipBtn);
        staffDemoRow.setAlignment(Pos.CENTER_LEFT);

        dragScoreBanner.setWrapText(true);
        dragScoreBanner.setStyle("-fx-font-size: 12px; -fx-text-fill: #334155; -fx-background-color: #F8FAFC; -fx-border-color: #E2E8F0; -fx-border-radius: 5px; -fx-padding: 7 10; -fx-background-radius: 5px;");

        toolbarCard.getChildren().addAll(actionRow, filterRow, staffDemoRow, legendRow, dragScoreBanner);

        // Branchement Glisser-Déposer (Drag-and-Drop) et sélection sur le calendrier
        calendarCanvas.setOnAppointmentSelected(appt -> {
            if (appt != null) {
                boolean locked = dataService.isLocked(appt.getRequest().getId());
                dragScoreBanner.setText("Sélectionné : " + appt.getRequest().getPatient().getName()
                        + " (" + appt.getDoctor().getName() + " • " + appt.getRoom().getName() + ") "
                        + (locked ? "[VERROUILLÉ]" : "[Déplaçable par glisser-déposer]"));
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
            setFeedback("Planning confirmé : " + stored.snapshot().code(), false);
        } catch (RuntimeException error) {
            showAlert(Alert.AlertType.ERROR, "Confirmation impossible", error.getMessage());
        }
    }

    private void handleSaveCandidate() {
        if (dataService.getCurrentResult() == null) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun planning", "Lancez d'abord une optimisation avant de sauvegarder un candidat.");
            return;
        }
        try {
            String code = "SCH-" + java.util.UUID.randomUUID();
            dataService.saveCompletedRun(code);
            setFeedback("Planning candidat sauvegardé : " + code, false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Erreur de sauvegarde", ex.getMessage());
            setFeedback("Erreur sauvegarde candidat : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Recharge la version candidate sélectionnée dans la liste déroulante pour l'afficher sur le calendrier.
    private void handleLoadCandidate() {
        String sel = savedVersionsCombo.getValue();
        if (sel == null || !savedVersionByLabel.containsKey(sel)) {
            setFeedback("Sélectionnez une version sauvegardée à charger.", true);
            return;
        }
        try {
            dataService.loadSavedSchedule(savedVersionByLabel.get(sel));
            setFeedback("Version chargée : " + sel, false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Erreur de chargement", ex.getMessage());
            setFeedback("Erreur chargement version : " + ex.getMessage(), true);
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
                    "Déplacement %s → %s | Violations : %d → %d | Coût souple : %.2f → %.2f",
                    appt.getRequest().getPatient().getName(),
                    targetStart.format(WIN_FMT),
                    before.hardViolations(), after.hardViolations(),
                    before.softCost(), after.softCost());
            dragScoreBanner.setText(msg);
            setFeedback(msg, after.hardViolations() > 0);
        } catch (RuntimeException ex) {
            dragScoreBanner.setText("Déplacement impossible : " + ex.getMessage());
            setFeedback(ex.getMessage(), true);
        }
    }

    // [NOTE] Verrouille ou déverrouille le rendez-vous actuellement sélectionné dans le calendrier.
    private void handleToggleLockSelected() {
        com.hospitalscheduler.model.Appointment sel = calendarCanvas.getSelectedAppointment();
        if (sel == null) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun rendez-vous sélectionné",
                    "Cliquez d'abord sur un rendez-vous dans le calendrier pour le verrouiller ou le déverrouiller.");
            return;
        }
        boolean nowLocked = dataService.toggleLock(sel.getRequest().getId());
        String state = nowLocked ? "verrouillé (protégé lors des replanifications)" : "déverrouillé";
        String msg = "Rendez-vous de " + sel.getRequest().getPatient().getName() + " " + state + ".";
        dragScoreBanner.setText(msg);
        setFeedback(msg, false);
    }

    // [NOTE] Ouvre une boîte de dialogue pour déclarer l'absence d'un médecin et replanifier en préservant les verrous.
    private void handleSimulateDoctorAbsence() {
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentSchedule().getAppointments().isEmpty()) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun planning",
                    "Lancez d'abord une optimisation avant de simuler une absence médecin.");
            return;
        }

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Simuler une Absence Médecin");
        dialog.setHeaderText("Déclarez un médecin absent sur un jour pour replanifier en conservant les verrous.");

        ComboBox<String> docCombo = new ComboBox<>();
        Map<String, String> labelToCode = new LinkedHashMap<>();
        for (HospitalWeek.Doctor d : week.doctors()) {
            String lbl = d.displayName() + " (" + d.code() + ")";
            labelToCode.put(lbl, d.code());
            docCombo.getItems().add(lbl);
        }
        if (!docCombo.getItems().isEmpty()) docCombo.setValue(docCombo.getItems().get(0));

        ComboBox<String> dayCombo = new ComboBox<>();
        dayCombo.getItems().addAll("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi");
        dayCombo.setValue("Lundi");

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(14));
        grid.add(new Label("Médecin absent :"), 0, 0);
        grid.add(docCombo, 1, 0);
        grid.add(new Label("Jour d'absence :"), 0, 1);
        grid.add(dayCombo, 1, 1);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        Optional<ButtonType> choice = dialog.showAndWait();
        if (choice.isPresent() && choice.get() == ButtonType.OK && docCombo.getValue() != null) {
            try {
                String docCode = labelToCode.get(docCombo.getValue());
                int dayIdx = Math.max(0, dayCombo.getSelectionModel().getSelectedIndex());
                var config = algorithmSettingsController.buildOptimizationConfiguration(
                        algorithmSettingsController.buildAlgorithmMetadata().code());
                var optimizer = dataService.getOptimizerRegistry().create(config.algorithmId(), week.startsOn(), config.engineConfigJson());
                var evaluator = algorithmSettingsController.buildFitnessEvaluator();
                replanInBackground(() -> dataService.rescheduleDoctorAbsence(docCode, dayIdx, optimizer,
                        config.parameters(), evaluator, config.stoppingPolicy(), config));
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "Erreur de replanification", ex.getMessage());
            }
        }
    }

    // [NOTE] Ouvre une boîte de dialogue pour insérer une arrivée urgente et replanifier en préservant les verrous.
    private void handleSimulateUrgentArrival() {
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentSchedule().getAppointments().isEmpty()) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun planning",
                    "Lancez d'abord une optimisation avant d'ajouter une arrivée urgente.");
            return;
        }

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Insérer une Arrivée Urgente");
        dialog.setHeaderText("Ajoute une consultation URGENT et replanifie en conservant les rendez-vous verrouillés.");

        TextField nameField = new TextField("Patient Urgence");
        ComboBox<String> specCombo = new ComboBox<>();
        for (HospitalWeek.Specialty s : week.specialties()) {
            specCombo.getItems().add(s.code());
        }
        if (!specCombo.getItems().isEmpty()) specCombo.setValue(specCombo.getItems().get(0));

        ComboBox<Integer> durCombo = new ComboBox<>();
        durCombo.getItems().addAll(15, 30, 45, 60);
        durCombo.setValue(30);

        ComboBox<String> dayCombo = new ComboBox<>();
        dayCombo.getItems().addAll("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi");
        dayCombo.setValue("Lundi");

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(14));
        grid.add(new Label("Nom du patient :"), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(new Label("Spécialité :"), 0, 1);
        grid.add(specCombo, 1, 1);
        grid.add(new Label("Durée (min) :"), 0, 2);
        grid.add(durCombo, 1, 2);
        grid.add(new Label("Jour souhaité :"), 0, 3);
        grid.add(dayCombo, 1, 3);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        Optional<ButtonType> choice = dialog.showAndWait();
        if (choice.isPresent() && choice.get() == ButtonType.OK) {
            try {
                int dayIdx = Math.max(0, dayCombo.getSelectionModel().getSelectedIndex());
                var config = algorithmSettingsController.buildOptimizationConfiguration(
                        algorithmSettingsController.buildAlgorithmMetadata().code());
                var optimizer = dataService.getOptimizerRegistry().create(config.algorithmId(), week.startsOn(), config.engineConfigJson());
                var evaluator = algorithmSettingsController.buildFitnessEvaluator();
                String patient = nameField.getText(); String specialty = specCombo.getValue(); int duration = durCombo.getValue();
                replanInBackground(() -> dataService.rescheduleUrgentArrival(patient, specialty, duration, dayIdx, optimizer,
                        config.parameters(), evaluator, config.stoppingPolicy(), config));
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "Erreur d'arrivée urgente", ex.getMessage());
            }
        }
    }

    // [NOTE] Imprime la fiche de convocation du rendez-vous sélectionné via javafx.print.PrinterJob.
    private void replanInBackground(java.util.concurrent.Callable<HospitalDataService.RescheduleOutcome> action) {
        var before = dataService.editorSnapshot();
        mainLayout.setDisable(true);
        setFeedback("Replanification en cours…", false);
        javafx.concurrent.Task<HospitalDataService.RescheduleOutcome> task = new javafx.concurrent.Task<>() {
            @Override protected HospitalDataService.RescheduleOutcome call() throws Exception { return action.call(); }
        };
        task.setOnSucceeded(e -> {
            mainLayout.setDisable(false);
            var result = task.getValue();
            String message = result.changedBookings() + " rendez-vous modifiés · " + result.preservedLocks()
                    + " verrous conservés · " + result.result().bestFitness().hardViolations() + " conflits";
            dragScoreBanner.setText(message); setFeedback(message, result.result().bestFitness().hardViolations() > 0);
        });
        task.setOnFailed(e -> {
            mainLayout.setDisable(false); dataService.restoreEditor(before);
            showAlert(Alert.AlertType.ERROR, "Replanification impossible", task.getException().getMessage());
        });
        Thread worker = new Thread(task, "rescheduling"); worker.setDaemon(true); worker.start();
    }

    private void handlePrintSelectedSlip() {
        com.hospitalscheduler.model.Appointment sel = calendarCanvas.getSelectedAppointment();
        if (sel == null) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun rendez-vous sélectionné",
                    "Cliquez d'abord sur un rendez-vous dans le calendrier pour imprimer sa fiche patient.");
            return;
        }
        boolean locked = dataService.isLocked(sel.getRequest().getId());
        boolean printed = PatientSlipPrinter.printAppointmentSlip(
                mainLayout.getScene() != null ? mainLayout.getScene().getWindow() : null,
                dataService.getCurrentWeek().hospital(),
                sel,
                locked);
        if (printed) {
            setFeedback("Fiche patient envoyée à l'imprimante : " + sel.getRequest().getPatient().getName(), false);
        } else {
            setFeedback("Impression annulée ou aucune imprimante disponible.", false);
        }
    }

    // ==================== ACTIONS PERSISTANCE (J2-YO) ====================

    // [NOTE] Ouvre la fenêtre de connexion PostgreSQL (URL JDBC, user, password) ou bascule en Mode Mémoire.
    public void connectOnStartup() {
        try { connectDatabase(new DatabaseProfiles().startup(), null); }
        catch(RuntimeException error) { setFeedback("Configurez une connexion PostgreSQL : " + error.getMessage(), true); }
    }

    private void connectDatabase(DatabaseConfig config, DatabaseProfiles.Profile profile) {
        setFeedback("Connexion à " + config.displayName() + "…", false);
        var task = new javafx.concurrent.Task<Void>() {
            @Override protected Void call() throws Exception { dataService.connectToPostgres(config); return null; }
        };
        task.setOnSucceeded(e -> {
            try { if(profile != null) new DatabaseProfiles().save(profile,config); }
            catch(java.io.IOException error) { setFeedback("Connecté ; impossible de mémoriser le profil.",true); return; }
            refreshAllBindings();
            setFeedback("Connecté à " + config.displayName() + ". Données chargées depuis la base.", false);
        });
        task.setOnFailed(e -> setFeedback("Connexion impossible. Vérifiez le profil PostgreSQL : " + task.getException().getMessage(),true));
        Thread worker = new Thread(task,"database-connection");worker.setDaemon(true);worker.start();
    }

    private void showDatabaseDialog() {
        var profiles = new DatabaseProfiles();
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Base de données");
        dialog.setHeaderText("Choisissez PostgreSQL local ou Supabase. Chaque profil conserve ses paramètres.");
        ButtonType connect = new ButtonType("Connecter",ButtonBar.ButtonData.OK_DONE);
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
            url.setPromptText("jdbc:postgresql://hôte:5432/postgres");
        };
        choice.setOnAction(e->fill.run());fill.run();
        GridPane grid=new GridPane();grid.setHgap(12);grid.setVgap(12);grid.setPadding(new Insets(16));
        grid.addRow(0,new Label("Profil"),choice);grid.addRow(1,new Label("Connexion PostgreSQL"),url);
        grid.addRow(2,new Label("Utilisateur"),user);grid.addRow(3,new Label("Mot de passe"),password);
        Label help=new Label("Supabase : copiez la connexion directe ou Session pooler depuis Connect. SSL est activé pour ce profil.");
        help.setWrapText(true);help.setMaxWidth(520);grid.add(help,1,4);
        dialog.getDialogPane().setContent(grid);
        if(dialog.showAndWait().orElse(ButtonType.CANCEL)==connect) {
            try {
                if(url.getText().isBlank())throw new IllegalArgumentException("Renseignez l'adresse PostgreSQL.");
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
            setFeedback("Saisissez un code hôpital (ex: HOSPITAL).", true);
            return;
        }
        try {
            boolean found = dataService.loadWeekFromRepository(code, monday);
            if (found) {
                setFeedback("Semaine chargée (" + code + " / " + monday.format(DATE_FMT) + ").", false);
            } else {
                showAlert(Alert.AlertType.INFORMATION, "Semaine introuvable",
                        "Aucun hôpital '" + code + "' trouvé pour le lundi " + monday + ".");
            }
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Erreur de chargement DB", ex.getMessage());
            setFeedback("Erreur chargement : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Sauvegarde la semaine courante dans PostgreSQL ou en mémoire via HospitalDataService.
    private void handleSaveWeek() {
        try {
            dataService.saveCurrentWeekToRepository();
            setFeedback("Semaine sauvegardée (" + (dataService.isPostgresConnected() ? "PostgreSQL" : "Mémoire") + ").", false);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Erreur de sauvegarde DB", ex.getMessage());
            setFeedback("Erreur sauvegarde : " + ex.getMessage(), true);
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
            dbModeBadge.setText("● Non connecté");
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
            kpiRequestsSub.setText(openCount + " OPEN • " + urgentCount + " urgente(s)");

            kpiResourcesVal.setText(week.doctors().size() + " / " + week.rooms().size());
            kpiResourcesSub.setText(week.doctors().size() + " médecins • " + week.rooms().size() + " salles");

            kpiPatientsVal.setText(String.valueOf(week.patients().size()));
            kpiPatientsSub.setText(week.specialties().size() + " spécialités • " + week.equipment().size() + " équipements");

            kpiDatasetVal.setText(dataService.getCurrentFitness() == null ? "À planifier" : dataService.getCurrentFitness().hardViolations() == 0 ? "Sans conflit" : dataService.getCurrentFitness().hardViolations() + " conflits");
            kpiDatasetSub.setText(dataService.getLockedRequestIds().size() + " rendez-vous verrouillés");

            dataContextLabel.setText(week.hospital().name() + " · " + week.hospital().code() + " · semaine du " + week.startsOn()
                    + (dataService.isPostgresConnected() ? " · données PostgreSQL" : " · aucune base connectée"));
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

        updatingCalendarCombos = true;
        doctorLabelToId.clear();
        calendarDoctorCombo.getItems().clear();
        if (problem != null) {
            for (com.hospitalscheduler.model.Doctor doc : problem.getDoctors()) {
                String lbl = doc.getName() + " (" + doc.getSpecialty() + ")";
                doctorLabelToId.put(lbl, doc.getId());
                calendarDoctorCombo.getItems().add(lbl);
            }
        }

        roomLabelToId.clear();
        calendarRoomCombo.getItems().clear();
        if (problem != null) {
            for (com.hospitalscheduler.model.Room rm : problem.getRooms()) {
                String lbl = rm.getName();
                roomLabelToId.put(lbl, rm.getId());
                calendarRoomCombo.getItems().add(lbl);
            }
        }

        savedVersionByLabel.clear();
        savedVersionsCombo.getItems().clear();
        for (ScheduleSnapshot.Stored st : dataService.getSavedSchedules()) {
            String lbl = st.snapshot().code() + " (" + st.snapshot().algorithm().name() + ")";
            savedVersionByLabel.put(lbl, st);
            savedVersionsCombo.getItems().add(lbl);
        }
        updatingCalendarCombos = false;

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
        series.setName("Rendez-vous confirmés");
        for(int i=0;i<5;i++) {
            var point = new XYChart.Data<String,Number>(DAY_NAMES[i],counts.get(i));
            final int count=counts.get(i);
            point.nodeProperty().addListener((o,old,node)->{if(node!=null)Tooltip.install(node,new Tooltip(count + " rendez-vous confirmés"));});
            series.getData().add(point);
        }
        weeklyActivityChart.getData().add(series);
    }

    // [NOTE] Remplit la carte "Demandes de Consultation" de la Vue d'ensemble avec les demandes réelles et leurs badges d'urgence.
    private void refreshOverviewRequestsList(HospitalWeek week) {
        overviewRequestsContainer.getChildren().clear();
        if (week == null || week.requests().isEmpty()) {
            Label empty = new Label("Aucune demande de consultation pour cette semaine.");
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

            Label winLbl = new Label("Disponible : " + winStr);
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
            Label more = new Label("+ " + (week.requests().size() - maxShown) + " autres demandes (cliquez 'Voir tout →')");
            more.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748B; -fx-padding: 4 0 0 4;");
            overviewRequestsContainer.getChildren().add(more);
        }
    }

    // [NOTE] Remplit la carte "Équipe Médicale & Disponibilités" avec les médecins réels et leurs pauses/absences.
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
        Label h = new Label(week.requests().size() + " demande(s) et " + week.doctors().size() + " médecin(s) chargés");
        h.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #0F766E;");
        Label d = new Label(absences + " absence(s) médecin déclarée(s) sur la semaine • " + week.rooms().size() + " salle(s) disponible(s).");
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
                    + " • " + doc.breaks().size() + " pauses • " + doc.absences().size() + " abs.");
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
