package com.hospitalscheduler.optimization.config;

import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.common.IntegerStabilityEvaluator;
import java.time.LocalDate;
import java.time.LocalDateTime;
import com.hospitalscheduler.optimization.genetic.GeneticConfig;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer.SelectionStrategy;
import com.hospitalscheduler.optimization.tabu.TabuSearchConfig;
import com.hospitalscheduler.optimization.simulatedAnnealing.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

/** Strict, dependency-free codec for the fixed configuration envelope, not a general JSON API. */
public final class OptimizationConfigurationCodec {
    private static final Set<String> FIELDS = Set.of("schemaVersion", "algorithmId", "seed", "maxIterations",
            "maxActiveTimeNanos", "maxStagnantIterations", "weights", "initialization", "engine");

    public OptimizationConfiguration decode(String json) {
        Map<String, Object> root = object(new Parser(json).parse());
        Set<String> fields = new HashSet<>(root.keySet()); fields.remove("objective");
        if (!fields.equals(FIELDS)) throw new IllegalArgumentException("Missing or unsupported configuration fields");
        if (integer(root.get("schemaVersion")) != 1) throw new IllegalArgumentException("Unsupported configuration schema");
        Map<String, Object> weights = object(root.get("weights"));
        exactFields(weights, Set.of("waiting", "idle", "load"));
        if (root.containsKey("objective") && "stability-integer.v1".equals(object(root.get("objective")).get("type"))) {
            // Reject fractional JSON values before double rounding could disguise them as integers.
            for (String key : List.of("waiting", "idle")) {
                long value = integer(weights.get(key));
                if (value < 0 || value > StabilityObjective.MAX_EXACT) throw new IllegalArgumentException("Stability weight exceeds exact integer range");
            }
            if (number(weights.get("load")).signum() != 0) throw new IllegalArgumentException("Exact stability requires zero workload weight");
        }
        return new OptimizationConfiguration(string(root.get("algorithmId")), integer(root.get("seed")),
                intValue(root.get("maxIterations")), root.get("maxActiveTimeNanos") == null ? Optional.empty()
                        : Optional.of(Duration.ofNanos(integer(root.get("maxActiveTimeNanos")))),
                root.get("maxStagnantIterations") == null ? OptionalInt.empty() : OptionalInt.of(intValue(root.get("maxStagnantIterations"))),
                new OptimizationConfiguration.Weights(weight(weights.get("waiting")),
                        weight(weights.get("idle")), weight(weights.get("load"))),
                string(root.get("initialization")), flatObject(object(root.get("engine"))),
                root.containsKey("objective") ? Optional.of(stability(object(root.get("objective")))) : Optional.empty());
    }

    public String encode(OptimizationConfiguration config) {
        Objects.requireNonNull(config);
        String encoded = "{\"schemaVersion\":1,\"algorithmId\":\"" + config.algorithmId() + "\",\"seed\":" + config.seed()
                + ",\"maxIterations\":" + config.maxIterations() + ",\"maxActiveTimeNanos\":"
                + (config.maxActiveTime().isPresent() ? config.maxActiveTime().get().toNanos() : "null")
                + ",\"maxStagnantIterations\":" + (config.maxStagnantIterations().isPresent() ? config.maxStagnantIterations().getAsInt() : "null")
                + ",\"weights\":{\"waiting\":" + decimal(config.weights().waiting()) + ",\"idle\":" + decimal(config.weights().idle())
                + ",\"load\":" + decimal(config.weights().load()) + "},\"initialization\":\"" + config.initialization() + "\",\"engine\":" + config.engineConfigJson()
                + config.stability().map(value -> ",\"objective\":" + stabilityJson(value)).orElse("") + "}";
        if (encoded.length() > 65536) throw new IllegalArgumentException("Configuration including stability reference exceeds size limit");
        return encoded;
    }
    public String engineConfig(String json) {
        if (!object(new Parser(json).parse()).isEmpty()) throw new IllegalArgumentException("Current engines accept no engine settings");
        return "{}";
    }
    /** Canonical engine object for the selected registered configuration family. */
    public String engineConfig(String algorithmId, String json) {
        if ((algorithmId.equals("ga.v1") || algorithmId.equals("memetic.v1"))) return geneticJson(geneticConfig(json));
        if (algorithmId.equals("sa.v1")) return annealingJson(annealingConfig(json));
        if (algorithmId.equals("hc.v1")) {
            HillClimbingSettings c = hillClimbingConfig(json);
            return "{\"strategy\":\"" + c.strategy() + "\",\"maxRestarts\":" + c.maxRestarts() + ",\"restartSteps\":" + c.restartSteps() + "}";
        }
        if (algorithmId.equals("tabu.v1")) {
            TabuSearchConfig c = TabuSearchConfig.fromJson(json);
            return "{\"tenure\":" + c.tenure() + ",\"aspiration\":" + c.aspiration()
                    + ",\"diversification\":" + c.diversification() + ",\"diversificationAfter\":" + c.diversificationAfter() + "}";
        }
        if (!Set.of("greedy.v1", "bb.v1").contains(algorithmId)) throw new IllegalArgumentException("Unsupported algorithm: " + algorithmId);
        return engineConfig(json);
    }
    /** Settings accepted by the existing Hill Climbing constructors. */
    public record HillClimbingSettings(SelectionStrategy strategy, int maxRestarts, int restartSteps) {
        public HillClimbingSettings {
            Objects.requireNonNull(strategy);
            if (maxRestarts < 0 || restartSteps < 1) throw new IllegalArgumentException("Invalid Hill Climbing restart settings");
        }
    }
    public static HillClimbingSettings hillClimbingConfig(String json) {
        Map<String, Object> values = object(new Parser(json).parse());
        if (!Set.of("strategy", "maxRestarts", "restartSteps").containsAll(values.keySet()))
            throw new IllegalArgumentException("Unsupported Hill Climbing settings");
        return new HillClimbingSettings(SelectionStrategy.valueOf(optionString(values, "strategy", "STEEPEST_DESCENT")),
                optionInt(values, "maxRestarts", 0), optionInt(values, "restartSteps", 4));
    }
    /** Existing SA constructor parameters; validation is delegated to the algorithm and cooling constructors. */
    public record AnnealingSettings(CoolingSchedule coolingSchedule, double hardPenaltyWeight, boolean autoCalibrateT0,
            double targetInitialAcceptance, int calibrationSamples, boolean reheatingEnabled,
            int reheatStagnationThreshold, double reheatFactor, int maxReheats) {
        public SimulatedAnnealingOptimizer create() {
            return new SimulatedAnnealingOptimizer(coolingSchedule, hardPenaltyWeight, autoCalibrateT0,
                    targetInitialAcceptance, calibrationSamples, reheatingEnabled, reheatStagnationThreshold, reheatFactor, maxReheats);
        }
    }
    public static AnnealingSettings annealingConfig(String json) {
        Map<String, Object> values = object(new Parser(json).parse());
        String cooling = optionString(values, "cooling", "GEOMETRIC");
        if (!Set.of("GEOMETRIC", "LINEAR").contains(cooling)) throw new IllegalArgumentException("Unsupported cooling strategy");
        Set<String> keys = new HashSet<>(Set.of("cooling", "initialTemperature", "minTemperature", "hardPenaltyWeight",
                "autoCalibrateT0", "targetInitialAcceptance", "calibrationSamples", "reheatingEnabled",
                "reheatStagnationThreshold", "reheatFactor", "maxReheats"));
        keys.add(cooling.equals("GEOMETRIC") ? "alpha" : "step");
        if (!keys.containsAll(values.keySet())) throw new IllegalArgumentException("Unsupported annealing settings");
        double initial = optionDouble(values, "initialTemperature", 100);
        double minimum = optionDouble(values, "minTemperature", 0.01);
        CoolingSchedule schedule = cooling.equals("GEOMETRIC")
                ? new GeometricCooling(initial, optionDouble(values, "alpha", 0.95), minimum)
                : new LinearCooling(initial, optionDouble(values, "step", 1), minimum);
        var config = new AnnealingSettings(schedule,
                optionDouble(values, "hardPenaltyWeight", SimulatedAnnealingOptimizer.DEFAULT_HARD_PENALTY),
                optionBoolean(values, "autoCalibrateT0", false),
                optionDouble(values, "targetInitialAcceptance", SimulatedAnnealingOptimizer.DEFAULT_TARGET_ACCEPTANCE),
                optionInt(values, "calibrationSamples", SimulatedAnnealingOptimizer.DEFAULT_CALIBRATION_SAMPLES),
                optionBoolean(values, "reheatingEnabled", false),
                optionInt(values, "reheatStagnationThreshold", SimulatedAnnealingOptimizer.DEFAULT_REHEAT_STAGNATION),
                optionDouble(values, "reheatFactor", SimulatedAnnealingOptimizer.DEFAULT_REHEAT_FACTOR),
                optionInt(values, "maxReheats", SimulatedAnnealingOptimizer.DEFAULT_MAX_REHEATS));
        config.create(); // Reuse all existing constructor range checks, including inactive options.
        return config;
    }
    private static String annealingJson(AnnealingSettings c) {
        CoolingSchedule cooling = c.coolingSchedule();
        String rate = cooling instanceof GeometricCooling geometric ? "\"alpha\":" + decimal(geometric.alpha())
                : "\"step\":" + decimal(((LinearCooling) cooling).step());
        return "{\"cooling\":\"" + cooling.getName() + "\",\"initialTemperature\":" + decimal(cooling.initialTemperature())
                + ",\"minTemperature\":" + decimal(cooling.minTemperature()) + "," + rate
                + ",\"hardPenaltyWeight\":" + decimal(c.hardPenaltyWeight()) + ",\"autoCalibrateT0\":" + c.autoCalibrateT0()
                + ",\"targetInitialAcceptance\":" + decimal(c.targetInitialAcceptance()) + ",\"calibrationSamples\":" + c.calibrationSamples()
                + ",\"reheatingEnabled\":" + c.reheatingEnabled() + ",\"reheatStagnationThreshold\":" + c.reheatStagnationThreshold()
                + ",\"reheatFactor\":" + decimal(c.reheatFactor()) + ",\"maxReheats\":" + c.maxReheats() + "}";
    }
    private static boolean optionBoolean(Map<String, Object> values, String key, boolean fallback) {
        if (!values.containsKey(key)) return fallback;
        if (!(values.get(key) instanceof Boolean flag)) throw new IllegalArgumentException("JSON boolean required: " + key);
        return flag;
    }
    /** Uses the same bounded JSON parser as the persisted envelope. Omitted GA options receive effective defaults. */
    public static GeneticConfig geneticConfig(String json) {
        Map<String, Object> values = object(new Parser(json).parse());
        Set<String> keys = Set.of("populationSize", "initialization", "selection", "tournamentSize", "crossover",
                "crossoverProbability", "mutationProbability", "eliteCount", "repairAttempts", "samplingAttempts",
                "localImprovementFraction", "localEvaluationQuota");
        if (!keys.containsAll(values.keySet())) throw new IllegalArgumentException("Unsupported genetic settings");
        GeneticConfig d = GeneticConfig.defaults();
        return new GeneticConfig(optionInt(values, "populationSize", d.populationSize()),
                GeneticConfig.Initialization.valueOf(optionString(values, "initialization", d.initialization().name())),
                GeneticConfig.Selection.valueOf(optionString(values, "selection", d.selection().name())),
                optionInt(values, "tournamentSize", d.tournamentSize()),
                GeneticConfig.Crossover.valueOf(optionString(values, "crossover", d.crossover().name())),
                optionDouble(values, "crossoverProbability", d.crossoverProbability()),
                optionDouble(values, "mutationProbability", d.mutationProbability()),
                optionInt(values, "eliteCount", d.eliteCount()), optionInt(values, "repairAttempts", d.repairAttempts()),
                optionInt(values, "samplingAttempts", d.samplingAttempts()),
                optionDouble(values, "localImprovementFraction", d.localImprovementFraction()),
                optionInt(values, "localEvaluationQuota", d.localEvaluationQuota()));
    }
    private static int optionInt(Map<String, Object> values, String key, int fallback) {
        return values.containsKey(key) ? intValue(values.get(key)) : fallback;
    }
    private static double optionDouble(Map<String, Object> values, String key, double fallback) {
        return values.containsKey(key) ? weight(values.get(key)) : fallback;
    }
    private static String optionString(Map<String, Object> values, String key, String fallback) {
        return values.containsKey(key) ? string(values.get(key)) : fallback;
    }
    private static String geneticJson(GeneticConfig c) {
        return "{\"populationSize\":" + c.populationSize() + ",\"initialization\":\"" + c.initialization()
                + "\",\"selection\":\"" + c.selection() + "\",\"tournamentSize\":" + c.tournamentSize()
                + ",\"crossover\":\"" + c.crossover() + "\",\"crossoverProbability\":" + decimal(c.crossoverProbability())
                + ",\"mutationProbability\":" + decimal(c.mutationProbability()) + ",\"eliteCount\":" + c.eliteCount()
                + ",\"repairAttempts\":" + c.repairAttempts() + ",\"samplingAttempts\":" + c.samplingAttempts()
                + ",\"localImprovementFraction\":" + decimal(c.localImprovementFraction()) + ",\"localEvaluationQuota\":" + c.localEvaluationQuota() + "}";
    }
    private static String flatObject(Map<String, Object> values) {
        StringJoiner fields = new StringJoiner(",", "{", "}");
        values.forEach((key, value) -> {
            // Restrict keys and enum strings before rendering; never emit unescaped arbitrary JSON text.
            if (!key.matches("[A-Za-z][A-Za-z0-9]*")) throw new IllegalArgumentException("Invalid engine key");
            String rendered;
            if (value instanceof String text && text.matches("[A-Z_]+")) rendered = "\"" + text + "\"";
            else if (value instanceof Boolean flag) rendered = flag.toString();
            else rendered = number(value).toString();
            fields.add("\"" + key + "\":" + rendered);
        });
        return fields.toString();
    }
    public FitnessEvaluator evaluator(OptimizationConfiguration config) {
        if (config.stability().isPresent()) throw new IllegalArgumentException("Stability evaluation requires its problem snapshot");
        return new ConfiguredEvaluator(config.weights());
    }
    public FitnessEvaluator evaluator(OptimizationConfiguration config, OptimizationProblem problem) {
        return config.stability().<FitnessEvaluator>map(objective -> objective.type().equals("stability-normalized.v1")
                        ? new com.hospitalscheduler.optimization.common.NormalizedStabilityEvaluator(problem, config.weights(), objective)
                        : new IntegerStabilityEvaluator(problem, config.weights(), objective))
                .orElseGet(() -> evaluator(config));
    }
    public boolean matchesEvaluator(OptimizationConfiguration config, FitnessEvaluator evaluator, OptimizationProblem problem) {
        if (config.stability().isPresent()) {
            if (evaluator instanceof com.hospitalscheduler.optimization.common.NormalizedStabilityEvaluator stable)
                return stable.matches(problem, config.weights(), config.stability().get());
            return evaluator instanceof IntegerStabilityEvaluator stable
                    && stable.matches(problem, config.weights(), config.stability().get());
        }
        return matchesEvaluator(config, evaluator);
    }
    public boolean matchesEvaluator(OptimizationConfiguration config, FitnessEvaluator evaluator) {
        return config.stability().isEmpty() && evaluator instanceof ConfiguredEvaluator configured && configured.weights.equals(config.weights());
    }
    private static StabilityObjective stability(Map<String, Object> map) {
        exactFields(map, Set.of("type", "sourceVersionId", "sourceCode", "monday", "softBound", "reference"));
        if (!Set.of("stability-integer.v1", "stability-normalized.v1").contains(string(map.get("type")))) throw new IllegalArgumentException("Unsupported objective version");
        List<StabilityObjective.Reference> reference = new ArrayList<>();
        object(map.get("reference")).forEach((id, value) -> {
            Map<String, Object> assignment = object(value); exactFields(assignment, Set.of("doctorId", "roomId", "start"));
            try {
                if (!id.matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid reference request ID");
                reference.add(new StabilityObjective.Reference(Long.parseLong(id), integer(assignment.get("doctorId")),
                        integer(assignment.get("roomId")), LocalDateTime.parse(string(assignment.get("start")))));
            } catch (java.time.DateTimeException | NumberFormatException invalid) { throw new IllegalArgumentException("Invalid stability reference", invalid); }
        });
        try {
            return new StabilityObjective(integer(map.get("sourceVersionId")), string(map.get("sourceCode")),
                    LocalDate.parse(string(map.get("monday"))), integer(map.get("softBound")), reference, string(map.get("type")));
        } catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("Invalid objective week", invalid); }
    }
    private static String stabilityJson(StabilityObjective value) {
        StringJoiner references = new StringJoiner(",", "{", "}");
        for (var r : value.reference()) references.add(quote(Long.toString(r.requestId())) + ":{\"doctorId\":" + r.doctorId()
                + ",\"roomId\":" + r.roomId() + ",\"start\":" + quote(r.start().toString()) + "}");
        return "{\"type\":" + quote(value.type()) + ",\"sourceVersionId\":" + value.sourceVersionId() + ",\"sourceCode\":" + quote(value.sourceCode())
                + ",\"monday\":" + quote(value.monday().toString()) + ",\"softBound\":" + value.softBound() + ",\"reference\":" + references + "}";
    }
    private static String quote(String text) {
        StringBuilder result = new StringBuilder(); result.append('"');
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') result.append('\\').append(c);
            else if (c < 32) result.append('\\').append('u').append(String.format("%04x", (int) c));
            else result.append(c);
        }
        return result.append('"').toString();
    }
    /** Retains the shared evaluator and exact-search lower bound without changing its implementation. */
    private static final class ConfiguredEvaluator extends DefaultFitnessEvaluator {
        private final OptimizationConfiguration.Weights weights;
        ConfiguredEvaluator(OptimizationConfiguration.Weights weights) {
            super(weights.waiting(), weights.idle(), weights.load()); this.weights = weights;
        }
    }
    private static String decimal(double value) { return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString(); }
    private static double weight(Object value) {
        BigDecimal decimal = number(value); double result = decimal.doubleValue();
        if (!Double.isFinite(result) || (result == 0 && decimal.signum() != 0)) throw new IllegalArgumentException("Weight outside supported double range");
        return result;
    }
    private static BigDecimal number(Object value) {
        if (!(value instanceof BigDecimal decimal)) throw new IllegalArgumentException("JSON number required");
        return decimal;
    }
    private static long integer(Object value) {
        try { return number(value).longValueExact(); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("Exact long integer required", invalid); }
    }
    private static int intValue(Object value) {
        try { return Math.toIntExact(integer(value)); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("Integer outside supported range", invalid); }
    }
    private static String string(Object value) {
        if (!(value instanceof String text)) throw new IllegalArgumentException("JSON string required");
        return text;
    }
    private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException("JSON object required");
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, entry) -> result.put(string(key), entry));
        return result;
    }
    private static void exactFields(Map<String, Object> map, Set<String> fields) {
        if (!map.keySet().equals(fields)) throw new IllegalArgumentException("Missing or unsupported configuration fields");
    }

    private static final class Parser {
        private final String text;
        private int position;
        Parser(String text) {
            this.text = Objects.requireNonNull(text);
            if (text.length() > 65536) throw new IllegalArgumentException("Configuration exceeds size limit");
        }
        Object parse() {
            Object result = value(0); whitespace();
            if (position != text.length()) throw error();
            return result;
        }
        private Object value(int depth) {
            if (depth > 8) throw error();
            whitespace();
            if (peek('{')) return objectValue(depth + 1);
            if (peek('"')) return quoted();
            if (text.startsWith("null", position)) { position += 4; return null; }
            if (text.startsWith("true", position)) { position += 4; return Boolean.TRUE; }
            if (text.startsWith("false", position)) { position += 5; return Boolean.FALSE; }
            int begin = position;
            take('-');
            if (!take('0')) { if (!digit('1', '9')) throw error(); while (digit('0', '9')) { /* consume digits */ } }
            if (take('.')) { if (!digit('0', '9')) throw error(); while (digit('0', '9')) { /* consume digits */ } }
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                if (!digit('0', '9')) throw error(); while (digit('0', '9')) { /* consume digits */ }
            }
            try { return new BigDecimal(text.substring(begin, position)); }
            catch (NumberFormatException invalid) { throw error(); }
        }
        private Map<String, Object> objectValue(int depth) {
            position++; whitespace(); Map<String, Object> map = new LinkedHashMap<>();
            if (take('}')) return map;
            do {
                whitespace(); String key = quoted(); whitespace();
                if (!take(':') || map.containsKey(key)) throw error();
                map.put(key, value(depth)); whitespace();
                if (take('}')) return map;
            } while (take(','));
            throw error();
        }
        private String quoted() {
            if (!take('"')) throw error(); StringBuilder result = new StringBuilder();
            while (position < text.length()) {
                char c = text.charAt(position++);
                if (c == '"') return result.toString();
                if (c < 32) throw error();
                if (c != '\\') { result.append(c); continue; }
                if (position == text.length()) throw error();
                char escape = text.charAt(position++);
                switch (escape) {
                    case '"', '\\', '/' -> result.append(escape);
                    case 'b' -> result.append('\b'); case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n'); case 'r' -> result.append('\r'); case 't' -> result.append('\t');
                    case 'u' -> {
                        if (position + 4 > text.length()) throw error();
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = text.charAt(position++); int digit = Character.digit(hex, 16);
                            if (hex > 127 || digit < 0) throw error(); code = code * 16 + digit;
                        }
                        result.append((char) code);
                    }
                    default -> throw error();
                }
            }
            throw error();
        }
        private void whitespace() { while (position < text.length() && " \t\n\r".indexOf(text.charAt(position)) >= 0) position++; }
        private boolean peek(char c) { return position < text.length() && text.charAt(position) == c; }
        private boolean take(char c) { if (!peek(c)) return false; position++; return true; }
        private boolean digit(char first, char last) {
            if (position == text.length() || text.charAt(position) < first || text.charAt(position) > last) return false;
            position++; return true;
        }
        private IllegalArgumentException error() { return new IllegalArgumentException("Invalid configuration JSON at offset " + position); }
    }
}
