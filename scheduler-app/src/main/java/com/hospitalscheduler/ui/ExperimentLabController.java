package com.hospitalscheduler.ui;

import com.hospitalscheduler.experiments.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.service.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.canvas.Canvas;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Runs, persists, reloads and compares the same experiments displayed and exported by the lab. */
public final class ExperimentLabController {
    public record ExperimentRow(String algorithm, long seed, int iterations, int hardViolations, double softCost, long runtimeMs, String status) {}
    public record AlgorithmSummary(String algorithm, int runCount, double bestSoftCost, double meanSoftCost,
                                   double stdDevSoftCost, double meanViolations, double meanRuntimeMs) {}
    private final VBox rootNode = new VBox(16);
    private final HospitalDataService dataService;
    private final AlgorithmSettingsController settings;
    private final TextField sizes = new TextField("6,30,75,150");
    private final Spinner<Double> seconds = new Spinner<>(.1, 30, 1, .1);
    private final Map<String,CheckBox> algorithms = new LinkedHashMap<>();
    private final Label status = new Label("20 graines par algorithme et par taille.");
    private final TextField experimentCode = new TextField();
    private final ComboBox<String> instance = new ComboBox<>();
    private final Canvas boxes = new Canvas(850, 280);
    private final TableView<ExperimentRunner.AlgorithmSummary> summaries = new TableView<>();
    private final TableView<com.hospitalscheduler.repository.ExperimentSnapshot.Summary> savedStatistics = new TableView<>();
    private final TableView<ExperimentRunner.ExperimentRunRow> rows = new TableView<>();
    private final LineChart<Number,Number> curves = new LineChart<>(new NumberAxis(), new NumberAxis());
    private final ComboBox<ScheduleSnapshot.Stored> savedCurves = new ComboBox<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Button run = new Button("Comparer · 20 graines");
    private ExperimentService.Report report;
    private Task<ExperimentService.Report> active;

    public ExperimentLabController(HospitalDataService data) { this(data, null); }
    public ExperimentLabController(HospitalDataService data, AlgorithmSettingsController settings) {
        this.dataService = data;
        this.settings = settings;
        rootNode.setPadding(new Insets(24));
        Label title = new Label("Laboratoire de planification");
        title.getStyleClass().add("page-title");
        Label help = new Label("Mêmes données et même budget par taille. L'exact est limité à 15 demandes.");
        help.getStyleClass().add("page-subtitle");
        FlowPane choices = new FlowPane(14,10);
        for (var algorithm : data.getOptimizerRegistry().algorithms()) {
            CheckBox choice = new CheckBox(algorithm.name());
            choice.setSelected(true);
            algorithms.put(algorithm.code(), choice);
            choices.getChildren().add(choice);
        }
        sizes.setPrefWidth(190); seconds.setPrefWidth(100);
        Button stop = new Button("Arrêter"); stop.setOnAction(e -> cancelled.set(true));
        run.getStyleClass().add("btn-primary");
        run.setOnAction(e -> launch(false, null, null));
        FlowPane controls = new FlowPane(10,8, new Label("Tailles"), sizes, new Label("Secondes / run"), seconds, run, stop);
        VBox launch = new VBox(12, choices, controls, status); launch.getStyleClass().add("card"); launch.setPadding(new Insets(18));
        experimentCode.setPromptText("Code d'expérience sauvegardée"); experimentCode.setPrefWidth(320);
        Button load = new Button("Rouvrir"); load.setOnAction(e -> loadReport());
        Button raw = new Button("Exporter les runs"); raw.setOnAction(e -> export(false));
        Button summary = new Button("Exporter le rapport"); summary.setOnAction(e -> export(true));
        Button importCsv = new Button("Importer CSV"); importCsv.setOnAction(e -> importReport());
        FlowPane archive = new FlowPane(10,8, experimentCode, load, raw, summary, importCsv);
        configureTables();
        savedStatistics.setPrefHeight(200);
        column(savedStatistics,"Instance",s->s.instanceCode());
        column(savedStatistics,"Algorithme",s->s.algorithm().name());
        column(savedStatistics,"Paramètres",s->s.parametersJson());
        column(savedStatistics,"Faisables",s->s.feasibleCount()+"/"+s.runCount());
        column(savedStatistics,"Moyenne H",s->format(s.meanHardViolations()));
        column(savedStatistics,"Moyenne coût",s->format(s.meanSoftCost()));
        column(savedStatistics,"Écart-type",s->s.sampleStddevSoftCost().isPresent()?format(s.sampleStddevSoftCost().getAsDouble()):"—");
        column(savedStatistics,"Durée réelle (s)",s->format(s.meanWallSeconds()));
        TitledPane storedReport = new TitledPane("Statistiques sauvegardées · agrégats SQL avec PostgreSQL · tous les runs",savedStatistics);
        storedReport.setExpanded(false);
        instance.setOnAction(e -> drawBoxes());
        boxes.widthProperty().bind(rootNode.widthProperty().subtract(50));
        boxes.widthProperty().addListener((o,a,b) -> drawBoxes());
        VBox distributions = new VBox(12, new Label("Distribution des coûts"), instance, boxes);
        distributions.getStyleClass().add("card"); distributions.setPadding(new Insets(18));
        curves.setAnimated(false); curves.setCreateSymbols(false); curves.setPrefHeight(280);
        savedCurves.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(ScheduleSnapshot.Stored s) { return s==null?"":s.snapshot().algorithm().name()+" · "+s.snapshot().randomSeed(); }
            @Override public ScheduleSnapshot.Stored fromString(String s) { return null; }
        });
        Button curve = new Button("Afficher la courbe"); curve.setOnAction(e -> {
            var saved = savedCurves.getValue(); if(saved==null)return;
            var series = new XYChart.Series<Number,Number>(); series.setName(saved.snapshot().algorithm().name()+" · "+saved.snapshot().randomSeed());
            var history = saved.snapshot().history();
            for(int i=0;i<history.size();i++) series.getData().add(new XYChart.Data<>(i,history.get(i).softCost()));
            curves.getData().add(series);
        });
        curves.getXAxis().setLabel("Point de progression"); curves.getYAxis().setLabel("Coût souple");
        TitledPane tuning = new TitledPane(); tuning.setText("Recherche de paramètres sur des données de réglage séparées");
        ComboBox<String> target = new ComboBox<>(); target.getItems().addAll(algorithms.keySet()); target.setValue("ga.v1");
        TextArea grid = new TextArea("{\"mutationProbability\":0.05}\n{\"mutationProbability\":0.2}\n{\"mutationProbability\":0.4}"); grid.setPrefRowCount(3);
        Button tune = new Button("Tester la grille"); tune.setOnAction(e -> launch(true,target.getValue(),grid.getText()));
        tuning.setContent(new VBox(10,new Label("Une configuration JSON du moteur par ligne"),target,grid,tune)); tuning.setExpanded(false);
        rootNode.getChildren().addAll(title, help, launch, archive, summaries, distributions, storedReport, tuning,
                new FlowPane(10,8,savedCurves,curve), curves, rows);
    }
    public VBox getRoot() { return rootNode; }
    public void shutdown() { cancelled.set(true); }
    private void configureTables() {
        summaries.setPrefHeight(280); rows.setPrefHeight(240);
        column(summaries,"Instance",s->s.instanceName()); column(summaries,"Rang",s->""+s.rank());
        column(summaries,"Configuration",s->s.configLabel());
        column(summaries,"Algorithme",s->s.algorithmId()); column(summaries,"Réussites",s->s.feasibleRuns()+"/"+s.totalRuns());
        column(summaries,"Meilleur",s->s.softCostSummary()==null?"—":format(s.softCostSummary().min()));
        column(summaries,"Moyenne",s->s.softCostSummary()==null?"—":format(s.softCostSummary().mean()));
        column(summaries,"Écart-type",s->s.softCostSummary()==null?"—":s.softCostSummary().sampleStdDev().stream().mapToObj(ExperimentLabController::format).findFirst().orElse("—"));
        column(summaries,"Violations",s->s.hardViolationsSummary()==null?"—":format(s.hardViolationsSummary().mean()));
        column(summaries,"Durée ms",s->s.runtimeMillisSummary()==null?"—":format(s.runtimeMillisSummary().mean()));
        column(summaries,"Écart optimum",s->s.bestGap().applicable()?format(s.bestGap().absoluteGap()):"—");
        column(rows,"Instance",r->r.instanceName()); column(rows,"Algorithme",r->r.algorithmId());
        column(rows,"Graine",r->""+r.seed()); column(rows,"H",r->""+r.hardViolations()); column(rows,"Coût",r->format(r.softCost()));
        column(rows,"Durée ms",r->format(r.wallElapsedMillis())); column(rows,"État",r->r.succeeded()?r.status():r.errorMessage());
    }
    private static <T> void column(TableView<T> table, String title, Function<T,String> value) {
        TableColumn<T,String> c = new TableColumn<>(title); c.setCellValueFactory(v->new SimpleStringProperty(value.apply(v.getValue())));
        c.setPrefWidth(title.equals("Algorithme")?150:105); table.getColumns().add(c);
    }
    private static String format(double n) { return Double.isFinite(n)?String.format(Locale.ROOT,"%.2f",n):"—"; }
    private void launch(boolean tuning, String target, String grid) {
        if(active!=null&&active.isRunning())return;
        try {
            List<Integer> counts = Arrays.stream(sizes.getText().split(",")).map(String::trim).map(Integer::parseInt).distinct().toList();
            if(counts.isEmpty()||counts.stream().anyMatch(n->n<1||n>150))throw new IllegalArgumentException("Choisissez des tailles entre 1 et 150");
            List<OptimizationConfiguration> configs = new ArrayList<>();
            List<String> ids = tuning?List.of(target):algorithms.entrySet().stream().filter(e->e.getValue().isSelected()).map(Map.Entry::getKey).toList();
            for(String id:ids) {
                var base = settings==null ? new OptimizationConfiguration(id,42,100000,Optional.of(Duration.ofSeconds(1)),OptionalInt.empty(),
                        new OptimizationConfiguration.Weights(1,1,1),"saved-schedule.v1") : settings.buildOptimizationConfiguration(id);
                for(String engine:tuning?grid.lines().filter(l->!l.isBlank()).toList():List.of(base.engineConfigJson())) {
                    configs.add(new OptimizationConfiguration(id,42,100000,Optional.of(Duration.ofMillis((long)(seconds.getValue()*1000))),
                            OptionalInt.empty(),base.weights(),"saved-schedule.v1",engine));
                }
            }
            if(configs.isEmpty())throw new IllegalArgumentException("Sélectionnez au moins un algorithme");
            var source=dataService.getCurrentWeek();
            var service=dataService.experimentService();
            cancelled.set(false); run.setDisable(true);
            List<Integer> selectedSizes=tuning?List.of(counts.get(0)):counts;
            active = new Task<>() {
                @Override protected ExperimentService.Report call() {
                    return service.compare(source,selectedSizes,configs,this::updateMessage,cancelled::get,tuning);
                }
            };
            status.textProperty().bind(active.messageProperty());
            active.setOnSucceeded(e->{status.textProperty().unbind(); run.setDisable(false); applyReport(active.getValue());});
            active.setOnFailed(e->{status.textProperty().unbind();run.setDisable(false);status.setText("Erreur : "+active.getException().getMessage());});
            Thread worker=new Thread(active,"experiment-lab");worker.setDaemon(true);worker.start();
        }catch(RuntimeException error){status.setText(error.getMessage());}
    }
    private void applyReport(ExperimentService.Report value) {
        report=value; summaries.getItems().setAll(value.summaries());rows.getItems().setAll(value.rows());
        experimentCode.setText(value.code());
        instance.getItems().setAll(value.rows().stream().map(r->r.instanceName()).distinct().toList());
        if(!instance.getItems().isEmpty())instance.getSelectionModel().selectFirst();
        savedCurves.getItems().setAll(dataService.savedExperimentCurves(value.code()));
        savedStatistics.getItems().setAll(dataService.experimentService().savedStatistics(value.code()));
        status.setText(value.code()+" · "+value.rows().size()+" exécutions · "+value.rows().stream().filter(r->!r.succeeded()).count()+" échecs");
        drawBoxes();
    }
    private void loadReport() {
        try{applyReport(dataService.experimentService().load(experimentCode.getText().trim()));}catch(RuntimeException error){status.setText(error.getMessage());}
    }
    private void export(boolean summary) {
        if(report==null)return;
        FileChooser chooser=new FileChooser();chooser.setInitialFileName(summary?"comparison-summary.csv":"comparison-runs.csv");
        File file=chooser.showSaveDialog(rootNode.getScene().getWindow());if(file==null)return;
        try{if(summary)CsvExporter.writeSummaries(file.toPath(),report.summaries());else CsvExporter.writeRawRuns(file.toPath(),report.rows());}
        catch(IOException error){status.setText(error.getMessage());}
    }
    private void importReport() {
        FileChooser chooser=new FileChooser();File file=chooser.showOpenDialog(rootNode.getScene().getWindow());if(file==null)return;
        try{var imported=CsvExporter.readRawRuns(Files.readString(file.toPath()));
            applyReport(new ExperimentService.Report("CSV importé",imported,new ExperimentRunner().summarizeAndRank(imported,Map.of())));
        }catch(Exception error){status.setText(error.getMessage());}
    }
    private void drawBoxes() {
        var g=boxes.getGraphicsContext2D();g.clearRect(0,0,boxes.getWidth(),boxes.getHeight());
        if(report==null)return;
        var cells=report.summaries().stream().filter(s->Objects.equals(s.instanceName(),instance.getValue())&&s.softCostSummary()!=null).toList();
        boxes.setHeight(Math.max(120,cells.size()*43+35));
        double max=cells.stream().mapToDouble(s->s.softCostSummary().max()).max().orElse(1);if(max==0)max=1;
        double scale=Math.max(1,boxes.getWidth()-240)/max;
        for(int i=0;i<cells.size();i++){
            var s=cells.get(i);var stats=s.softCostSummary();double y=25+i*43;
            g.setFill(Color.web("#2e3c52"));g.fillText(s.algorithmId(),0,y+4);
            double x=180;
            g.setStroke(Color.web("#2e3c52"));g.strokeLine(x+stats.min()*scale,y,x+stats.max()*scale,y);
            g.setFill(Color.web("#85d69c"));g.fillRect(x+stats.q1()*scale,y-10,Math.max(2,(stats.q3()-stats.q1())*scale),20);
            g.setStroke(Color.web("#005700"));g.strokeLine(x+stats.median()*scale,y-10,x+stats.median()*scale,y+10);
            g.setFill(Color.web("#343434"));g.fillText(format(stats.min())+" — "+format(stats.max()),x+stats.max()*scale+8,y+4);
        }
    }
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
    public static List<ExperimentRow> importRowsFromCsv(Path file) throws IOException {
        String csv = Files.readString(file, StandardCharsets.UTF_8);
        var table = com.hospitalscheduler.experiments.CsvExporter.parseTable(csv);
        if (table.isEmpty()) return List.of();
        if (table.get(0).get(0).equals("instance")) {
            return com.hospitalscheduler.experiments.CsvExporter.readRawRuns(csv).stream()
                    .map(r -> new ExperimentRow(r.algorithmId(), r.seed(), r.completedIterations(), r.hardViolations(),
                            r.softCost(), (long)r.wallElapsedMillis(), r.status())).toList();
        }
        List<ExperimentRow> rows = new ArrayList<>();
        for (int i=1; i<table.size(); i++) {
            var r=table.get(i);
            if(r.size()!=7) throw new IllegalArgumentException("Ligne CSV invalide " + (i+1));
            rows.add(new ExperimentRow(r.get(0), Long.parseLong(r.get(1)), Integer.parseInt(r.get(2)),
                    Integer.parseInt(r.get(3)), Double.parseDouble(r.get(4)), Long.parseLong(r.get(5)), r.get(6)));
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
