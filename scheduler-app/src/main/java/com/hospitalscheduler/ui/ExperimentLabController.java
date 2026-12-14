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

/** The required comparison, with optional tuning and saved-run details kept out of the main flow. */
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
    private final Label status = new Label("Select algorithms, then run the comparison. Each gets 20 different seeds per size.");
    private final TextField experimentCode = new TextField();
    private final ComboBox<String> instance = new ComboBox<>();
    private final Canvas boxes = new Canvas(850, 200);
    private final TableView<ExperimentRunner.AlgorithmSummary> summaries = new TableView<>();
    private final TableView<com.hospitalscheduler.repository.ExperimentSnapshot.Summary> savedStatistics = new TableView<>();
    private final TableView<ExperimentRunner.ExperimentRunRow> rows = new TableView<>();
    private final LineChart<Number,Number> curves = new LineChart<>(new NumberAxis(), new NumberAxis());
    private final ComboBox<ScheduleSnapshot.Stored> savedCurves = new ComboBox<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Button run = new Button("Run comparison");
    private final Button tune = new Button("Compare values");
    private final TableColumn<ExperimentRunner.AlgorithmSummary,String> configurationColumn;
    private ExperimentService.Report report;
    private Task<ExperimentService.Report> active;

    public ExperimentLabController(HospitalDataService data) { this(data, null); }
    public ExperimentLabController(HospitalDataService data, AlgorithmSettingsController settings) {
        this.dataService = data;
        this.settings = settings;
        rootNode.setPadding(new Insets(24));
        Label title = new Label("Experiments"); title.getStyleClass().add("page-title");
        Label help = new Label("Compare algorithms fairly on generated test data. Your hospital timetable stays unchanged.");
        help.getStyleClass().add("page-subtitle"); help.setWrapText(true);
        FlowPane choices = new FlowPane(14,10);
        for (var algorithm : data.getOptimizerRegistry().algorithms()) {
            CheckBox choice = new CheckBox(algorithm.name()); choice.setSelected(true);
            algorithms.put(algorithm.code(), choice); choices.getChildren().add(choice);
        }
        sizes.setPrefWidth(150); seconds.setPrefWidth(100);
        Button stop = new Button("Stop"); stop.setOnAction(e -> cancelled.set(true));
        run.getStyleClass().add("btn-primary"); run.setOnAction(e -> launch(null, null, null));
        FlowPane controls = new FlowPane(10,8, new Label("Request counts"), sizes,
                new Label("Seconds per run"), seconds, run, stop);
        Label rules = new Label("20 seeds per algorithm and size. Same data, starting timetable and time limit. Branch and Bound: up to 15 requests.");
        rules.setWrapText(true); status.setWrapText(true);
        VBox setup = card(new Label("1. Choose the comparison"), choices, controls, rules, status);
        configureTables();
        configurationColumn = column(summaries,"Tested setting",this::testedSetting);
        configurationColumn.setPrefWidth(170);
        configurationColumn.setVisible(false);
        summaries.setId("experiment-results");
        instance.setPromptText("Choose a request count"); instance.setOnAction(e -> showInstance());
        Button exportSummary = new Button("Export report CSV"); exportSummary.setOnAction(e -> export(true));
        Button exportRuns = new Button("Export runs CSV"); exportRuns.setOnAction(e -> export(false));
        Label reading = new Label("Rank 1 is best. Valid runs have zero conflicts. Lower cost is better; a smaller standard deviation means more consistent results.");
        reading.setWrapText(true);
        VBox results = card(new Label("2. Read the results"), new FlowPane(10,8,instance,exportSummary,exportRuns),
                reading, summaries, new Label("Cost distribution: box = middle half, line = median, ends = minimum and maximum."), boxes);
        boxes.widthProperty().bind(rootNode.widthProperty().subtract(90));
        boxes.widthProperty().addListener((o,a,b) -> drawBoxes());
        rootNode.getChildren().addAll(title, help, setup, results, buildTuning(), buildDetails());
    }
    private static VBox card(javafx.scene.Node... nodes) {
        VBox card = new VBox(12,nodes); card.getStyleClass().add("card"); card.setPadding(new Insets(18)); return card;
    }
    private TitledPane buildTuning() {
        ComboBox<String> target = new ComboBox<>();
        target.getItems().setAll("ga.v1","sa.v1","tabu.v1","hc.v1","memetic.v1");
        target.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(String code) { return code == null ? "" : algorithmName(code); }
            @Override public String fromString(String text) { return null; }
        });
        Label parameter = new Label(); TextField values = new TextField();
        Spinner<Integer> size = new Spinner<>(1,150,6);
        Runnable defaults = () -> {
            String id=target.getValue(); parameter.setText(parameterLabel(id));
            values.setText(id.equals("sa.v1") ? "0.90,0.95,0.99" : id.equals("tabu.v1") ? "5,10,20"
                    : id.equals("hc.v1") ? "0,2,5" : "0.05,0.2,0.4");
        };
        target.setOnAction(e -> defaults.run()); target.setValue("ga.v1"); defaults.run();
        tune.setOnAction(e -> launch(target.getValue(), values.getText(), size.getValue()));
        Label help = new Label("Try a few values for one setting, using 20 seeds on separate tuning data. The time limit above applies to every run.");
        help.setWrapText(true);
        TitledPane pane = new TitledPane("Parameter tuning (optional)", card(help,
                new FlowPane(10,8,new Label("Algorithm"),target,new Label("Requests"),size),
                new FlowPane(10,8,parameter,values,tune)));
        pane.setExpanded(false); return pane;
    }
    private TitledPane buildDetails() {
        experimentCode.setPromptText("Saved experiment code"); experimentCode.setPrefWidth(360);
        Button load = new Button("Load experiment"); load.setOnAction(e -> {
            if (active != null && active.isRunning()) return;
            try { applyReport(dataService.experimentService().load(experimentCode.getText().trim())); }
            catch (RuntimeException error) { status.setText(error.getMessage()); }
        });
        savedStatistics.setPrefHeight(180);
        column(savedStatistics,"Instance",s->s.instanceCode());
        column(savedStatistics,"Algorithm",s->s.algorithm().name());
        column(savedStatistics,"Valid / saved",s->s.feasibleCount()+"/"+s.runCount());
        column(savedStatistics,"Mean cost",s->format(s.meanSoftCost()));
        column(savedStatistics,"Std. dev.",s->s.sampleStddevSoftCost().isPresent()?format(s.sampleStddevSoftCost().getAsDouble()):"—");
        column(savedStatistics,"Mean conflicts",s->format(s.meanHardViolations()));
        column(savedStatistics,"Mean time (s)",s->format(s.meanWallSeconds()));
        curves.setAnimated(false); curves.setCreateSymbols(false); curves.setPrefHeight(230);
        curves.getXAxis().setLabel("Progress sample"); curves.getYAxis().setLabel("Cost");
        savedCurves.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(ScheduleSnapshot.Stored s) { return s==null?"":algorithmName(s.snapshot().algorithm().code())+" · seed "+s.snapshot().randomSeed()+" · #"+s.id(); }
            @Override public ScheduleSnapshot.Stored fromString(String s) { return null; }
        });
        Button curve = new Button("Show saved curve"); curve.setOnAction(e -> {
            var saved = savedCurves.getValue(); if(saved==null)return;
            curves.getData().clear();
            var series = new XYChart.Series<Number,Number>(); series.setName(savedCurves.getConverter().toString(saved));
            var history = saved.snapshot().history();
            for(int i=0;i<history.size();i++) series.getData().add(new XYChart.Data<>(i,history.get(i).softCost()));
            curves.getData().add(series);
        });
        TitledPane pane = new TitledPane("Saved experiments and run details",card(
                new FlowPane(10,8,experimentCode,load), new Label("Database statistics (all saved results)"),savedStatistics,
                new Label("Individual runs"),rows,new FlowPane(10,8,savedCurves,curve),curves));
        pane.setExpanded(false); return pane;
    }
    public VBox getRoot() { return rootNode; }
    public void shutdown() { cancelled.set(true); }
    private void configureTables() {
        summaries.setPrefHeight(260); rows.setPrefHeight(220);
        column(summaries,"Rank",s->""+s.rank());
        column(summaries,"Algorithm",s->algorithmName(s.algorithmId()));
        column(summaries,"Valid runs",s->s.feasibleRuns()+"/"+s.totalRuns());
        column(summaries,"Best cost",s->s.softCostSummary()==null?"—":format(s.softCostSummary().min()));
        column(summaries,"Mean cost",s->s.softCostSummary()==null?"—":format(s.softCostSummary().mean()));
        column(summaries,"Std. dev.",s->s.softCostSummary()==null?"—":s.softCostSummary().sampleStdDev().stream().mapToObj(ExperimentLabController::format).findFirst().orElse("—"));
        column(summaries,"Mean conflicts",s->s.hardViolationsSummary()==null?"—":format(s.hardViolationsSummary().mean()));
        column(summaries,"Mean time (ms)",s->s.runtimeMillisSummary()==null?"—":format(s.runtimeMillisSummary().mean()));
        column(summaries,"Gap to optimum",s->s.bestGap().applicable()?format(s.bestGap().absoluteGap()):"—");
        column(rows,"Instance",r->r.instanceName()); column(rows,"Algorithm",r->algorithmName(r.algorithmId()));
        column(rows,"Seed",r->""+r.seed()); column(rows,"Conflicts",r->""+r.hardViolations()); column(rows,"Cost",r->format(r.softCost()));
        column(rows,"Time (ms)",r->format(r.wallElapsedMillis())); column(rows,"Status",r->r.succeeded()?r.status():r.errorMessage());
        summaries.setPlaceholder(new Label("Run a comparison to see the results."));
    }
    private String algorithmName(String id) {
        return dataService.getOptimizerRegistry().algorithm(id).name();
    }
    private static <T> TableColumn<T,String> column(TableView<T> table, String title, Function<T,String> value) {
        TableColumn<T,String> c = new TableColumn<>(title); c.setCellValueFactory(v->new SimpleStringProperty(value.apply(v.getValue())));
        c.setPrefWidth(title.equals("Algorithm")?155:105); table.getColumns().add(c); return c;
    }
    private static String format(double n) { return Double.isFinite(n)?String.format(Locale.ROOT,"%.2f",n):"—"; }
    private static String parameterName(String id) {
        return switch(id) { case "sa.v1" -> "alpha"; case "tabu.v1" -> "tenure"; case "hc.v1" -> "maxRestarts"; default -> "mutationProbability"; };
    }
    private static String parameterLabel(String id) {
        return switch(id) { case "sa.v1" -> "Cooling rate values"; case "tabu.v1" -> "Tabu tenure values"; case "hc.v1" -> "Restart counts"; default -> "Mutation rate values"; };
    }
    private String testedSetting(ExperimentRunner.AlgorithmSummary summary) {
        var config = HospitalWeekJsonCodec.parseObjectJson(summary.configLabel());
        return parameterLabel(summary.algorithmId()).replace(" values", "") + ": "
                + config.get(parameterName(summary.algorithmId()));
    }
    private void launch(String target, String values, Integer tuningSize) {
        if(active!=null&&active.isRunning())return;
        try {
            boolean tuning = target != null;
            List<Integer> counts = tuning ? List.of(tuningSize) : Arrays.stream(sizes.getText().split(","))
                    .map(String::trim).map(Integer::parseInt).distinct().sorted().toList();
            if(counts.isEmpty()||counts.stream().anyMatch(n->n<1||n>150))throw new IllegalArgumentException("Use request counts between 1 and 150.");
            List<OptimizationConfiguration> configs = new ArrayList<>();
            List<String> ids = tuning?List.of(target):algorithms.entrySet().stream().filter(e->e.getValue().isSelected()).map(Map.Entry::getKey).toList();
            for(String id:ids) {
                var base = settings==null ? new OptimizationConfiguration(id,42,100000,Optional.of(Duration.ofSeconds(1)),OptionalInt.empty(),
                        new OptimizationConfiguration.Weights(1,1,1),"saved-schedule.v1") : settings.buildOptimizationConfiguration(id);
                List<String> engines = tuning ? tuningJson(id,base.engineConfigJson(),values) : List.of(base.engineConfigJson());
                for(String engine:engines) {
                    dataService.getOptimizerRegistry().create(id, dataService.getCurrentWeek().startsOn(), engine);
                    configs.add(new OptimizationConfiguration(id,42,100000,Optional.of(Duration.ofMillis((long)(seconds.getValue()*1000))),
                            OptionalInt.empty(),base.weights(),"saved-schedule.v1",engine));
                }
            }
            if(configs.isEmpty())throw new IllegalArgumentException("Select at least one algorithm.");
            var source=dataService.getCurrentWeek(); var service=dataService.experimentService();
            cancelled.set(false); run.setDisable(true); tune.setDisable(true);
            curves.getData().clear();
            active = new Task<>() {
                @Override protected ExperimentService.Report call() {
                    return service.compare(source,counts,configs,this::updateMessage,cancelled::get,tuning);
                }
            };
            status.textProperty().bind(active.messageProperty());
            active.setOnSucceeded(e->{finish();applyReport(active.getValue());});
            active.setOnFailed(e->{finish();status.setText("Error: "+active.getException().getMessage());});
            Thread worker=new Thread(active,"experiment-lab");worker.setDaemon(true);worker.start();
        }catch(RuntimeException error){status.setText(error.getMessage());}
    }
    static List<String> tuningJson(String id, String base, String values) {
        List<String> result = new ArrayList<>();
        for (String value : values.split(",")) {
            double number = Double.parseDouble(value.trim());
            if (!Double.isFinite(number)) throw new IllegalArgumentException("Enter finite numeric values separated by commas.");
            boolean integral = id.equals("tabu.v1") || id.equals("hc.v1");
            if (integral && (number != Math.rint(number) || number < (id.equals("tabu.v1") ? 1 : 0)))
                throw new IllegalArgumentException("Use whole numbers: positive tenure, or zero or more restarts.");
            if (!integral && (number < 0 || number > 1 || id.equals("sa.v1") && (number == 0 || number == 1)))
                throw new IllegalArgumentException("Rates must be between 0 and 1 (excluding both ends for cooling).");
            var config = new LinkedHashMap<>(HospitalWeekJsonCodec.parseObjectJson(base));
            config.put(parameterName(id), integral ? (Object)(long)number : number);
            // Alpha applies to geometric cooling; leave other settings intact.
            if (id.equals("sa.v1")) { config.put("cooling","GEOMETRIC"); config.remove("step"); }
            result.add(config.entrySet().stream().map(e -> HospitalWeekJsonCodec.quoteJson(e.getKey())+":"
                    +(e.getValue() instanceof String text ? HospitalWeekJsonCodec.quoteJson(text) : e.getValue().toString()))
                    .collect(java.util.stream.Collectors.joining(",","{","}")));
        }
        return result.stream().distinct().toList();
    }
    private void finish() { status.textProperty().unbind();run.setDisable(false);tune.setDisable(false); }
    private void applyReport(ExperimentService.Report value) {
        report=value; rows.getItems().setAll(value.rows()); curves.getData().clear();
        experimentCode.setText(value.code());
        configurationColumn.setVisible(value.summaries().stream().collect(java.util.stream.Collectors.groupingBy(
                s->s.instanceName()+"|"+s.algorithmId(),java.util.stream.Collectors.counting())).values().stream().anyMatch(n->n>1));
        instance.getItems().setAll(value.rows().stream().map(r->r.instanceName()).distinct().toList());
        if(!instance.getItems().isEmpty())instance.getSelectionModel().selectFirst(); else showInstance();
        savedCurves.getItems().setAll(dataService.savedExperimentCurves(value.code()));
        if(!savedCurves.getItems().isEmpty())savedCurves.getSelectionModel().selectFirst();
        savedStatistics.getItems().setAll(dataService.experimentService().savedStatistics(value.code()));
        status.setText((cancelled.get()?"Stopped. ":"Finished. ")+value.rows().size()+" runs · "
                +value.rows().stream().filter(r->!r.succeeded()).count()+" failed. Results saved as "+value.code());
    }
    private void showInstance() {
        summaries.getItems().setAll(report==null?List.of():report.summaries().stream()
                .filter(s->Objects.equals(s.instanceName(),instance.getValue())).toList()); drawBoxes();
    }
    private void export(boolean summary) {
        if(report==null){status.setText("Run or load an experiment first.");return;}
        FileChooser chooser=new FileChooser();chooser.setInitialFileName(summary?"comparison-summary.csv":"comparison-runs.csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files","*.csv"));
        File file=chooser.showSaveDialog(rootNode.getScene().getWindow());if(file==null)return;
        try{if(summary)CsvExporter.writeSummaries(file.toPath(),report.summaries());else CsvExporter.writeRawRuns(file.toPath(),report.rows());
            status.setText("Exported "+file.getName());}
        catch(IOException error){status.setText(error.getMessage());}
    }
    private void drawBoxes() {
        var g=boxes.getGraphicsContext2D();g.clearRect(0,0,boxes.getWidth(),boxes.getHeight());
        if(report==null)return;
        var cells=summaries.getItems().stream().filter(s->s.softCostSummary()!=null).toList();
        boxes.setHeight(Math.max(90,cells.size()*38+35));
        double max=cells.stream().mapToDouble(s->s.softCostSummary().max()).max().orElse(1);if(max==0)max=1;
        double scale=Math.max(1,boxes.getWidth()-320)/max;
        for(int i=0;i<cells.size();i++){
            var s=cells.get(i);var stats=s.softCostSummary();double y=25+i*38;
            String label = configurationColumn.isVisible() ? testedSetting(s) : algorithmName(s.algorithmId());
            g.setFill(Color.web("#2e3c52"));g.fillText(label,0,y+4);
            double x=190;
            g.setStroke(Color.web("#2e3c52"));g.strokeLine(x+stats.min()*scale,y,x+stats.max()*scale,y);
            g.setFill(Color.web("#85d69c"));g.fillRect(x+stats.q1()*scale,y-9,Math.max(2,(stats.q3()-stats.q1())*scale),18);
            g.setStroke(Color.web("#005700"));g.strokeLine(x+stats.median()*scale,y-9,x+stats.median()*scale,y+9);
            g.setFill(Color.web("#343434"));g.fillText(format(stats.min())+" – "+format(stats.max()),x+stats.max()*scale+8,y+4);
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
            if(r.size()!=7) throw new IllegalArgumentException("Invalid CSV row " + (i+1));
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
