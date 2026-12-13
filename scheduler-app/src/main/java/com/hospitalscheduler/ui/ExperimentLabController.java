package com.hospitalscheduler.ui;

import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.service.HospitalDataService;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Écran Laboratoire Expérimental (Tâche 3) :
 * - Affiche les résultats d'expériences (rapport CSV d'Amine ou exécutions sauvegardées)
 * - Calcule les statistiques par algorithme (runs, meilleur, moyenne, écart-type, violations, temps)
 * - Exporte les résultats au format CSV
 * - Rouvre et trace une courbe de convergence sauvegardée dans un JavaFX LineChart
 */
public final class ExperimentLabController {

    /** Ligne brute d'une exécution expérimentale (compatible CSV). */
    public record ExperimentRow(
            String algorithm,
            long seed,
            int iterations,
            int hardViolations,
            double softCost,
            long runtimeMs,
            String status) { }

    /** Ligne agrégée de statistiques par algorithme. */
    public record AlgorithmSummary(
            String algorithm,
            int runCount,
            double bestSoftCost,
            double meanSoftCost,
            double stdDevSoftCost,
            double meanViolations,
            double meanRuntimeMs) { }

    private final VBox rootNode = new VBox(16);
    private final HospitalDataService dataService;

    private final List<ExperimentRow> loadedRows = new ArrayList<>();
    private final TableView<AlgorithmSummary> summaryTable = new TableView<>();
    private final TableView<ExperimentRow> rawRunsTable = new TableView<>();

    private final ComboBox<String> savedCurvesCombo = new ComboBox<>();
    private final Map<String, ScheduleSnapshot.Stored> savedByLabel = new LinkedHashMap<>();
    private final LineChart<Number, Number> savedCurveChart;
    private final Label statusLabel = new Label("Chargez un rapport CSV d'expériences ou sélectionnez une courbe sauvegardée.");

    public ExperimentLabController(HospitalDataService dataService) {
        this.dataService = dataService;

        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel("Itération");
        xAxis.setForceZeroInRange(true);

        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel("Score (Violations × 1000 + Coût souple)");
        yAxis.setForceZeroInRange(false);

        this.savedCurveChart = new LineChart<>(xAxis, yAxis);
        this.savedCurveChart.setAnimated(false);
        this.savedCurveChart.setCreateSymbols(false);
        this.savedCurveChart.setLegendVisible(true);
        this.savedCurveChart.setPrefHeight(260);
        this.savedCurveChart.setTitle("Courbes de Convergence Sauvegardées");

        buildUI();
        refreshFromSavedSchedules();
        dataService.addStateListener(this::refreshFromSavedSchedules);
    }

    public VBox getRoot() {
        return rootNode;
    }

    // [NOTE] Construit l'écran Labo : barre d'actions CSV/Rapport, tableau statistique, tableau brut et graphique des courbes sauvegardées.
    private void buildUI() {
        rootNode.setPadding(new Insets(20, 26, 26, 26));
        rootNode.setSpacing(16);
        rootNode.setStyle("-fx-background-color: transparent;");

        VBox header = new VBox(3);
        Label title = new Label("Laboratoire Expérimental & Rapports");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("Consultez les rapports statistiques, exportez les données en CSV et rouvrez vos courbes sauvegardées.");
        subtitle.getStyleClass().add("page-subtitle");
        header.getChildren().addAll(title, subtitle);

        // 1. Barre d'actions Rapport + CSV
        VBox actionsCard = new VBox(12);
        actionsCard.getStyleClass().add("card");
        actionsCard.setPadding(new Insets(16, 18, 16, 18));

        Button loadSavedRunsBtn = new Button("Charger Runs Sauvegardés");
        loadSavedRunsBtn.getStyleClass().add("btn-primary");
        loadSavedRunsBtn.setOnAction(e -> handleLoadFromRepository());

        Button importCsvBtn = new Button("Importer Rapport CSV");
        importCsvBtn.getStyleClass().add("btn-purple");
        importCsvBtn.setOnAction(e -> handleImportCsv());

        Button exportCsvBtn = new Button("Exporter CSV");
        exportCsvBtn.getStyleClass().add("btn-teal");
        exportCsvBtn.setOnAction(e -> handleExportCsv());

        FlowPane btnRow = new FlowPane(10, 8, loadSavedRunsBtn, importCsvBtn, exportCsvBtn);
        btnRow.setAlignment(Pos.CENTER_LEFT);

        statusLabel.setWrapText(true);
        statusLabel.setStyle("-fx-font-size: 12px; -fx-font-weight: bold;");

        actionsCard.getChildren().addAll(btnRow, statusLabel);

        // 2. Tableau statistiques par algorithme
        VBox statsCard = new VBox(10);
        statsCard.getStyleClass().add("card");
        statsCard.setPadding(new Insets(16, 18, 16, 18));
        Label statsTitle = new Label("Synthèse Statistique par Algorithme (Classement)");
        statsTitle.getStyleClass().add("card-title");
        setupSummaryTable();
        summaryTable.setPrefHeight(175);
        statsCard.getChildren().addAll(statsTitle, summaryTable);

        // 3. Tableau détaillé des exécutions
        VBox rawCard = new VBox(10);
        rawCard.getStyleClass().add("card");
        rawCard.setPadding(new Insets(16, 18, 16, 18));
        Label rawTitle = new Label("Détail des Exécutions");
        rawTitle.getStyleClass().add("card-title");
        setupRawRunsTable();
        rawRunsTable.setPrefHeight(165);
        rawCard.getChildren().addAll(rawTitle, rawRunsTable);

        // 4. Réouverture de courbes sauvegardées
        VBox curveCard = new VBox(12);
        curveCard.getStyleClass().add("card");
        curveCard.setPadding(new Insets(16, 18, 16, 18));
        Label curveTitle = new Label("Rouvrir une Courbe de Convergence Sauvegardée");
        curveTitle.getStyleClass().add("card-title");

        savedCurvesCombo.setPromptText("Choisir une version sauvegardée...");
        savedCurvesCombo.setPrefWidth(280);

        Button reopenCurveBtn = new Button("Ouvrir Courbe");
        reopenCurveBtn.getStyleClass().add("btn-primary");
        reopenCurveBtn.setOnAction(e -> handleReopenSavedCurve());

        Button clearCurvesBtn = new Button("Effacer Graphique");
        clearCurvesBtn.getStyleClass().add("btn-soft");
        clearCurvesBtn.setOnAction(e -> savedCurveChart.getData().clear());

        FlowPane curveBar = new FlowPane(10, 8, savedCurvesCombo, reopenCurveBtn, clearCurvesBtn);
        curveBar.setAlignment(Pos.CENTER_LEFT);

        curveCard.getChildren().addAll(curveTitle, curveBar, savedCurveChart);

        rootNode.getChildren().addAll(header, actionsCard, statsCard, curveCard, rawCard);
    }

    @SuppressWarnings("unchecked")
    private void setupSummaryTable() {
        TableColumn<AlgorithmSummary, String> algCol = new TableColumn<>("Algorithme");
        algCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().algorithm()));
        algCol.setPrefWidth(180);

        TableColumn<AlgorithmSummary, String> runsCol = new TableColumn<>("Runs");
        runsCol.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().runCount())));
        runsCol.setPrefWidth(70);

        TableColumn<AlgorithmSummary, String> bestCol = new TableColumn<>("Meilleur Coût");
        bestCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.2f", d.getValue().bestSoftCost())));
        bestCol.setPrefWidth(115);

        TableColumn<AlgorithmSummary, String> meanCol = new TableColumn<>("Moyenne");
        meanCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.2f", d.getValue().meanSoftCost())));
        meanCol.setPrefWidth(105);

        TableColumn<AlgorithmSummary, String> stdCol = new TableColumn<>("Écart-Type");
        stdCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.2f", d.getValue().stdDevSoftCost())));
        stdCol.setPrefWidth(105);

        TableColumn<AlgorithmSummary, String> violCol = new TableColumn<>("Violations moy.");
        violCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.2f", d.getValue().meanViolations())));
        violCol.setPrefWidth(115);

        TableColumn<AlgorithmSummary, String> timeCol = new TableColumn<>("Temps moy. (ms)");
        timeCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.1f", d.getValue().meanRuntimeMs())));
        timeCol.setPrefWidth(120);

        summaryTable.getColumns().addAll(algCol, runsCol, bestCol, meanCol, stdCol, violCol, timeCol);
    }

    @SuppressWarnings("unchecked")
    private void setupRawRunsTable() {
        TableColumn<ExperimentRow, String> algCol = new TableColumn<>("Algorithme");
        algCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().algorithm()));
        algCol.setPrefWidth(170);

        TableColumn<ExperimentRow, String> seedCol = new TableColumn<>("Graine");
        seedCol.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().seed())));
        seedCol.setPrefWidth(80);

        TableColumn<ExperimentRow, String> iterCol = new TableColumn<>("Itérations");
        iterCol.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().iterations())));
        iterCol.setPrefWidth(85);

        TableColumn<ExperimentRow, String> violCol = new TableColumn<>("Violations");
        violCol.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().hardViolations())));
        violCol.setPrefWidth(85);

        TableColumn<ExperimentRow, String> costCol = new TableColumn<>("Coût souple");
        costCol.setCellValueFactory(d -> new SimpleStringProperty(String.format(Locale.US, "%.2f", d.getValue().softCost())));
        costCol.setPrefWidth(105);

        TableColumn<ExperimentRow, String> timeCol = new TableColumn<>("Temps (ms)");
        timeCol.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().runtimeMs())));
        timeCol.setPrefWidth(95);

        TableColumn<ExperimentRow, String> statusCol = new TableColumn<>("Statut");
        statusCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().status()));
        statusCol.setPrefWidth(130);

        rawRunsTable.getColumns().addAll(algCol, seedCol, iterCol, violCol, costCol, timeCol, statusCol);
    }

    // [NOTE] Met à jour la liste déroulante des courbes sauvegardées dès que la liste des versions change.
    private void refreshFromSavedSchedules() {
        savedByLabel.clear();
        savedCurvesCombo.getItems().clear();
        for (ScheduleSnapshot.Stored st : dataService.getSavedSchedules()) {
            String algName = st.snapshot().algorithm() != null ? st.snapshot().algorithm().name() : "Inconnu";
            String lbl = st.snapshot().code() + " (" + algName + " • " + st.snapshot().history().size() + " pts)";
            savedByLabel.put(lbl, st);
            savedCurvesCombo.getItems().add(lbl);
        }
        if (!savedCurvesCombo.getItems().isEmpty() && savedCurvesCombo.getValue() == null) {
            savedCurvesCombo.setValue(savedCurvesCombo.getItems().get(0));
        }
    }

    // [NOTE] Convertit les plannings candidats sauvegardés dans le repository en lignes d'expériences analysables.
    private void handleLoadFromRepository() {
        List<ExperimentRow> rows = new ArrayList<>();
        for (ScheduleSnapshot.Stored st : dataService.getSavedSchedules()) {
            ScheduleSnapshot snap = st.snapshot();
            String algName = snap.algorithm() != null ? snap.algorithm().name() : "Inconnu";
            FitnessBreakdown fit = snap.finalFitness() != null ? snap.finalFitness() : new FitnessBreakdown(0, 0.0);
            String status = fit.hardViolations() == 0 ? "FEASIBLE" : "INFEASIBLE";
            rows.add(new ExperimentRow(
                    algName, snap.randomSeed(), snap.history().size(),
                    fit.hardViolations(), fit.softCost(), 0L, status));
        }
        applyRows(rows);
        if (rows.isEmpty()) {
            setStatus("Aucune exécution sauvegardée. Lancez une optimisation puis cliquez sur « Sauver Candidat ».", true);
        } else {
            setStatus(rows.size() + " exécution(s) chargée(s) depuis l'historique.", false);
        }
    }

    // [NOTE] Importe un fichier CSV de résultats (rapport d'Amine) et calcule automatiquement les statistiques.
    private void handleImportCsv() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Importer un rapport d'expériences (CSV)");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fichiers CSV (*.csv)", "*.csv"));
        File file = chooser.showOpenDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            List<ExperimentRow> rows = importRowsFromCsv(file.toPath());
            applyRows(rows);
            setStatus("Rapport CSV importé : " + rows.size() + " exécutions depuis " + file.getName(), false);
        } catch (Exception ex) {
            setStatus("Erreur import CSV : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Exporte les lignes d'expériences affichées vers un fichier CSV sur disque.
    private void handleExportCsv() {
        if (loadedRows.isEmpty()) {
            setStatus("Aucune donnée à exporter. Chargez d'abord des runs sauvegardés ou un rapport CSV.", true);
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Exporter le rapport d'expériences (CSV)");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fichiers CSV (*.csv)", "*.csv"));
        chooser.setInitialFileName("hospital-experiments-report.csv");
        File file = chooser.showSaveDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            exportRowsToCsv(file.toPath(), loadedRows);
            setStatus("Export CSV réussi : " + file.getName() + " (" + loadedRows.size() + " lignes).", false);
        } catch (IOException ex) {
            setStatus("Erreur export CSV : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Rouvre la courbe de convergence sauvegardée sélectionnée et l'affiche dans le LineChart.
    private void handleReopenSavedCurve() {
        String sel = savedCurvesCombo.getValue();
        if (sel == null || !savedByLabel.containsKey(sel)) {
            setStatus("Sélectionnez une version sauvegardée pour afficher sa courbe.", true);
            return;
        }
        ScheduleSnapshot.Stored stored = savedByLabel.get(sel);
        List<FitnessBreakdown> history = stored.snapshot().history();
        if (history == null || history.isEmpty()) {
            setStatus("Cette version sauvegardée ne contient pas d'historique d'itérations.", true);
            return;
        }

        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        series.setName(stored.snapshot().code());
        for (int i = 0; i < history.size(); i++) {
            double score = LiveRunController.computePlotScore(history.get(i));
            series.getData().add(new XYChart.Data<>(i, score));
        }
        savedCurveChart.getData().add(series);
        setStatus("Courbe rouverte : " + stored.snapshot().code() + " (" + history.size() + " points).", false);
    }

    private void applyRows(List<ExperimentRow> rows) {
        loadedRows.clear();
        loadedRows.addAll(rows);
        rawRunsTable.getItems().setAll(loadedRows);
        summaryTable.getItems().setAll(summarizeByAlgorithm(loadedRows));
    }

    private void setStatus(String msg, boolean isError) {
        statusLabel.setText(msg);
        statusLabel.setTextFill(isError ? Color.web("#DC2626") : Color.web("#059669"));
    }

    // ==================== LOGIQUE PURE CSV & STATISTIQUES (TESTABLE SANS JAVAFX) ====================

    // [NOTE] Écrit une liste de lignes d'expériences dans un fichier CSV standard (séparateur virgule).
    public static void exportRowsToCsv(Path targetFile, List<ExperimentRow> rows) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("algorithm,seed,iterations,hard_violations,soft_cost,runtime_ms,status\n");
        for (ExperimentRow r : rows) {
            sb.append(escapeCsv(r.algorithm())).append(',')
                    .append(r.seed()).append(',')
                    .append(r.iterations()).append(',')
                    .append(r.hardViolations()).append(',')
                    .append(String.format(Locale.US, "%.4f", r.softCost())).append(',')
                    .append(r.runtimeMs()).append(',')
                    .append(escapeCsv(r.status())).append('\n');
        }
        Files.writeString(targetFile, sb.toString(), StandardCharsets.UTF_8);
    }

    // [NOTE] Lit un fichier CSV de résultats d'expériences et retourne la liste des ExperimentRow.
    public static List<ExperimentRow> importRowsFromCsv(Path sourceFile) throws IOException {
        List<String> lines = Files.readAllLines(sourceFile, StandardCharsets.UTF_8);
        List<ExperimentRow> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            if (i == 0 && line.toLowerCase(Locale.ROOT).startsWith("algorithm")) {
                continue; // Ignore la ligne d'en-tête
            }
            String[] parts = line.split(",");
            if (parts.length < 7) continue;
            String alg = parts[0].trim().replace("\"", "");
            long seed = Long.parseLong(parts[1].trim());
            int iter = Integer.parseInt(parts[2].trim());
            int viol = Integer.parseInt(parts[3].trim());
            double cost = Double.parseDouble(parts[4].trim());
            long ms = Long.parseLong(parts[5].trim());
            String status = parts[6].trim().replace("\"", "");
            rows.add(new ExperimentRow(alg, seed, iter, viol, cost, ms, status));
        }
        return rows;
    }

    // [NOTE] Regroupe les exécutions par algorithme et calcule meilleur coût, moyenne, écart-type, violations et temps moyen.
    public static List<AlgorithmSummary> summarizeByAlgorithm(List<ExperimentRow> rows) {
        Map<String, List<ExperimentRow>> grouped = new LinkedHashMap<>();
        for (ExperimentRow r : rows) {
            List<ExperimentRow> list = grouped.get(r.algorithm());
            if (list == null) {
                list = new ArrayList<>();
                grouped.put(r.algorithm(), list);
            }
            list.add(r);
        }

        List<AlgorithmSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, List<ExperimentRow>> entry : grouped.entrySet()) {
            List<ExperimentRow> group = entry.getValue();
            int n = group.size();
            double best = Double.POSITIVE_INFINITY;
            double sumCost = 0.0;
            double sumViol = 0.0;
            double sumTime = 0.0;

            for (ExperimentRow r : group) {
                if (r.softCost() < best) best = r.softCost();
                sumCost += r.softCost();
                sumViol += r.hardViolations();
                sumTime += r.runtimeMs();
            }
            double meanCost = sumCost / n;
            double variance = 0.0;
            if (n > 1) {
                double sqDiff = 0.0;
                for (ExperimentRow r : group) {
                    double diff = r.softCost() - meanCost;
                    sqDiff += diff * diff;
                }
                variance = sqDiff / (n - 1);
            }
            summaries.add(new AlgorithmSummary(
                    entry.getKey(),
                    n,
                    best,
                    meanCost,
                    Math.sqrt(variance),
                    sumViol / n,
                    sumTime / n));
        }

        // Classement : moins de violations moyennes d'abord, puis moyenne de coût souple la plus basse
        summaries.sort((a, b) -> {
            int cmpViol = Double.compare(a.meanViolations(), b.meanViolations());
            if (cmpViol != 0) return cmpViol;
            return Double.compare(a.meanSoftCost(), b.meanSoftCost());
        });
        return summaries;
    }

    private static String escapeCsv(String value) {
        if (value == null) return "";
        if (value.contains(",") || value.contains("\"")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
