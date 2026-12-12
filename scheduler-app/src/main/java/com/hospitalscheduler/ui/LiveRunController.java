package com.hospitalscheduler.ui;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.BranchAndBoundOptimizer;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.OptimizationProgress;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.simulatedAnnealing.GeometricCooling;
import com.hospitalscheduler.optimization.simulatedAnnealing.LinearCooling;
import com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.service.HospitalDataService;
import com.hospitalscheduler.service.LocalRunManager;
import com.hospitalscheduler.service.RunEvent;
import com.hospitalscheduler.service.RunHandle;
import com.hospitalscheduler.service.RunManager;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Contrôleur des exécutions en direct (Live Runs) et courses parallèles :
 * - Lance 1 moteur ou 2 moteurs en parallèle (via RunManager / RunHandle / RunEvent)
 * - Trace les courbes de convergence en direct dans un même JavaFX LineChart
 * - Affiche les violations dures en temps réel, le tableau de comparaison et applique le meilleur planning
 * - Contrôles Pause / Reprendre / Arrêter branchés sur RunControl
 */
public final class LiveRunController {

    private static final double VIOLATION_PLOT_WEIGHT = 1000.0;
    private static final int MAX_CHART_POINTS_PER_SERIES = 120;

    private final VBox rootNode = new VBox(14);
    private final HospitalDataService dataService;
    private final AlgorithmSettingsController settingsController;
    private final RunManager runManager;
    private final Runnable openCalendarAction;
    private final Consumer<String> feedbackConsumer;

    private final ComboBox<String> engineACombo = new ComboBox<>();
    private final ComboBox<String> engineBCombo = new ComboBox<>();
    private final Button runSingleBtn = new Button("Lancer Moteur Sélectionné");
    private final Button runRaceBtn = new Button("Course Parallèle (A vs B)");
    private final Button pauseBtn = new Button("Pause");
    private final Button resumeBtn = new Button("Reprendre");
    private final Button stopBtn = new Button("Arrêter");
    private final Button openCalBtn = new Button("Voir Meilleur Planning →");

    private final Label liveStatusLabel = new Label("Prêt : lancez une optimisation simple ou une course parallèle.");
    private final LineChart<Number, Number> convergenceChart;
    private final TableView<RunSummaryRow> comparisonTable = new TableView<>();

    private final List<RunHandle> activeHandles = new ArrayList<>();
    private final Map<UUID, RunState> activeStates = new LinkedHashMap<>();
    private OptimizationResult bestSessionResult = null;
    private String bestSessionEngineName = "";

    public LiveRunController(
            HospitalDataService dataService,
            AlgorithmSettingsController settingsController,
            Runnable openCalendarAction,
            Consumer<String> feedbackConsumer) {
        this.dataService = dataService;
        this.settingsController = settingsController;
        this.runManager = new LocalRunManager(2);
        this.openCalendarAction = openCalendarAction;
        this.feedbackConsumer = feedbackConsumer;

        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel("Itération");
        xAxis.setForceZeroInRange(true);

        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel("Score (Violations × 1000 + Coût souple)");
        yAxis.setForceZeroInRange(false);

        this.convergenceChart = new LineChart<>(xAxis, yAxis);
        this.convergenceChart.setAnimated(false);
        this.convergenceChart.setCreateSymbols(false);
        this.convergenceChart.setLegendVisible(true);
        this.convergenceChart.setPrefHeight(270);
        this.convergenceChart.setTitle("Convergence en Direct (plus bas = meilleur)");

        buildUI();
        updateControlButtons(false, false);
    }

    public VBox getRoot() {
        return rootNode;
    }

    // [NOTE] Libère le pool de threads en arrière-plan lors de la fermeture de l'application.
    public void shutdown() {
        handleStop();
        runManager.close();
    }

    // [NOTE] Construit le panneau Live Runs : choix des moteurs A/B, contrôles Pause/Reprendre/Arrêter, LineChart et comparaison.
    private void buildUI() {
        rootNode.setPadding(new Insets(0, 26, 26, 26));
        rootNode.setSpacing(14);

        VBox card = new VBox(14);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(18, 20, 18, 20));

        Label title = new Label("Exécution en Direct & Course Parallèle");
        title.getStyleClass().add("card-title");

        Label subtitle = new Label("Exécutez un moteur en arrière-plan ou comparez deux moteurs en parallèle sur la même semaine.");
        subtitle.getStyleClass().add("page-subtitle");

        List<String> availableEngines = List.of(
                "Recuit Simulé (Géométrique)",
                "Recuit Simulé (Linéaire)",
                "Glouton",
                "Branch and Bound (<= 15)"
        );
        engineACombo.getItems().setAll(availableEngines);
        engineACombo.setValue("Recuit Simulé (Géométrique)");
        engineACombo.setPrefWidth(220);

        engineBCombo.getItems().setAll(availableEngines);
        engineBCombo.setValue("Glouton");
        engineBCombo.setPrefWidth(220);

        runSingleBtn.getStyleClass().add("btn-primary");
        runSingleBtn.setOnAction(e -> handleRunSingle());

        runRaceBtn.getStyleClass().add("btn-purple");
        runRaceBtn.setOnAction(e -> handleRunParallelRace());

        pauseBtn.getStyleClass().add("btn-amber");
        pauseBtn.setOnAction(e -> handlePause());

        resumeBtn.getStyleClass().add("btn-success");
        resumeBtn.setOnAction(e -> handleResume());

        stopBtn.getStyleClass().add("btn-danger");
        stopBtn.setOnAction(e -> handleStop());

        openCalBtn.getStyleClass().add("btn-teal");
        openCalBtn.setOnAction(e -> {
            if (openCalendarAction != null) {
                openCalendarAction.run();
            }
        });

        FlowPane launchRow = new FlowPane(10, 8);
        launchRow.setAlignment(Pos.CENTER_LEFT);
        launchRow.getChildren().addAll(
                runSingleBtn,
                new Label("Moteur A :"), engineACombo,
                new Label("vs Moteur B :"), engineBCombo,
                runRaceBtn
        );

        FlowPane controlsRow = new FlowPane(10, 8);
        controlsRow.setAlignment(Pos.CENTER_LEFT);
        controlsRow.getChildren().addAll(pauseBtn, resumeBtn, stopBtn, openCalBtn);

        liveStatusLabel.setWrapText(true);
        liveStatusLabel.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #0B63F6; -fx-background-color: #EFF6FF; -fx-padding: 8 12; -fx-background-radius: 8px;");

        setupComparisonTable();
        comparisonTable.setPrefHeight(135);

        card.getChildren().addAll(title, subtitle, launchRow, controlsRow, liveStatusLabel, convergenceChart, comparisonTable);
        rootNode.getChildren().add(card);
    }

    @SuppressWarnings("unchecked")
    private void setupComparisonTable() {
        TableColumn<RunSummaryRow, String> nameCol = new TableColumn<>("Moteur");
        nameCol.setCellValueFactory(d -> d.getValue().engineName);
        nameCol.setPrefWidth(210);

        TableColumn<RunSummaryRow, String> statusCol = new TableColumn<>("Statut");
        statusCol.setCellValueFactory(d -> d.getValue().status);
        statusCol.setPrefWidth(120);

        TableColumn<RunSummaryRow, String> iterCol = new TableColumn<>("Itérations");
        iterCol.setCellValueFactory(d -> d.getValue().iterations);
        iterCol.setPrefWidth(95);

        TableColumn<RunSummaryRow, String> hardCol = new TableColumn<>("Violations dures");
        hardCol.setCellValueFactory(d -> d.getValue().hardViolations);
        hardCol.setPrefWidth(120);

        TableColumn<RunSummaryRow, String> softCol = new TableColumn<>("Coût souple");
        softCol.setCellValueFactory(d -> d.getValue().softCost);
        softCol.setPrefWidth(110);

        TableColumn<RunSummaryRow, String> timeCol = new TableColumn<>("Durée active");
        timeCol.setCellValueFactory(d -> d.getValue().elapsedMs);
        timeCol.setPrefWidth(115);

        comparisonTable.getColumns().addAll(nameCol, statusCol, iterCol, hardCol, softCol, timeCol);
    }

    // [NOTE] Lance en arrière-plan le moteur actuellement choisi dans AlgorithmSettingsController.
    private void handleRunSingle() {
        String err = settingsController.validateInputs();
        if (err != null && !err.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Paramètres invalides", err);
            return;
        }
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentProblem() == null) {
            setStatus("Aucune semaine chargée à optimiser.");
            return;
        }

        ScheduleSnapshot.Algorithm algMeta = settingsController.buildAlgorithmMetadata();
        Optimizer optimizer = buildOptimizerFromSettings(algMeta, week);
        if (optimizer == null) {
            showAlert(Alert.AlertType.INFORMATION, "Moteur en attente",
                    "Le moteur \"" + algMeta.name() + "\" n'est pas encore intégré.\n"
                    + "Vous pouvez déjà exécuter Glouton, Branch and Bound ou Recuit Simulé.");
            return;
        }

        List<NamedOptimizer> runners = new ArrayList<>();
        runners.add(new NamedOptimizer(optimizer.getName(), optimizer));
        startRuns(runners);
    }

    // [NOTE] Lance simultanément les deux moteurs A et B sur la même semaine dans le même LineChart.
    private void handleRunParallelRace() {
        String err = settingsController.validateInputs();
        if (err != null && !err.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Paramètres invalides", err);
            return;
        }
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentProblem() == null) {
            setStatus("Aucune semaine chargée à optimiser.");
            return;
        }

        String labelA = engineACombo.getValue();
        String labelB = engineBCombo.getValue();
        Optimizer optA = buildOptimizerByLabel(labelA, week);
        Optimizer optB = buildOptimizerByLabel(labelB, week);

        List<NamedOptimizer> runners = new ArrayList<>();
        runners.add(new NamedOptimizer("A • " + labelA, optA));
        runners.add(new NamedOptimizer("B • " + labelB, optB));
        startRuns(runners);
    }

    // [NOTE] Démarre une liste de moteurs en parallèle via RunManager et branche leur suivi en direct.
    private void startRuns(List<NamedOptimizer> runners) {
        cancelActiveRunsSilent();

        HospitalWeek week = dataService.getCurrentWeek();
        var problem = dataService.getCurrentProblem();
        OptimizationParameters params = settingsController.buildOptimizationParameters();
        FitnessEvaluator evaluator = settingsController.buildFitnessEvaluator();
        StoppingPolicy policy = settingsController.buildStoppingPolicy();
        GreedyScheduleConstructor greedyConstructor = new GreedyScheduleConstructor(week.startsOn());
        Schedule initial = greedyConstructor.construct(problem, evaluator);
        java.util.Set<Long> locked = dataService.getLockedRequestIds();

        convergenceChart.getData().clear();
        comparisonTable.getItems().clear();
        activeHandles.clear();
        activeStates.clear();
        bestSessionResult = null;
        bestSessionEngineName = "";

        int sampleStride = Math.max(1, params.maxIterations() / MAX_CHART_POINTS_PER_SERIES);
        updateControlButtons(true, false);
        setStatus("Exécution en cours (" + runners.size() + " moteur(s))...");

        for (NamedOptimizer named : runners) {
            XYChart.Series<Number, Number> series = new XYChart.Series<>();
            series.setName(named.displayName);
            convergenceChart.getData().add(series);

            RunSummaryRow row = new RunSummaryRow(named.displayName);
            comparisonTable.getItems().add(row);

            RunHandle handle = runManager.submit(
                    named.optimizer,
                    new Function<RunControl, OptimizationRequest>() {
                        @Override
                        public OptimizationRequest apply(RunControl control) {
                            return new OptimizationRequest(
                                    problem, params, evaluator, initial, locked, policy, control);
                        }
                    },
                    new Consumer<RunEvent>() {
                        @Override
                        public void accept(RunEvent event) {
                            onRunProgress(event, sampleStride);
                        }
                    });

            RunState state = new RunState(handle.id(), named.displayName, series, row);
            activeStates.put(handle.id(), state);
            activeHandles.add(handle);

            handle.result().whenComplete((result, throwable) -> {
                Platform.runLater(() -> onRunCompleted(handle.id(), result, throwable));
            });
        }
    }

    // [NOTE] Reçoit chaque RunEvent depuis le thread de calcul et met à jour le LineChart et les violations sur le thread JavaFX.
    private void onRunProgress(RunEvent event, int sampleStride) {
        RunState state = activeStates.get(event.runId());
        if (state == null) return;

        OptimizationProgress p = event.progress();
        int iter = p.iteration();
        FitnessBreakdown fit = p.bestFitness();
        boolean shouldPlot = (iter == 0) || (iter - state.lastPlottedIter >= sampleStride);
        if (!shouldPlot) {
            return;
        }
        state.lastPlottedIter = iter;
        double score = computePlotScore(fit);

        Platform.runLater(() -> {
            state.series.getData().add(new XYChart.Data<>(iter, score));
            state.row.iterations.set(String.valueOf(iter));
            state.row.hardViolations.set(String.valueOf(fit.hardViolations()));
            state.row.softCost.set(String.format(Locale.US, "%.2f", fit.softCost()));
            if (p.runDetails().isPresent()) {
                state.row.elapsedMs.set(p.runDetails().get().activeElapsed().toMillis() + " ms");
            }
            refreshLiveBanner();
        });
    }

    // [NOTE] Appelé sur le thread JavaFX quand un moteur se termine ; met à jour la comparaison et applique le meilleur planning.
    private void onRunCompleted(UUID runId, OptimizationResult result, Throwable error) {
        RunState state = activeStates.get(runId);
        if (state == null) return;
        state.finished = true;

        if (error != null) {
            String msg = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
            state.row.status.set("Erreur");
            setStatus("Erreur sur " + state.displayName + " : " + msg);
        } else if (result != null) {
            state.row.status.set(result.status().name());
            state.row.iterations.set(String.valueOf(result.completedIterations()));
            state.row.hardViolations.set(String.valueOf(result.bestFitness().hardViolations()));
            state.row.softCost.set(String.format(Locale.US, "%.2f", result.bestFitness().softCost()));
            state.row.elapsedMs.set(result.activeElapsed().toMillis() + " ms");

            // Ajoute le point final si non encore tracé
            double finalScore = computePlotScore(result.bestFitness());
            state.series.getData().add(new XYChart.Data<>(result.completedIterations(), finalScore));

            if (pickBetterResult(bestSessionResult, result) == result) {
                bestSessionResult = result;
                bestSessionEngineName = state.displayName;
                dataService.setCurrentResult(result);
            }
        }

        if (areAllRunsFinished()) {
            updateControlButtons(false, false);
            if (bestSessionResult != null) {
                String summary = String.format(
                        Locale.US,
                        "Terminé • Meilleur : %s (%s) • Violations dures : %d • Coût souple : %.2f • Durée : %d ms",
                        bestSessionEngineName,
                        bestSessionResult.status().name(),
                        bestSessionResult.bestFitness().hardViolations(),
                        bestSessionResult.bestFitness().softCost(),
                        bestSessionResult.activeElapsed().toMillis());
                setStatus(summary);
                if (feedbackConsumer != null) {
                    feedbackConsumer.accept(summary);
                }
            }
        } else {
            refreshLiveBanner();
        }
    }

    // [NOTE] Met en pause tous les moteurs actuellement en cours d'exécution.
    private void handlePause() {
        for (RunHandle h : activeHandles) {
            h.pause();
        }
        for (RunState s : activeStates.values()) {
            if (!s.finished) {
                s.row.status.set("En pause");
            }
        }
        updateControlButtons(true, true);
        setStatus("Exécution mise en pause. Cliquez sur Reprendre pour continuer.");
    }

    // [NOTE] Reprend tous les moteurs mis en pause.
    private void handleResume() {
        for (RunHandle h : activeHandles) {
            h.resume();
        }
        for (RunState s : activeStates.values()) {
            if (!s.finished) {
                s.row.status.set("En cours");
            }
        }
        updateControlButtons(true, false);
        setStatus("Exécution reprise...");
    }

    // [NOTE] Demande l'arrêt coopératif de tous les moteurs actifs.
    private void handleStop() {
        cancelActiveRunsSilent();
        for (RunState s : activeStates.values()) {
            if (!s.finished) {
                s.row.status.set("Arrêté");
            }
        }
        updateControlButtons(false, false);
        setStatus("Arrêt demandé sur les moteurs actifs.");
    }

    private void cancelActiveRunsSilent() {
        for (RunHandle h : activeHandles) {
            h.cancel();
        }
    }

    private boolean areAllRunsFinished() {
        for (RunState s : activeStates.values()) {
            if (!s.finished) return false;
        }
        return true;
    }

    private void refreshLiveBanner() {
        StringBuilder sb = new StringBuilder("Suivi direct : ");
        int idx = 0;
        for (RunState s : activeStates.values()) {
            if (idx > 0) sb.append("  |  ");
            sb.append(s.displayName)
                    .append(" [it=").append(s.row.iterations.get())
                    .append(", viol=").append(s.row.hardViolations.get())
                    .append(", coût=").append(s.row.softCost.get()).append("]");
            idx++;
        }
        setStatus(sb.toString());
    }

    private void updateControlButtons(boolean running, boolean paused) {
        pauseBtn.setDisable(!running || paused);
        resumeBtn.setDisable(!running || !paused);
        stopBtn.setDisable(!running);
    }

    private void setStatus(String text) {
        liveStatusLabel.setText(text);
    }

    private Optimizer buildOptimizerFromSettings(ScheduleSnapshot.Algorithm algMeta, HospitalWeek week) {
        GreedyScheduleConstructor greedyConstructor = new GreedyScheduleConstructor(week.startsOn());
        if ("greedy.v1".equals(algMeta.code())) {
            return new GreedyOptimizer(greedyConstructor);
        }
        if ("bb.v1".equals(algMeta.code())) {
            return new BranchAndBoundOptimizer(week.startsOn());
        }
        if ("sa.v1".equals(algMeta.code())) {
            return new SimulatedAnnealingOptimizer(
                    settingsController.buildCoolingSchedule(),
                    settingsController.isSaAutoCalibrateEnabled(),
                    settingsController.isSaReheatingEnabled());
        }
        return null;
    }

    private Optimizer buildOptimizerByLabel(String label, HospitalWeek week) {
        if (label != null && label.contains("Branch")) {
            return new BranchAndBoundOptimizer(week.startsOn());
        }
        if (label != null && label.contains("Linéaire")) {
            int maxIter = Math.max(1, settingsController.buildOptimizationParameters().maxIterations());
            return new SimulatedAnnealingOptimizer(
                    LinearCooling.overSteps(100.0, 0.01, maxIter),
                    settingsController.isSaAutoCalibrateEnabled(),
                    settingsController.isSaReheatingEnabled());
        }
        if (label != null && label.contains("Recuit")) {
            return new SimulatedAnnealingOptimizer(
                    new GeometricCooling(100.0, 0.95, 0.01),
                    settingsController.isSaAutoCalibrateEnabled(),
                    settingsController.isSaReheatingEnabled());
        }
        return new GreedyOptimizer(new GreedyScheduleConstructor(week.startsOn()));
    }

    // [NOTE] Convertit un FitnessBreakdown en score numérique unique pour le tracé dans le LineChart.
    public static double computePlotScore(FitnessBreakdown fitness) {
        if (fitness == null) return 0.0;
        return fitness.hardViolations() * VIOLATION_PLOT_WEIGHT + fitness.softCost();
    }

    // [NOTE] Retourne le meilleur des deux résultats (moins de violations dures d'abord, puis coût souple plus bas).
    public static OptimizationResult pickBetterResult(OptimizationResult currentBest, OptimizationResult candidate) {
        if (candidate == null) return currentBest;
        if (currentBest == null) return candidate;
        FitnessBreakdown bestFit = currentBest.bestFitness();
        FitnessBreakdown candFit = candidate.bestFitness();
        if (candFit.hardViolations() < bestFit.hardViolations()) {
            return candidate;
        }
        if (candFit.hardViolations() == bestFit.hardViolations() && candFit.softCost() < bestFit.softCost()) {
            return candidate;
        }
        return currentBest;
    }

    private void showAlert(Alert.AlertType type, String title, String content) {
        Alert alert = new Alert(type);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(content);
        alert.showAndWait();
    }

    private static final class NamedOptimizer {
        final String displayName;
        final Optimizer optimizer;

        NamedOptimizer(String displayName, Optimizer optimizer) {
            this.displayName = displayName;
            this.optimizer = optimizer;
        }
    }

    private static final class RunState {
        final UUID runId;
        final String displayName;
        final XYChart.Series<Number, Number> series;
        final RunSummaryRow row;
        int lastPlottedIter = -100000;
        boolean finished = false;

        RunState(UUID runId, String displayName, XYChart.Series<Number, Number> series, RunSummaryRow row) {
            this.runId = runId;
            this.displayName = displayName;
            this.series = series;
            this.row = row;
        }
    }

    public static final class RunSummaryRow {
        final SimpleStringProperty engineName;
        final SimpleStringProperty status = new SimpleStringProperty("En cours");
        final SimpleStringProperty iterations = new SimpleStringProperty("0");
        final SimpleStringProperty hardViolations = new SimpleStringProperty("—");
        final SimpleStringProperty softCost = new SimpleStringProperty("—");
        final SimpleStringProperty elapsedMs = new SimpleStringProperty("0 ms");

        RunSummaryRow(String name) {
            this.engineName = new SimpleStringProperty(name);
        }
    }
}
