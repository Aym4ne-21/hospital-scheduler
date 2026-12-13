package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.OptimizationProgress;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.OptimizationStatus;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.config.OptimizationConfiguration;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.service.DefaultRunManager;
import com.hospitalscheduler.service.HospitalDataService;
import com.hospitalscheduler.service.OptimizationService;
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

import java.util.Objects;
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
    private final Button runSingleBtn = new Button("Run selected algorithm");
    private final Button runRaceBtn = new Button("Race algorithms (A vs B)");
    private final Button pauseBtn = new Button("Pause");
    private final Button resumeBtn = new Button("Resume");
    private final Button stopBtn = new Button("Stop");
    private final Button openCalBtn = new Button("View best timetable →");

    private final Label liveStatusLabel = new Label("Ready. Run one algorithm or race two algorithms.");
    private final LineChart<Number, Number> convergenceChart;
    private final TableView<RunSummaryRow> comparisonTable = new TableView<>();

    private final List<RunHandle> activeHandles = new ArrayList<>();
    private final Map<UUID, RunState> activeStates = new java.util.concurrent.ConcurrentHashMap<>();
    private OptimizationResult bestSessionResult = null;
    private FitnessBreakdown liveBestFitness;
    private HospitalWeek runWeek;
    private final Map<OptimizationResult, OptimizationService.ExecutionPlan> completedPlans = new java.util.IdentityHashMap<>();
    private String bestSessionEngineName = "";

    public LiveRunController(
            HospitalDataService dataService,
            AlgorithmSettingsController settingsController,
            Runnable openCalendarAction,
            Consumer<String> feedbackConsumer) {
        this.dataService = dataService;
        this.settingsController = settingsController;
        this.runManager = new DefaultRunManager(2, 4);
        this.openCalendarAction = openCalendarAction;
        this.feedbackConsumer = feedbackConsumer;

        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel("Iteration");
        xAxis.setForceZeroInRange(true);

        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel("Cost — conflicts shown separately");
        yAxis.setForceZeroInRange(false);

        this.convergenceChart = new LineChart<>(xAxis, yAxis);
        this.convergenceChart.setAnimated(false);
        this.convergenceChart.setCreateSymbols(false);
        this.convergenceChart.setLegendVisible(true);
        this.convergenceChart.setPrefHeight(270);
        this.convergenceChart.setTitle("Live progress (lower is better)");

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

        Label title = new Label("Live run and comparison");
        title.getStyleClass().add("card-title");

        Label subtitle = new Label("Run one algorithm or compare two on the same hospital week.");
        subtitle.getStyleClass().add("page-subtitle");

        List<String> availableEngines = List.of(
                "Simulated Annealing (Geometric)",
                "Simulated Annealing (Linear)",
                "Genetic Algorithm (GA)",
                "Memetic Algorithm",
                "Hill Climbing",
                "Tabu Search",
                "Greedy",
                "Branch and Bound (<= 15)"
        );
        engineACombo.getItems().setAll(availableEngines);
        engineACombo.setValue("Simulated Annealing (Geometric)");
        engineACombo.setPrefWidth(230);

        engineBCombo.getItems().setAll(availableEngines);
        engineBCombo.setValue("Genetic Algorithm (GA)");
        engineBCombo.setPrefWidth(230);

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
                new Label("Algorithm A:"), engineACombo,
                new Label("vs algorithm B:"), engineBCombo,
                runRaceBtn
        );

        FlowPane controlsRow = new FlowPane(10, 8);
        controlsRow.setAlignment(Pos.CENTER_LEFT);
        controlsRow.getChildren().addAll(pauseBtn, resumeBtn, stopBtn, openCalBtn);

        liveStatusLabel.setWrapText(true);
        liveStatusLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: #334155; -fx-background-color: #F8FAFC; -fx-border-color: #E2E8F0; -fx-border-radius: 5px; -fx-padding: 7 10; -fx-background-radius: 5px;");

        setupComparisonTable();
        comparisonTable.setPrefHeight(135);

        card.getChildren().addAll(title, subtitle, launchRow, controlsRow, liveStatusLabel, convergenceChart, comparisonTable);
        rootNode.getChildren().add(card);
    }

    @SuppressWarnings("unchecked")
    private void setupComparisonTable() {
        TableColumn<RunSummaryRow, String> nameCol = new TableColumn<>("Algorithm");
        nameCol.setCellValueFactory(d -> d.getValue().engineName);
        nameCol.setPrefWidth(210);

        TableColumn<RunSummaryRow, String> statusCol = new TableColumn<>("Status");
        statusCol.setCellValueFactory(d -> d.getValue().status);
        statusCol.setPrefWidth(120);

        TableColumn<RunSummaryRow, String> iterCol = new TableColumn<>("Iterations");
        iterCol.setCellValueFactory(d -> d.getValue().iterations);
        iterCol.setPrefWidth(95);

        TableColumn<RunSummaryRow, String> hardCol = new TableColumn<>("Conflicts");
        hardCol.setCellValueFactory(d -> d.getValue().hardViolations);
        hardCol.setPrefWidth(120);

        TableColumn<RunSummaryRow, String> softCol = new TableColumn<>("Cost");
        softCol.setCellValueFactory(d -> d.getValue().softCost);
        softCol.setPrefWidth(110);

        TableColumn<RunSummaryRow, String> timeCol = new TableColumn<>("Active time");
        timeCol.setCellValueFactory(d -> d.getValue().elapsedMs);
        timeCol.setPrefWidth(115);

        comparisonTable.getColumns().addAll(nameCol, statusCol, iterCol, hardCol, softCol, timeCol);
    }

    // [NOTE] Déclenche depuis n'importe quel écran (ex. Planning) une exécution asynchrone via DefaultOptimizationService + DefaultRunManager.
    public void triggerSingleRun() {
        handleRunSingle();
    }

    // [NOTE] Lance en arrière-plan le moteur actuellement choisi dans AlgorithmSettingsController.
    private void handleRunSingle() {
        String err = settingsController.validateInputs();
        if (err != null && !err.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Invalid settings", err);
            return;
        }
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentProblem() == null) {
            setStatus("Load a hospital week before running an algorithm.");
            return;
        }

        String algorithmId = settingsController.buildAlgorithmMetadata().code();
        List<NamedRunner> runners = new ArrayList<>();
        runners.add(new NamedRunner(settingsController.buildAlgorithmMetadata().name(), algorithmId));
        startRuns(runners);
    }

    // [NOTE] Lance simultanément les deux moteurs A et B sur la même semaine dans le même LineChart.
    private void handleRunParallelRace() {
        String err = settingsController.validateInputs();
        if (err != null && !err.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Invalid settings", err);
            return;
        }
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null || dataService.getCurrentProblem() == null) {
            setStatus("Load a hospital week before running an algorithm.");
            return;
        }

        String labelA = engineACombo.getValue();
        String labelB = engineBCombo.getValue();
        List<NamedRunner> runners = new ArrayList<>();
        runners.add(new NamedRunner("A • " + labelA, algorithmIdForLabel(labelA)));
        runners.add(new NamedRunner("B • " + labelB, algorithmIdForLabel(labelB)));
        startRuns(runners);
    }

    // [NOTE] Prépare la semaine via DefaultOptimizationService.prepare(...) et soumet chaque moteur en parallèle à DefaultRunManager.
    private void startRuns(List<NamedRunner> runners) {
        cancelActiveRunsSilent();

        OptimizationService.PreparedSchedule prepared;
        try {
            prepared = dataService.prepareCurrentWeekForRun();
        } catch (RuntimeException ex) {
            showAlert(Alert.AlertType.ERROR, "Could not prepare run", ex.getMessage());
            setStatus("Could not prepare run: " + ex.getMessage());
            return;
        }

        OptimizationParameters params = settingsController.buildOptimizationParameters();

        convergenceChart.getData().clear();
        comparisonTable.getItems().clear();
        activeHandles.clear();
        activeStates.clear();
        bestSessionResult = null;
        liveBestFitness = null;
        completedPlans.clear();
        runWeek = dataService.getCurrentWeek();
        dataService.beginOptimization();
        bestSessionEngineName = "";

        int sampleStride = Math.max(1, params.maxIterations() / MAX_CHART_POINTS_PER_SERIES);
        updateControlButtons(true, false);
        setStatus("Running (" + runners.size() + " algorithms)...");

        for (NamedRunner named : runners) {
            String runCode = "RUN-" + UUID.randomUUID();
            OptimizationConfiguration config = settingsController.buildOptimizationConfiguration(named.algorithmId);
            OptimizationService.ExecutionPlan executionPlan = dataService.planRegisteredRun(prepared, runCode, config);
            Optimizer optimizerToRun = executionPlan.optimizer();
            Function<RunControl, OptimizationRequest> requestFactory = executionPlan::request;

            XYChart.Series<Number, Number> series = new XYChart.Series<>();
            series.setName(named.displayName);
            convergenceChart.getData().add(series);

            RunSummaryRow row = new RunSummaryRow(named.displayName);
            comparisonTable.getItems().add(row);

            RunHandle handle = runManager.submit(
                    optimizerToRun,
                    requestFactory,
                    new Consumer<RunEvent>() {
                        @Override
                        public void accept(RunEvent event) {
                            Platform.runLater(() -> onRunProgress(event, sampleStride));
                        }
                    });

            RunState state = new RunState(named.displayName, series, row);
            activeStates.put(handle.id(), state);
            activeHandles.add(handle);

            handle.result().whenComplete((result, throwable) -> {
                Platform.runLater(() -> {
                    if (!activeStates.containsKey(handle.id()) || !sameWeek()) return;
                    if (result != null) completedPlans.put(result, executionPlan);
                    onRunCompleted(handle.id(), result, throwable);
                    if (areAllRunsFinished()) {
                        if (bestSessionResult != null) dataService.acceptRun(completedPlans.get(bestSessionResult).completed(bestSessionResult));
                        else dataService.endOptimization();
                    }
                });
            });
        }
    }

    private boolean sameWeek() {
        if (Objects.equals(runWeek, dataService.getCurrentWeek())) return true;
        cancelActiveRunsSilent();
        activeStates.clear();
        dataService.endOptimization();
        updateControlButtons(false, false);
        setStatus("Data changed. Start a new run for the updated week.");
        return false;
    }

    private String algorithmIdForLabel(String label) {
        if (label == null) return "greedy.v1";
        if (label.contains("Branch")) return "bb.v1";
        if (label.contains("Memetic")) return "memetic.v1";
        if (label.contains("Genetic")) return "ga.v1";
        if (label.contains("Hill")) return "hc.v1";
        if (label.contains("Tabu")) return "tabu.v1";
        if (label.contains("Annealing")) return "sa.v1";
        return "greedy.v1";
    }

    // [NOTE] Reçoit chaque RunEvent depuis le thread de calcul et met à jour le LineChart et les violations sur le thread JavaFX.
    private void onRunProgress(RunEvent event, int sampleStride) {
        if (!sameWeek()) return;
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
        if (p.runDetails().isPresent() && (liveBestFitness == null || fit.isBetterThan(liveBestFitness))) {
            liveBestFitness = fit;
            var details = p.runDetails().get();
            var live = new OptimizationResult(details.bestSchedule(), fit, List.of(fit),
                    fit.hardViolations() == 0 ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND,
                    StoppingPolicy.StopReason.COMPLETED, iter, details.evaluationCount(), details.activeElapsed(), details.activeElapsed());
            dataService.previewResult(live);
        }

        {
            state.series.getData().add(new XYChart.Data<>(iter, score));
            state.row.iterations.set(String.valueOf(iter));
            state.row.hardViolations.set(String.valueOf(fit.hardViolations()));
            state.row.softCost.set(String.format(Locale.US, "%.2f", fit.softCost()));
            if (p.runDetails().isPresent()) {
                state.row.elapsedMs.set(p.runDetails().get().activeElapsed().toMillis() + " ms");
            }
            refreshLiveBanner();
        }
    }

    // [NOTE] Appelé sur le thread JavaFX quand un moteur se termine ; met à jour la comparaison et applique le meilleur planning.
    private void onRunCompleted(UUID runId, OptimizationResult result, Throwable error) {
        RunState state = activeStates.get(runId);
        if (state == null) return;
        state.finished = true;

        if (error != null) {
            String msg = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
            state.row.status.set("Error");
            setStatus("Error in " + state.displayName + " : " + msg);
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
                // The completed execution retains its frozen metadata in HospitalDataService.
            }
        }

        if (areAllRunsFinished()) {
            updateControlButtons(false, false);
            if (bestSessionResult != null) {
                String summary = String.format(
                        Locale.US,
                        "Finished • Best: %s (%s) • Conflicts: %d • Cost: %.2f • Time: %d ms",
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
                s.row.status.set("Paused");
            }
        }
        updateControlButtons(true, true);
        setStatus("Paused. Click Resume to continue.");
    }

    // [NOTE] Reprend tous les moteurs mis en pause.
    private void handleResume() {
        for (RunHandle h : activeHandles) {
            h.resume();
        }
        for (RunState s : activeStates.values()) {
            if (!s.finished) {
                s.row.status.set("Running");
            }
        }
        updateControlButtons(true, false);
        setStatus("Resumed...");
    }

    // [NOTE] Demande l'arrêt coopératif de tous les moteurs actifs.
    private void handleStop() {
        cancelActiveRunsSilent();
        for (RunState s : activeStates.values()) {
            if (!s.finished) {
                s.row.status.set("Stopped");
            }
        }
        updateControlButtons(false, false);
        setStatus("Stop requested for active algorithms.");
    }

    /** Discard callbacks as well as cancelling workers, so a loaded version stays on screen. */
    public void cancelForScheduleChange() {
        activeStates.clear();
        cancelActiveRunsSilent();
        activeHandles.clear();
        completedPlans.clear();
        bestSessionResult = null;
        dataService.endOptimization();
        updateControlButtons(false, false);
        setStatus("Saved schedule loaded. Start a new run to optimize it.");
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
        StringBuilder sb = new StringBuilder("Live progress: ");
        int idx = 0;
        for (RunState s : activeStates.values()) {
            if (idx > 0) sb.append("  |  ");
            sb.append(s.displayName)
                    .append(" [it=").append(s.row.iterations.get())
                    .append(", conflicts=").append(s.row.hardViolations.get())
                    .append(", cost=").append(s.row.softCost.get()).append("]");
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

    // [NOTE] Convertit un FitnessBreakdown en score numérique unique pour le tracé dans le LineChart.
    public static double computePlotScore(FitnessBreakdown fitness) {
        if (fitness == null) return 0.0;
        return fitness.softCost();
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

    private static final class NamedRunner {
        final String displayName;
        final String algorithmId;

        NamedRunner(String displayName, String algorithmId) {
            this.displayName = displayName;
            this.algorithmId = algorithmId;
        }
    }

    private static final class RunState {
        final String displayName;
        final XYChart.Series<Number, Number> series;
        final RunSummaryRow row;
        int lastPlottedIter = -100000;
        boolean finished = false;

        RunState(String displayName, XYChart.Series<Number, Number> series, RunSummaryRow row) {
            this.displayName = displayName;
            this.series = series;
            this.row = row;
        }
    }

    public static final class RunSummaryRow {
        final SimpleStringProperty engineName;
        final SimpleStringProperty status = new SimpleStringProperty("Running");
        final SimpleStringProperty iterations = new SimpleStringProperty("0");
        final SimpleStringProperty hardViolations = new SimpleStringProperty("—");
        final SimpleStringProperty softCost = new SimpleStringProperty("—");
        final SimpleStringProperty elapsedMs = new SimpleStringProperty("0 ms");

        RunSummaryRow(String name) {
            this.engineName = new SimpleStringProperty(name);
        }
    }
}
