package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.branchandbound.BranchAndBoundOptimizer;
import com.hospitalscheduler.optimization.config.OptimizationConfiguration;
import com.hospitalscheduler.optimization.genetic.GeneticConfig;
import com.hospitalscheduler.optimization.genetic.GeneticOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingLocalImprover;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer;
import com.hospitalscheduler.optimization.simulatedAnnealing.CoolingSchedule;
import com.hospitalscheduler.optimization.simulatedAnnealing.GeometricCooling;
import com.hospitalscheduler.optimization.simulatedAnnealing.LinearCooling;
import com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer;
import com.hospitalscheduler.optimization.tabu.TabuSearchConfig;
import com.hospitalscheduler.optimization.tabu.TabuSearchOptimizer;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Panneau de configuration des algorithmes d'optimisation :
 * - Sélection parmi les 7 méthodes d'optimisation et leurs paramètres dédiés
 * - Budget de calcul (graine, itérations max, temps max)
 * - Pondération des coûts souples (urgence, temps morts, équilibre de charge)
 * - Validation des saisies et génération de la configuration JSON
 */
public final class AlgorithmSettingsController {

    private final VBox rootNode = new VBox(16);

    private final ComboBox<String> methodCombo = new ComboBox<>();
    private final StackPane methodParamsStack = new StackPane();

    private final VBox greedyParamsBox = new VBox(10);
    private final VBox bbParamsBox = new VBox(10);
    private final VBox hcParamsBox = new VBox(10);
    private final VBox saParamsBox = new VBox(10);
    private final VBox tabuParamsBox = new VBox(10);
    private final VBox gaParamsBox = new VBox(10);
    private final VBox memeticParamsBox = new VBox(10);

    // Recuit Simulé
    private final TextField saT0Field = new TextField("100.0");
    private final TextField saAlphaField = new TextField("0.95");
    private final ComboBox<String> saCoolingCombo = new ComboBox<>();
    private final CheckBox saAutoCalibrateCheck = new CheckBox("Calibration automatique de T0");
    private final CheckBox saReheatingCheck = new CheckBox("Activer réchauffage en cas de stagnation");

    // Hill Climbing
    private final ComboBox<String> hcVariantCombo = new ComboBox<>();
    private final Spinner<Integer> hcRestartsSpinner = new Spinner<>(0, 50, 5);

    // Algorithme Génétique
    private final Spinner<Integer> gaPopulationSpinner = new Spinner<>(10, 500, 100);
    private final TextField gaMutationRateField = new TextField("0.05");
    private final ComboBox<String> gaCrossoverCombo = new ComboBox<>();
    private final ComboBox<String> gaSelectionCombo = new ComboBox<>();

    // Recherche Tabou
    private final Spinner<Integer> tabuTenureSpinner = new Spinner<>(5, 100, 15);
    private final CheckBox tabuAspirationCheck = new CheckBox("Activer critère d'aspiration");
    private final CheckBox tabuDiversificationCheck = new CheckBox("Activer diversification sur stagnation");

    // Poids fitness souple
    private final Slider urgencyWeightSlider = new Slider(0, 10, 5);
    private final Slider idleGapsWeightSlider = new Slider(0, 10, 3);
    private final Slider balanceWeightSlider = new Slider(0, 10, 2);

    // Budget & Reproductibilité
    private final TextField seedField = new TextField("42");
    private final Spinner<Integer> maxIterationsSpinner = new Spinner<>(1, 100000, 1000);
    private final Spinner<Integer> maxTimeSecondsSpinner = new Spinner<>(1, 300, 30);

    // Validation + aperçu JSON
    private final Label validationErrorLabel = new Label();
    private final TextArea jsonPreviewArea = new TextArea();

    public AlgorithmSettingsController() {
        buildUI();
        updateJsonPreview();
    }

    public VBox getRoot() {
        return rootNode;
    }

    // [NOTE] Construit l'écran Optimisation : choix de la méthode, budget, pondérations et aperçu de configuration.
    private void buildUI() {
        rootNode.setPadding(new Insets(20, 26, 26, 26));
        rootNode.setSpacing(16);
        rootNode.setStyle("-fx-background-color: transparent;");

        VBox headerBox = new VBox(3);
        Label title = new Label("Optimisation & Paramètres des Algorithmes");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("Choisissez une méthode d'optimisation, ajustez ses paramètres et lancez le calcul du planning.");
        subtitle.getStyleClass().add("page-subtitle");
        headerBox.getChildren().addAll(title, subtitle);

        // 1. Carte méthode + paramètres spécifiques
        VBox methodCard = new VBox(12);
        methodCard.getStyleClass().add("card");
        methodCard.setPadding(new Insets(18, 20, 18, 20));

        Label methodLbl = new Label("Méthode d'optimisation");
        methodLbl.getStyleClass().add("card-title");
        methodCombo.getItems().addAll(
                "1. Glouton (Disponible)",
                "2. Branch and Bound — Exact <= 15 (Disponible)",
                "3. Recuit Simulé (Disponible)",
                "4. Hill Climbing (Disponible)",
                "5. Recherche Tabou (Disponible)",
                "6. Algorithme Génétique (Disponible)",
                "7. Algorithme Mémétique (Disponible)"
        );
        methodCombo.setValue("1. Glouton (Disponible)");
        methodCombo.setPrefWidth(390);

        setupSpecificMethodPanels();

        methodCombo.setOnAction(e -> {
            String val = methodCombo.getValue();
            if (val.contains("Recuit")) showPanel(saParamsBox);
            else if (val.contains("Hill")) showPanel(hcParamsBox);
            else if (val.contains("Génétique")) showPanel(gaParamsBox);
            else if (val.contains("Tabou")) showPanel(tabuParamsBox);
            else if (val.contains("Branch")) showPanel(bbParamsBox);
            else if (val.contains("Mémétique")) showPanel(memeticParamsBox);
            else showPanel(greedyParamsBox);
            updateJsonPreview();
        });

        methodCard.getChildren().addAll(methodLbl, methodCombo, methodParamsStack);

        // 2. Grille 2 colonnes : Budget + Poids
        VBox coreParamsBox = new VBox(12);
        coreParamsBox.getStyleClass().add("card");
        coreParamsBox.setPadding(new Insets(18, 20, 18, 20));
        HBox.setHgrow(coreParamsBox, Priority.ALWAYS);

        Label coreLbl = new Label("Budget & Reproductibilité");
        coreLbl.getStyleClass().add("card-title");

        maxIterationsSpinner.setEditable(true);
        maxIterationsSpinner.setPrefWidth(120);
        maxTimeSecondsSpinner.setEditable(true);
        maxTimeSecondsSpinner.setPrefWidth(100);
        seedField.setPrefWidth(100);

        seedField.textProperty().addListener((o, a, b) -> updateJsonPreview());
        maxIterationsSpinner.valueProperty().addListener((o, a, b) -> updateJsonPreview());
        maxTimeSecondsSpinner.valueProperty().addListener((o, a, b) -> updateJsonPreview());

        GridPane coreGrid = new GridPane();
        coreGrid.setHgap(14);
        coreGrid.setVgap(10);
        coreGrid.add(new Label("Graine aléatoire :"), 0, 0);
        coreGrid.add(seedField, 1, 0);
        coreGrid.add(new Label("Itérations maximum :"), 0, 1);
        coreGrid.add(maxIterationsSpinner, 1, 1);
        coreGrid.add(new Label("Budget temps (secondes) :"), 0, 2);
        coreGrid.add(maxTimeSecondsSpinner, 1, 2);
        coreParamsBox.getChildren().addAll(coreLbl, coreGrid);

        VBox weightsBox = new VBox(12);
        weightsBox.getStyleClass().add("card");
        weightsBox.setPadding(new Insets(18, 20, 18, 20));
        HBox.setHgrow(weightsBox, Priority.ALWAYS);

        Label weightsLbl = new Label("Pondération de la Qualité du Planning");
        weightsLbl.getStyleClass().add("card-title");

        configureSlider(urgencyWeightSlider);
        configureSlider(idleGapsWeightSlider);
        configureSlider(balanceWeightSlider);

        GridPane wg = new GridPane();
        wg.setHgap(14);
        wg.setVgap(8);
        wg.add(new Label("Priorité Urgence :"), 0, 0);
        wg.add(urgencyWeightSlider, 1, 0);
        wg.add(new Label("Réduction des trous :"), 0, 1);
        wg.add(idleGapsWeightSlider, 1, 1);
        wg.add(new Label("Équilibre de charge :"), 0, 2);
        wg.add(balanceWeightSlider, 1, 2);
        weightsBox.getChildren().addAll(weightsLbl, wg);

        HBox twoColRow = new HBox(16, coreParamsBox, weightsBox);

        // 3. Résumé de configuration JSON
        VBox jsonBox = new VBox(8);
        jsonBox.getStyleClass().add("card");
        jsonBox.setPadding(new Insets(16, 20, 16, 20));
        Label jsonLbl = new Label("Résumé de la configuration (JSON)");
        jsonLbl.getStyleClass().add("card-title");
        jsonPreviewArea.setEditable(false);
        jsonPreviewArea.setPrefRowCount(3);
        jsonPreviewArea.setWrapText(true);
        jsonPreviewArea.setStyle("-fx-font-family: Consolas; -fx-font-size: 12px;");
        validationErrorLabel.setTextFill(Color.web("#DC2626"));
        validationErrorLabel.setStyle("-fx-font-weight: bold;");
        jsonBox.getChildren().addAll(jsonLbl, jsonPreviewArea, validationErrorLabel);

        rootNode.getChildren().addAll(headerBox, methodCard, twoColRow, jsonBox);
    }

    private void configureSlider(Slider s) {
        s.setShowTickLabels(true);
        s.setShowTickMarks(true);
        s.setMajorTickUnit(2);
        s.setMinorTickCount(1);
        s.setSnapToTicks(true);
        s.setPrefWidth(260);
        s.valueProperty().addListener((o, a, b) -> updateJsonPreview());
    }

    // [NOTE] Crée les 7 panneaux de réglages spécifiques affichés dynamiquement selon la méthode choisie.
    private void setupSpecificMethodPanels() {
        String panelStyle = "-fx-background-color: #F8FAFC; -fx-padding: 12px; -fx-background-radius: 6px; -fx-border-color: #E2E8F0; -fx-border-radius: 6px;";
        String titleStyle = "-fx-font-weight: bold; -fx-text-fill: #334155;";

        greedyParamsBox.setStyle(panelStyle);
        Label grTitle = new Label("Glouton : trie les demandes par urgence décroissante puis place chacune sur le premier créneau libre de 15 min.");
        grTitle.setWrapText(true);
        grTitle.setStyle(titleStyle);
        greedyParamsBox.getChildren().add(grTitle);

        bbParamsBox.setStyle(panelStyle);
        Label bbTitle = new Label("Branch and Bound (Exact) : recommandé pour les petites instances (<= 15 demandes) avec preuve d'optimalité ou d'infaisabilité.");
        bbTitle.setWrapText(true);
        bbTitle.setStyle(titleStyle);
        bbParamsBox.getChildren().add(bbTitle);

        saParamsBox.setStyle(panelStyle);
        Label saTitle = new Label("Paramètres du Recuit Simulé :");
        saTitle.setStyle(titleStyle);
        saCoolingCombo.getItems().addAll("GEOMETRIC", "LINEAR");
        saCoolingCombo.setValue("GEOMETRIC");
        saT0Field.textProperty().addListener((o, a, b) -> updateJsonPreview());
        saAlphaField.textProperty().addListener((o, a, b) -> updateJsonPreview());
        saCoolingCombo.setOnAction(e -> updateJsonPreview());
        saAutoCalibrateCheck.setOnAction(e -> updateJsonPreview());
        saReheatingCheck.setOnAction(e -> updateJsonPreview());

        GridPane saGrid = new GridPane();
        saGrid.setHgap(15);
        saGrid.setVgap(8);
        saGrid.add(new Label("Température initiale (T0 > 0) :"), 0, 0);
        saGrid.add(saT0Field, 1, 0);
        saGrid.add(new Label("Taux refroidissement (0 < alpha < 1) :"), 0, 1);
        saGrid.add(saAlphaField, 1, 1);
        saGrid.add(new Label("Schéma refroidissement :"), 0, 2);
        saGrid.add(saCoolingCombo, 1, 2);
        saParamsBox.getChildren().addAll(saTitle, saGrid, saAutoCalibrateCheck, saReheatingCheck);

        hcParamsBox.setStyle(panelStyle);
        Label hcTitle = new Label("Paramètres du Hill Climbing :");
        hcTitle.setStyle(titleStyle);
        hcVariantCombo.getItems().addAll("STEEPEST_DESCENT", "FIRST_IMPROVEMENT");
        hcVariantCombo.setValue("STEEPEST_DESCENT");
        hcVariantCombo.setOnAction(e -> updateJsonPreview());
        hcRestartsSpinner.valueProperty().addListener((o, a, b) -> updateJsonPreview());
        hcParamsBox.getChildren().addAll(hcTitle, new HBox(15, new Label("Variante :"), hcVariantCombo, new Label("Restarts :"), hcRestartsSpinner));

        gaParamsBox.setStyle(panelStyle);
        Label gaTitle = new Label("Paramètres de l'Algorithme Génétique :");
        gaTitle.setStyle(titleStyle);
        gaCrossoverCombo.getItems().addAll("ONE_POINT", "UNIFORM");
        gaCrossoverCombo.setValue("ONE_POINT");
        gaSelectionCombo.getItems().addAll("TOURNAMENT", "ROULETTE");
        gaSelectionCombo.setValue("TOURNAMENT");
        gaPopulationSpinner.valueProperty().addListener((o, a, b) -> updateJsonPreview());
        gaMutationRateField.textProperty().addListener((o, a, b) -> updateJsonPreview());
        gaCrossoverCombo.setOnAction(e -> updateJsonPreview());
        gaSelectionCombo.setOnAction(e -> updateJsonPreview());
        gaParamsBox.getChildren().addAll(gaTitle,
                new HBox(15, new Label("Population :"), gaPopulationSpinner, new Label("Mutation :"), gaMutationRateField),
                new HBox(15, new Label("Croisement :"), gaCrossoverCombo, new Label("Sélection :"), gaSelectionCombo));

        tabuParamsBox.setStyle(panelStyle);
        Label tabuTitle = new Label("Paramètres de la Recherche Tabou :");
        tabuTitle.setStyle(titleStyle);
        tabuAspirationCheck.setSelected(true);
        tabuTenureSpinner.valueProperty().addListener((o, a, b) -> updateJsonPreview());
        tabuAspirationCheck.setOnAction(e -> updateJsonPreview());
        tabuDiversificationCheck.setOnAction(e -> updateJsonPreview());
        tabuParamsBox.getChildren().addAll(tabuTitle, new HBox(15, new Label("Tenure :"), tabuTenureSpinner, tabuAspirationCheck, tabuDiversificationCheck));

        memeticParamsBox.setStyle(panelStyle);
        Label memTitle = new Label("Algorithme Mémétique : hybridation Algorithme Génétique + recherche locale sur les meilleurs candidats.");
        memTitle.setWrapText(true);
        memTitle.setStyle(titleStyle);
        memeticParamsBox.getChildren().add(memTitle);

        methodParamsStack.getChildren().addAll(greedyParamsBox, bbParamsBox, saParamsBox, hcParamsBox, gaParamsBox, tabuParamsBox, memeticParamsBox);
        showPanel(greedyParamsBox);
    }

    private void showPanel(VBox panel) {
        for (Node n : methodParamsStack.getChildren()) {
            n.setVisible(false);
            n.setManaged(false);
        }
        panel.setVisible(true);
        panel.setManaged(true);
    }

    // [NOTE] Construit l'objet OptimizationParameters(seed, maxIterations) envoyé aux moteurs.
    public OptimizationParameters buildOptimizationParameters() {
        long seed = parseLongOrDefault(seedField.getText(), 42L);
        int maxIter = maxIterationsSpinner.getValue() != null ? maxIterationsSpinner.getValue() : 1000;
        return new OptimizationParameters(seed, Math.max(0, maxIter));
    }

    // [NOTE] Construit la politique d'arrêt (itérations max + budget temps) exigée par OptimizationRequest.
    public StoppingPolicy buildStoppingPolicy() {
        OptimizationParameters params = buildOptimizationParameters();
        int maxSeconds = maxTimeSecondsSpinner.getValue() != null ? maxTimeSecondsSpinner.getValue() : 30;
        return new StoppingPolicy(
                params.maxIterations(),
                Optional.of(Duration.ofSeconds(Math.max(1, maxSeconds))),
                OptionalInt.empty());
    }

    // [NOTE] Retourne les métadonnées (code, nom, version) de la méthode sélectionnée pour la sauvegarde DB.
    public ScheduleSnapshot.Algorithm buildAlgorithmMetadata() {
        String val = methodCombo.getValue();
        if (val.contains("Branch")) return new ScheduleSnapshot.Algorithm("bb.v1", "Branch and Bound", "1");
        if (val.contains("Recuit")) return new ScheduleSnapshot.Algorithm("sa.v1", "Simulated Annealing", "1");
        if (val.contains("Hill")) return new ScheduleSnapshot.Algorithm("hc.v1", "Hill Climbing", "1");
        if (val.contains("Génétique")) return new ScheduleSnapshot.Algorithm("ga.v1", "Genetic Algorithm", "1");
        if (val.contains("Tabou")) return new ScheduleSnapshot.Algorithm("tabu.v1", "Tabu Search", "1");
        if (val.contains("Mémétique")) return new ScheduleSnapshot.Algorithm("memetic.v1", "Memetic Algorithm", "1");
        return new ScheduleSnapshot.Algorithm("greedy.v1", "Greedy", "1");
    }

    // [NOTE] Construit l'évaluateur de fitness officiel (DefaultFitnessEvaluator) avec les 3 curseurs de pondération.
    public FitnessEvaluator buildFitnessEvaluator() {
        return new DefaultFitnessEvaluator(
                urgencyWeightSlider.getValue(),
                idleGapsWeightSlider.getValue(),
                balanceWeightSlider.getValue()
        );
    }

    // [NOTE] Construit la stratégie de refroidissement (GeometricCooling ou LinearCooling) pour le Recuit Simulé.
    public CoolingSchedule buildCoolingSchedule() {
        double t0 = parseDoubleOrDefault(saT0Field.getText(), 100.0);
        if (t0 <= 0.0) t0 = 100.0;
        double minT = Math.min(0.01, t0 * 0.01);
        if ("LINEAR".equals(saCoolingCombo.getValue())) {
            int maxIter = maxIterationsSpinner.getValue() != null ? maxIterationsSpinner.getValue() : 1000;
            return LinearCooling.overSteps(t0, minT, Math.max(1, maxIter));
        }
        double alpha = parseDoubleOrDefault(saAlphaField.getText(), 0.95);
        if (alpha <= 0.0 || alpha >= 1.0) alpha = 0.95;
        return new GeometricCooling(t0, alpha, minT);
    }

    public boolean isSaAutoCalibrateEnabled() {
        return saAutoCalibrateCheck.isSelected();
    }

    public boolean isSaReheatingEnabled() {
        return saReheatingCheck.isSelected();
    }

    // [NOTE] Construit la configuration TabuSearchConfig à partir des champs UI.
    public TabuSearchConfig buildTabuConfig() {
        int tenure = tabuTenureSpinner.getValue() != null ? tabuTenureSpinner.getValue() : 15;
        return new TabuSearchConfig(
                Math.max(1, tenure),
                tabuAspirationCheck.isSelected(),
                tabuDiversificationCheck.isSelected(),
                20);
    }

    // [NOTE] Construit la configuration GeneticConfig à partir des champs UI (population, mutation, croisement, sélection).
    public GeneticConfig buildGeneticConfig() {
        int pop = gaPopulationSpinner.getValue() != null ? gaPopulationSpinner.getValue() : 30;
        double mut = parseDoubleOrDefault(gaMutationRateField.getText(), 0.2);
        if (mut < 0.0 || mut > 1.0) mut = 0.2;
        GeneticConfig.Selection sel = "ROULETTE".equals(gaSelectionCombo.getValue())
                ? GeneticConfig.Selection.ROULETTE
                : GeneticConfig.Selection.TOURNAMENT;
        GeneticConfig.Crossover cross = "ONE_POINT".equals(gaCrossoverCombo.getValue())
                ? GeneticConfig.Crossover.ONE_POINT
                : GeneticConfig.Crossover.UNIFORM;
        int elite = Math.min(2, Math.max(1, pop / 10));
        return new GeneticConfig(
                Math.max(4, pop),
                GeneticConfig.Initialization.MIXED,
                sel,
                Math.min(3, Math.max(1, pop)),
                cross,
                0.8,
                mut,
                elite,
                32,
                16,
                0.2,
                20);
    }

    // [NOTE] Construit l'OptimizationConfiguration officiel exigé par DefaultOptimizationService (greedy.v1, bb.v1, ga.v1).
    public OptimizationConfiguration buildOptimizationConfiguration(String algorithmId) {
        OptimizationParameters params = buildOptimizationParameters();
        int maxSeconds = maxTimeSecondsSpinner.getValue() != null ? maxTimeSecondsSpinner.getValue() : 30;
        OptimizationConfiguration.Weights weights = new OptimizationConfiguration.Weights(
                urgencyWeightSlider.getValue(),
                idleGapsWeightSlider.getValue(),
                balanceWeightSlider.getValue());
        String engineJson = "{}";
        if ("ga.v1".equals(algorithmId)) {
            GeneticConfig gc = buildGeneticConfig();
            engineJson = String.format(
                    Locale.US,
                    "{\"populationSize\":%d,\"initialization\":\"%s\",\"selection\":\"%s\",\"tournamentSize\":%d,"
                    + "\"crossover\":\"%s\",\"crossoverProbability\":%.2f,\"mutationProbability\":%.4f,"
                    + "\"eliteCount\":%d,\"repairAttempts\":%d,\"samplingAttempts\":%d,"
                    + "\"localImprovementFraction\":%.2f,\"localEvaluationQuota\":%d}",
                    gc.populationSize(), gc.initialization().name(), gc.selection().name(), gc.tournamentSize(),
                    gc.crossover().name(), gc.crossoverProbability(), gc.mutationProbability(),
                    gc.eliteCount(), gc.repairAttempts(), gc.samplingAttempts(),
                    gc.localImprovementFraction(), gc.localEvaluationQuota());
        }
        return new OptimizationConfiguration(
                algorithmId,
                params.seed(),
                params.maxIterations(),
                Optional.of(Duration.ofSeconds(Math.max(1, maxSeconds))),
                OptionalInt.empty(),
                weights,
                "structural-seed.v1",
                engineJson);
    }

    // [NOTE] Instancie le moteur d'optimisation correspondant parmi les 7 algorithmes disponibles.
    public Optimizer buildSelectedOptimizer(LocalDate monday) {
        ScheduleSnapshot.Algorithm algMeta = buildAlgorithmMetadata();
        String code = algMeta.code();
        if ("greedy.v1".equals(code)) {
            return new GreedyOptimizer(new GreedyScheduleConstructor(monday));
        }
        if ("bb.v1".equals(code)) {
            return new BranchAndBoundOptimizer(monday);
        }
        if ("sa.v1".equals(code)) {
            return new SimulatedAnnealingOptimizer(
                    buildCoolingSchedule(),
                    isSaAutoCalibrateEnabled(),
                    isSaReheatingEnabled());
        }
        if ("hc.v1".equals(code)) {
            HillClimbingOptimizer.SelectionStrategy strategy = "FIRST_IMPROVEMENT".equals(hcVariantCombo.getValue())
                    ? HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT
                    : HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT;
            int restarts = hcRestartsSpinner.getValue() != null ? hcRestartsSpinner.getValue() : 5;
            return new HillClimbingOptimizer(monday, strategy, Math.max(0, restarts));
        }
        if ("tabu.v1".equals(code)) {
            return new TabuSearchOptimizer(monday, buildTabuConfig());
        }
        if ("ga.v1".equals(code)) {
            return new GeneticOptimizer(monday, buildGeneticConfig());
        }
        if ("memetic.v1".equals(code)) {
            return new GeneticOptimizer(monday, buildGeneticConfig(), new HillClimbingLocalImprover());
        }
        return new GreedyOptimizer(new GreedyScheduleConstructor(monday));
    }

    // [NOTE] Génère la chaîne JSON de configuration sauvegardée avec le planning candidat.
    public String buildParametersJson() {
        OptimizationParameters core = buildOptimizationParameters();
        String method = methodCombo.getValue();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US,
                "{\"maxIterations\":%d,\"maxTimeSeconds\":%d,\"weights\":{\"urgency\":%.1f,\"idleGaps\":%.1f,\"balance\":%.1f}",
                core.maxIterations(), maxTimeSecondsSpinner.getValue(),
                urgencyWeightSlider.getValue(), idleGapsWeightSlider.getValue(), balanceWeightSlider.getValue()));

        if (method.contains("Recuit")) {
            double t0 = parseDoubleOrDefault(saT0Field.getText(), 100.0);
            double alpha = parseDoubleOrDefault(saAlphaField.getText(), 0.95);
            sb.append(String.format(Locale.US,
                    ",\"t0\":%.4f,\"alpha\":%.4f,\"cooling\":\"%s\",\"reheating\":%b",
                    t0, alpha, saCoolingCombo.getValue(), saReheatingCheck.isSelected()));
        } else if (method.contains("Hill")) {
            sb.append(String.format(Locale.US,
                    ",\"variant\":\"%s\",\"restarts\":%d",
                    hcVariantCombo.getValue(), hcRestartsSpinner.getValue()));
        } else if (method.contains("Génétique")) {
            double mut = parseDoubleOrDefault(gaMutationRateField.getText(), 0.05);
            sb.append(String.format(Locale.US,
                    ",\"populationSize\":%d,\"mutationRate\":%.4f,\"crossover\":\"%s\",\"selection\":\"%s\"",
                    gaPopulationSpinner.getValue(), mut, gaCrossoverCombo.getValue(), gaSelectionCombo.getValue()));
        } else if (method.contains("Tabou")) {
            sb.append(String.format(Locale.US,
                    ",\"tenure\":%d,\"aspiration\":%b,\"diversification\":%b",
                    tabuTenureSpinner.getValue(), tabuAspirationCheck.isSelected(), tabuDiversificationCheck.isSelected()));
        }
        sb.append("}");
        return sb.toString();
    }

    private void updateJsonPreview() {
        String err = validateInputs();
        validationErrorLabel.setText(err);
        jsonPreviewArea.setText(buildParametersJson());
    }

    // [NOTE] Vérifie que tous les champs numériques (graine, T0, alpha, mutation) sont dans des bornes valides.
    public String validateInputs() {
        return validateParameters(
                seedField.getText(),
                methodCombo.getValue(),
                saT0Field.getText(),
                saAlphaField.getText(),
                gaMutationRateField.getText());
    }

    // [NOTE] Méthode pure et testable de validation des paramètres (graine, T0, alpha, mutation) sans dépendre de JavaFX.
    public static String validateParameters(
            String seedText,
            String methodLabel,
            String saT0Text,
            String saAlphaText,
            String gaMutationText) {
        if (seedText == null || seedText.trim().isEmpty()) {
            return "Erreur : la graine doit être un nombre entier valide.";
        }
        try {
            Long.parseLong(seedText.trim());
        } catch (NumberFormatException e) {
            return "Erreur : la graine doit être un nombre entier valide.";
        }
        if (methodLabel != null && methodLabel.contains("Recuit")) {
            double t0 = parseDoubleOrDefault(saT0Text, -1);
            double alpha = parseDoubleOrDefault(saAlphaText, -1);
            if (t0 <= 0) return "Erreur : T0 doit être strictement positif (> 0).";
            if (alpha <= 0 || alpha >= 1) return "Erreur : alpha doit être compris strictement entre 0 et 1.";
        }
        if (methodLabel != null && methodLabel.contains("Génétique")) {
            double mut = parseDoubleOrDefault(gaMutationText, -1);
            if (mut < 0 || mut > 1) return "Erreur : le taux de mutation doit être compris entre 0 et 1.";
        }
        return "";
    }

    private static long parseLongOrDefault(String text, long def) {
        try { return Long.parseLong(text.trim()); } catch (Exception e) { return def; }
    }

    private static double parseDoubleOrDefault(String text, double def) {
        try { return Double.parseDouble(text.trim().replace(',', '.')); } catch (Exception e) { return def; }
    }
}
