package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.branchandbound.BranchAndBoundOptimizer;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.service.*;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.AreaChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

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
    private final Label optimizationSummaryLabel = new Label("Aucune optimisation lancée pour cette semaine.");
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
    private final Label kpiDatasetVal = new Label("DEMO");
    private final Label kpiDatasetSub = new Label("Démonstration");

    // Graphique Vue d'ensemble (répartition des demandes Lun-Ven)
    private final AreaChart<String, Number> weeklyActivityChart;

    // Carte bleue Hero (Dataset actif)
    private final Label heroWeekBadge = new Label("Sem. —");
    private final Label heroPrimaryTitle = new Label("CHU-DEMO");
    private final Label heroSubtitle = new Label("Démonstration");
    private final Label heroStatRequests = new Label("0");
    private final Label heroStatSeed = new Label("Démo");
    private final Label heroStatProfile = new Label("DEMO");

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
        this.experimentLabController = new ExperimentLabController(this.dataService);

        CategoryAxis xWeek = new CategoryAxis();
        NumberAxis yWeek = new NumberAxis();
        yWeek.setMinorTickVisible(false);
        this.weeklyActivityChart = new AreaChart<>(xWeek, yWeek);
        this.weeklyActivityChart.setAnimated(false);
        this.weeklyActivityChart.setLegendVisible(true);
        this.weeklyActivityChart.setPrefHeight(230);

        this.dataService.addStateListener(this::refreshAllBindings);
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
    }

    // [NOTE] Assemble la structure principale : barre latérale bleue à gauche + contenu (topbar, vue active, pied de page) à droite.
    private void buildUI() {
        mainLayout.setStyle("-fx-background-color: #F4F7FC;");
        mainLayout.setLeft(buildSidebar());

        contentShell.setStyle("-fx-background-color: #F4F7FC;");
        contentShell.setTop(buildTopBar());

        buildOverviewView();
        buildSettingsView();
        buildPlanningView();

        HBox bottomBar = new HBox(12);
        bottomBar.setAlignment(Pos.CENTER_LEFT);
        bottomBar.setStyle("-fx-background-color: #FFFFFF; -fx-padding: 7 24; -fx-border-color: #E6ECF5; -fx-border-width: 1 0 0 0;");
        Label statusTxt = new Label("Hospital Scheduler");
        statusTxt.setStyle("-fx-text-fill: #94A3B8; -fx-font-size: 11px;");
        bottomBar.getChildren().addAll(statusTxt, feedbackBanner);
        contentShell.setBottom(bottomBar);

        mainLayout.setCenter(contentShell);
        showView(overviewView, btnOverview);
    }

    // ==================== SIDEBAR BLEU MÉDICAL (AUTO-REPLIABLE) ====================

    private static final double SIDEBAR_COLLAPSED_WIDTH = 70.0;
    private static final double SIDEBAR_EXPANDED_WIDTH = 234.0;
    private Timeline sidebarAnimation;

    // [NOTE] Construit la barre de navigation latérale bleue qui se replie en barre d'icônes et s'ouvre au survol de la souris.
    private VBox buildSidebar() {
        VBox sidebar = new VBox(8);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(SIDEBAR_COLLAPSED_WIDTH);
        sidebar.setMinWidth(SIDEBAR_COLLAPSED_WIDTH);
        sidebar.setMaxWidth(SIDEBAR_COLLAPSED_WIDTH);

        HBox brandBox = new HBox(11);
        brandBox.setAlignment(Pos.CENTER_LEFT);
        brandBox.setPadding(new Insets(0, 2, 16, 2));

        StackPane logoBadge = UiIcons.kpiBadge(UiIcons.PLUS_CROSS, "rgba(255,255,255,0.20)", "#FFFFFF", 38);
        VBox brandTexts = new VBox(1);
        Label brandTitle = new Label("Hospital App");
        brandTitle.getStyleClass().add("sidebar-brand-title");
        Label brandSub = new Label("Scheduler • CHU");
        brandSub.getStyleClass().add("sidebar-brand-sub");
        brandTexts.getChildren().addAll(brandTitle, brandSub);
        brandBox.getChildren().addAll(logoBadge, brandTexts);

        Label menuLbl = new Label("MENU PRINCIPAL");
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

        // État initial replié (barre d'icônes) -> s'ouvre automatiquement au survol de la souris
        applySidebarExpanded(sidebar, brandTexts, menuLbl, false, false);
        sidebar.setOnMouseEntered(e -> applySidebarExpanded(sidebar, brandTexts, menuLbl, true, true));
        sidebar.setOnMouseExited(e -> applySidebarExpanded(sidebar, brandTexts, menuLbl, false, true));

        return sidebar;
    }

    // [NOTE] Bascule la barre latérale entre mode replié (icônes seules, 70 px) et mode ouvert (texte complet, 234 px).
    private void applySidebarExpanded(VBox sidebar, VBox brandTexts, Label menuLbl, boolean expanded, boolean animate) {
        brandTexts.setVisible(expanded);
        brandTexts.setManaged(expanded);
        menuLbl.setVisible(expanded);
        menuLbl.setManaged(expanded);

        for (Button b : List.of(btnOverview, btnData, btnSettings, btnCalendar, btnExperiments)) {
            if (expanded) {
                b.setContentDisplay(ContentDisplay.LEFT);
                b.setAlignment(Pos.CENTER_LEFT);
            } else {
                b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                b.setAlignment(Pos.CENTER);
            }
        }

        double targetWidth = expanded ? SIDEBAR_EXPANDED_WIDTH : SIDEBAR_COLLAPSED_WIDTH;
        if (sidebarAnimation != null) {
            sidebarAnimation.stop();
        }
        if (animate) {
            sidebarAnimation = new Timeline(
                    new KeyFrame(Duration.millis(160),
                            new KeyValue(sidebar.prefWidthProperty(), targetWidth),
                            new KeyValue(sidebar.minWidthProperty(), targetWidth),
                            new KeyValue(sidebar.maxWidthProperty(), targetWidth))
            );
            sidebarAnimation.play();
        } else {
            sidebar.setPrefWidth(targetWidth);
            sidebar.setMinWidth(targetWidth);
            sidebar.setMaxWidth(targetWidth);
        }
    }

    private void configureNavButton(Button btn, String svgIcon) {
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setUserData(svgIcon);
        btn.getStyleClass().add("nav-btn");
        btn.setGraphic(UiIcons.icon(svgIcon, 16, "#E8F1FF"));
    }

    // [NOTE] Change la vue affichée au centre et met en surbrillance blanche le bouton actif dans la barre latérale.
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
                b.setGraphic(UiIcons.icon(svg, 16, "#0B63F6"));
            } else {
                b.getStyleClass().add("nav-btn");
                b.setGraphic(UiIcons.icon(svg, 16, "#E8F1FF"));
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
                createModernKpiCard("Profil Dataset", kpiDatasetVal, kpiDatasetSub, UiIcons.PULSE, "#F59E0B")
        );

        HBox middleRow = new HBox(18);
        middleRow.setAlignment(Pos.TOP_LEFT);

        VBox chartCard = buildOverviewChartCard();
        HBox.setHgrow(chartCard, Priority.ALWAYS);

        VBox heroCard = buildOverviewHeroCard();
        heroCard.setPrefWidth(340);
        heroCard.setMinWidth(310);
        heroCard.setMaxWidth(380);

        middleRow.getChildren().addAll(chartCard, heroCard);

        HBox bottomRow = new HBox(18);
        bottomRow.setAlignment(Pos.TOP_LEFT);

        VBox requestsCard = buildOverviewRequestsCard();
        HBox.setHgrow(requestsCard, Priority.ALWAYS);

        VBox rightCard = buildOverviewDoctorsCard();
        HBox.setHgrow(rightCard, Priority.ALWAYS);

        bottomRow.getChildren().addAll(requestsCard, rightCard);

        overviewView.getChildren().addAll(kpiRow, middleRow, bottomRow);
    }

    private HBox createModernKpiCard(String title, Label valLabel, Label subLabel, String iconSvg, String badgeHex) {
        HBox card = new HBox(12);
        card.getStyleClass().add("kpi-card");
        card.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(card, Priority.ALWAYS);

        valLabel.getStyleClass().add("kpi-value");
        Label titleLbl = new Label(title);
        titleLbl.getStyleClass().add("kpi-title");
        subLabel.getStyleClass().add("kpi-sub");

        VBox texts = new VBox(2, valLabel, titleLbl, subLabel);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        StackPane iconBadge = UiIcons.kpiBadge(iconSvg, badgeHex, "#FFFFFF", 48);
        card.getChildren().addAll(texts, spacer, iconBadge);
        return card;
    }

    private VBox buildOverviewChartCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(18, 20, 14, 20));

        VBox titles = new VBox(2);
        Label cTitle = new Label("Répartition Hebdomadaire des Demandes");
        cTitle.getStyleClass().add("card-title");
        Label cSub = new Label("Nombre total de demandes par jour (Lun–Ven) et part des urgentes/prioritaires");
        cSub.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #64748B;");
        titles.getChildren().addAll(cTitle, cSub);

        card.getChildren().addAll(titles, weeklyActivityChart);
        return card;
    }

    private VBox buildOverviewHeroCard() {
        VBox card = new VBox(14);
        card.getStyleClass().add("hero-blue-card");
        card.setAlignment(Pos.TOP_CENTER);

        HBox topMeta = new HBox(8);
        topMeta.setAlignment(Pos.CENTER_LEFT);
        Label cardTag = new Label("Jeu de Données Actif");
        cardTag.setStyle("-fx-text-fill: #FFFFFF; -fx-font-weight: bold; -fx-font-size: 14px;");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        heroWeekBadge.setStyle("-fx-background-color: rgba(255,255,255,0.20); -fx-text-fill: white; -fx-font-size: 11px; -fx-font-weight: bold; -fx-padding: 3 10; -fx-background-radius: 12px;");
        topMeta.getChildren().addAll(cardTag, sp, heroWeekBadge);

        StackPane emblem = UiIcons.kpiBadge(UiIcons.CLIPBOARD, "rgba(255,255,255,0.22)", "#FFFFFF", 64);

        VBox centerTitles = new VBox(3);
        centerTitles.setAlignment(Pos.CENTER);
        heroPrimaryTitle.setStyle("-fx-text-fill: white; -fx-font-size: 16.5px; -fx-font-weight: bold;");
        heroSubtitle.setStyle("-fx-text-fill: #DBEAFE; -fx-font-size: 11.5px;");
        heroSubtitle.setWrapText(true);
        heroSubtitle.setAlignment(Pos.CENTER);
        centerTitles.getChildren().addAll(heroPrimaryTitle, heroSubtitle);

        HBox statsRow = new HBox(8);
        statsRow.setAlignment(Pos.CENTER);
        statsRow.getChildren().addAll(
                createHeroStatPill("Demandes", heroStatRequests),
                createHeroStatPill("Graine", heroStatSeed),
                createHeroStatPill("Profil", heroStatProfile)
        );

        Button openDataBtn = new Button("Gérer Données & Générateur →");
        openDataBtn.getStyleClass().add("btn-white");
        openDataBtn.setMaxWidth(Double.MAX_VALUE);
        openDataBtn.setOnAction(e -> showView(dataManagementController.getRoot(), btnData));

        card.getChildren().addAll(topMeta, emblem, centerTitles, statsRow, openDataBtn);
        return card;
    }

    private VBox createHeroStatPill(String caption, Label valueLbl) {
        VBox wrapper = new VBox(4);
        wrapper.setAlignment(Pos.CENTER);
        HBox.setHgrow(wrapper, Priority.ALWAYS);

        Label capLbl = new Label(caption);
        capLbl.setStyle("-fx-text-fill: #DBEAFE; -fx-font-size: 10.5px;");

        valueLbl.setStyle("-fx-text-fill: #0B63F6; -fx-font-size: 13px; -fx-font-weight: bold;");
        StackPane pill = new StackPane(valueLbl);
        pill.getStyleClass().add("hero-stat-pill");
        pill.setMaxWidth(Double.MAX_VALUE);

        wrapper.getChildren().addAll(capLbl, pill);
        return wrapper;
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

        savedVersionsCombo.setPromptText("Versions sauvegardées...");
        savedVersionsCombo.setPrefWidth(240);

        Button loadCandBtn = new Button("Charger Version");
        loadCandBtn.getStyleClass().add("btn-soft");
        loadCandBtn.setOnAction(e -> handleLoadCandidate());

        FlowPane actionRow = new FlowPane(10, 8);
        actionRow.setAlignment(Pos.CENTER_LEFT);
        actionRow.getChildren().addAll(runBtn, saveCandBtn, new Label("Historique :"), savedVersionsCombo, loadCandBtn);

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
        dragScoreBanner.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #0B63F6; -fx-background-color: #EFF6FF; -fx-padding: 7 12; -fx-background-radius: 8px;");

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

    // [NOTE] Exécute l'algorithme sélectionné (Glouton ou Branch and Bound) sur la semaine active et affiche le résultat.
    private void handleRunOptimization() {
        String err = algorithmSettingsController.validateInputs();
        if (err != null && !err.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Paramètres invalides", err);
            return;
        }
        HospitalWeek week = dataService.getCurrentWeek();
        OptimizationProblem problem = dataService.getCurrentProblem();
        if (week == null || problem == null) {
            setFeedback("Aucune semaine chargée à optimiser.", true);
            return;
        }

        GreedyScheduleConstructor greedyConstructor = new GreedyScheduleConstructor(week.startsOn());
        ScheduleSnapshot.Algorithm algMeta = algorithmSettingsController.buildAlgorithmMetadata();
        Optimizer optimizer;
        if ("greedy.v1".equals(algMeta.code())) {
            optimizer = new GreedyOptimizer(greedyConstructor);
        } else if ("bb.v1".equals(algMeta.code())) {
            optimizer = new BranchAndBoundOptimizer(week.startsOn());
        } else if ("sa.v1".equals(algMeta.code())) {
            optimizer = new SimulatedAnnealingOptimizer(
                    algorithmSettingsController.buildCoolingSchedule(),
                    algorithmSettingsController.isSaAutoCalibrateEnabled(),
                    algorithmSettingsController.isSaReheatingEnabled());
        } else {
            showAlert(Alert.AlertType.INFORMATION, "Moteur en attente",
                    "Le moteur \"" + algMeta.name() + "\" n'est pas encore intégré dans le projet.\n"
                    + "Il sera raccordé dès réception du module correspondant.\n\n"
                    + "Vous pouvez déjà exécuter Glouton, Branch and Bound ou Recuit Simulé.");
            return;
        }

        try {
            OptimizationParameters params = algorithmSettingsController.buildOptimizationParameters();
            FitnessEvaluator evaluator = algorithmSettingsController.buildFitnessEvaluator();
            Schedule initial = greedyConstructor.construct(problem, evaluator);
            StoppingPolicy policy = algorithmSettingsController.buildStoppingPolicy();
            RunControl control = new RunControl();

            OptimizationRequest req = new OptimizationRequest(
                    problem, params, evaluator, initial, Set.of(), policy, control);
            OptimizationResult result = optimizer.optimize(req, new ProgressListener() {
                @Override
                public void onProgress(OptimizationProgress progress) {
                    // Progression suivie en fin de calcul
                }
            });

            dataService.setCurrentResult(result);
            String summary = String.format(
                    "%s terminé (%s) • Violations dures : %d • Coût souple : %.2f • Durée : %d ms",
                    optimizer.getName(),
                    result.status().name(),
                    result.bestFitness().hardViolations(),
                    result.bestFitness().softCost(),
                    result.wallElapsed().toMillis());
            optimizationSummaryLabel.setText(summary);
            setFeedback(summary, result.bestFitness().hardViolations() > 0);
            showView(planningView, btnCalendar);
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Erreur d'optimisation", ex.getMessage());
            setFeedback("Erreur d'optimisation : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Sauvegarde le planning optimisé courant dans le repository actif (PostgreSQL ou Mémoire).
    private void handleSaveCandidate() {
        if (dataService.getCurrentResult() == null) {
            showAlert(Alert.AlertType.INFORMATION, "Aucun planning", "Lancez d'abord une optimisation avant de sauvegarder un candidat.");
            return;
        }
        try {
            ScheduleSnapshot.Algorithm alg = algorithmSettingsController.buildAlgorithmMetadata();
            OptimizationParameters params = algorithmSettingsController.buildOptimizationParameters();
            String code = "SCH-" + alg.code().replace(".", "-").toUpperCase() + "-" + (System.currentTimeMillis() % 100000);
            dataService.saveCurrentCandidate(code, alg, algorithmSettingsController.buildParametersJson(), params.seed());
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
                Optimizer rescheduler = new SimulatedAnnealingOptimizer(
                        algorithmSettingsController.buildCoolingSchedule(),
                        algorithmSettingsController.isSaAutoCalibrateEnabled(),
                        algorithmSettingsController.isSaReheatingEnabled());
                HospitalDataService.RescheduleOutcome out = dataService.rescheduleDoctorAbsence(
                        docCode, dayIdx, rescheduler,
                        algorithmSettingsController.buildOptimizationParameters(),
                        algorithmSettingsController.buildFitnessEvaluator(),
                        algorithmSettingsController.buildStoppingPolicy());
                String msg = String.format(
                        Locale.US,
                        "Replanification Absence (%s, %s) : %d rendez-vous modifiés • %d verrou(s) préservé(s) • Violations : %d • Coût : %.2f",
                        docCode, dayCombo.getValue(), out.changedBookings(), out.preservedLocks(),
                        out.result().bestFitness().hardViolations(), out.result().bestFitness().softCost());
                dragScoreBanner.setText(msg);
                setFeedback(msg, out.result().bestFitness().hardViolations() > 0);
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
                Optimizer rescheduler = new SimulatedAnnealingOptimizer(
                        algorithmSettingsController.buildCoolingSchedule(),
                        algorithmSettingsController.isSaAutoCalibrateEnabled(),
                        algorithmSettingsController.isSaReheatingEnabled());
                HospitalDataService.RescheduleOutcome out = dataService.rescheduleUrgentArrival(
                        nameField.getText(), specCombo.getValue(), durCombo.getValue(), dayIdx,
                        rescheduler,
                        algorithmSettingsController.buildOptimizationParameters(),
                        algorithmSettingsController.buildFitnessEvaluator(),
                        algorithmSettingsController.buildStoppingPolicy());
                String msg = String.format(
                        Locale.US,
                        "Replanification Urgence (%s) : %d rendez-vous modifiés • %d verrou(s) préservé(s) • Violations : %d • Coût : %.2f",
                        nameField.getText().trim(), out.changedBookings(), out.preservedLocks(),
                        out.result().bestFitness().hardViolations(), out.result().bestFitness().softCost());
                dragScoreBanner.setText(msg);
                setFeedback(msg, out.result().bestFitness().hardViolations() > 0);
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "Erreur d'arrivée urgente", ex.getMessage());
            }
        }
    }

    // [NOTE] Imprime la fiche de convocation du rendez-vous sélectionné via javafx.print.PrinterJob.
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
    private void showDatabaseDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Connexion PostgreSQL");
        dialog.setHeaderText("Configurez la connexion à la base de données PostgreSQL.");

        ButtonType connectBtnType = new ButtonType("Tester & Connecter", ButtonBar.ButtonData.OK_DONE);
        ButtonType offlineBtnType = new ButtonType("Mode Mémoire (Hors-ligne)", ButtonBar.ButtonData.OTHER);
        dialog.getDialogPane().getButtonTypes().addAll(connectBtnType, offlineBtnType, ButtonType.CANCEL);

        DatabaseConfig current = dataService.getActiveDbConfig();
        TextField urlField = new TextField(current.getJdbcUrl());
        urlField.setPrefWidth(430);
        TextField userField = new TextField(current.getUser());
        PasswordField passField = new PasswordField();
        passField.setText(current.getPassword());
        passField.setPromptText("Mot de passe de la base de données");

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(16));
        grid.add(new Label("URL JDBC :"), 0, 0);
        grid.add(urlField, 1, 0);
        grid.add(new Label("Utilisateur :"), 0, 1);
        grid.add(userField, 1, 1);
        grid.add(new Label("Mot de passe :"), 0, 2);
        grid.add(passField, 1, 2);
        dialog.getDialogPane().setContent(grid);

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isPresent()) {
            ButtonType choice = result.get();
            if (choice == connectBtnType) {
                try {
                    DatabaseConfig cfg = new DatabaseConfig(urlField.getText(), userField.getText(), passField.getText());
                    dataService.connectToPostgres(cfg);
                    setFeedback("Connecté à PostgreSQL (" + cfg.getUser() + ") !", false);
                } catch (Exception ex) {
                    showAlert(Alert.AlertType.ERROR, "Échec de connexion PostgreSQL",
                            "Impossible de se connecter à PostgreSQL :\n" + ex.getMessage());
                    setFeedback("Échec connexion PostgreSQL : " + ex.getMessage(), true);
                }
            } else if (choice == offlineBtnType) {
                dataService.switchToInMemoryMode();
                setFeedback("Basculé en Mode Mémoire (hors-ligne).", false);
            }
        }
    }

    // [NOTE] Charge la semaine demandée (code hôpital + lundi) depuis le repository actif via HospitalDataService.
    private void handleLoadWeek() {
        String code = hospitalCodeField.getText().trim();
        LocalDate monday = DemoInstanceFactory.ensureMonday(mondayDatePicker.getValue());
        mondayDatePicker.setValue(monday);
        if (code.isEmpty()) {
            setFeedback("Saisissez un code hôpital (ex: CHU-DEMO).", true);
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
        HospitalWeekJsonCodec.DatasetMetadata meta = dataService.getLastDatasetMetadata();

        dbModeBadge.getStyleClass().removeAll("badge-db-on", "badge-db-off");
        if (dataService.isPostgresConnected()) {
            dbModeBadge.setText("● PostgreSQL");
            dbModeBadge.getStyleClass().add("badge-db-on");
        } else {
            dbModeBadge.setText("● Mode Mémoire");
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

            String friendlySource = meta.source();
            if ("DemoInstanceFactory".equals(friendlySource)) {
                friendlySource = "Démonstration";
            } else if ("InstanceGenerator".equals(friendlySource)) {
                friendlySource = "Générateur";
            }

            kpiDatasetVal.setText(meta.profile());
            kpiDatasetSub.setText(friendlySource + (meta.seed() != null ? " • graine " + meta.seed() : ""));

            heroWeekBadge.setText("Sem. " + week.startsOn().format(SHORT_DATE_FMT));
            heroPrimaryTitle.setText(week.hospital().name());
            heroSubtitle.setText(week.hospital().code() + " • " + friendlySource);
            heroStatRequests.setText(String.valueOf(totalReqs));
            heroStatSeed.setText(meta.seed() == null ? "Démo" : String.valueOf(meta.seed()));
            heroStatProfile.setText(meta.profile());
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

        int[] totalByDay = new int[5];
        int[] urgentByDay = new int[5];
        ZoneId zone = week.hospital().timeZone();
        LocalDate monday = week.startsOn();

        for (HospitalWeek.Request r : week.requests()) {
            if (!r.availability().isEmpty()) {
                LocalDate d = LocalDateTime.ofInstant(r.availability().get(0).startsAt(), zone).toLocalDate();
                long day = ChronoUnit.DAYS.between(monday, d);
                if (day >= 0 && day < 5) {
                    totalByDay[(int) day]++;
                    if (r.urgency() != HospitalWeek.Urgency.ROUTINE) {
                        urgentByDay[(int) day]++;
                    }
                }
            }
        }

        XYChart.Series<String, Number> sTotal = new XYChart.Series<>();
        sTotal.setName("Demandes par jour");
        XYChart.Series<String, Number> sUrg = new XYChart.Series<>();
        sUrg.setName("Urgentes & Prioritaires");

        for (int i = 0; i < 5; i++) {
            sTotal.getData().add(new XYChart.Data<>(DAY_NAMES[i], totalByDay[i]));
            sUrg.getData().add(new XYChart.Data<>(DAY_NAMES[i], urgentByDay[i]));
        }
        weeklyActivityChart.getData().addAll(sTotal, sUrg);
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

            StackPane avatar = UiIcons.initialsAvatar(patName, "#EFF6FF", "#0B63F6", 34);

            VBox info = new VBox(1);
            Label nameLbl = new Label(patName);
            nameLbl.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px; -fx-text-fill: #0F172A;");
            Label metaLbl = new Label(req.specialtyCode() + " • " + req.durationMinutes() + " min");
            metaLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748B;");
            info.getChildren().addAll(nameLbl, metaLbl);

            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);

            Label winLbl = new Label(winStr);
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
        infoBox.setStyle("-fx-background-color: #EFF6FF; -fx-padding: 10 13; -fx-background-radius: 11px;");
        StackPane iconWrap = new StackPane(UiIcons.icon(UiIcons.PULSE, 18, "#0B63F6"));
        VBox texts = new VBox(1);
        Label h = new Label(week.requests().size() + " demande(s) et " + week.doctors().size() + " médecin(s) chargés");
        h.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #0B63F6;");
        Label d = new Label(absences + " absence(s) médecin déclarée(s) sur la semaine • " + week.rooms().size() + " salle(s) disponible(s).");
        d.setStyle("-fx-font-size: 11px; -fx-text-fill: #334155;");
        texts.getChildren().addAll(h, d);
        infoBox.getChildren().addAll(iconWrap, texts);
        overviewAlertsContainer.getChildren().add(infoBox);

        String[] avatarBgs = {"#DBEAFE", "#CCFBF1", "#EDE9FE", "#FEF3C7"};
        String[] avatarFgs = {"#0B63F6", "#0F766E", "#6D28D9", "#B45309"};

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
            deptPill.setStyle("-fx-background-color: #EFF4FB; -fx-text-fill: #0B63F6; -fx-font-weight: bold; -fx-font-size: 10.5px; -fx-padding: 3 9; -fx-background-radius: 10px;");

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
