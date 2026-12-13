# Hospital Scheduler: Core API Contracts

**Technical specification**  
**Module:** `scheduler-core`  
**Language:** Java 17  
**Packages:** `com.hospitalscheduler.model`, `com.hospitalscheduler.optimization`  
**Scope:** Shared domain model and optimization API

## 1. Purpose and scope

This document specifies the common data types and interfaces used by the Hospital Scheduler's scheduling and optimization components. It defines a common integration boundary between the hospital domain model, fitness evaluation, optimization algorithms, persistence, and presentation layers.

All algorithms work on the same problem representation, produce the same schedule representation, and expose results through the same optimization contract. This makes integration consistent and algorithm comparisons meaningful, without coupling the core to JavaFX or PostgreSQL.

This specification describes the implemented core API and its technical contracts. Interfaces for external components describe integration requirements rather than completed application features.

## 2. Architectural boundaries

| Component | Responsibility | Dependency rule |
| --- | --- | --- |
| Domain model | Represent hospital resources, requests, and scheduled appointments | Independent of database and UI |
| Optimization contracts | Define inputs, outputs, fitness, and progress callbacks | Depend on core domain types |
| Algorithm implementations | Construct or improve schedules | Implement the shared `Optimizer` interface |
| Fitness implementation | Assess constraint violations and soft costs | Implement the shared `FitnessEvaluator` interface |
| Persistence adapter | Load and save hospital data and schedules | Translate stored data into core types |
| JavaFX application | Configure runs and display progress and results | Consume core contracts; keep UI concerns outside core |

The core module defines contracts. It does not prescribe a specific optimization algorithm, database schema, or user-interface implementation.

## 3. Domain model

The package `com.hospitalscheduler.model` defines the following types.

| Type | Role |
| --- | --- |
| `Patient` | Patient identity |
| `Doctor` | Doctor identity, specialty, working hours, and unavailable periods; exposes `isAvailable(TimeSlot)` |
| `Room` | Consultation room identity and available equipment |
| `TimeSlot` | Time interval with a start and end |
| `AppointmentRequest` | Requested consultation: patient, specialty, duration, urgency, availability, and equipment needs |
| `Appointment` | Assignment of a request to a doctor, room, and time slot |
| `Schedule` | Collection of scheduled appointments |

`Doctor.isAvailable(TimeSlot)` returns true when the slot lies entirely inside one of the doctor's working-hour intervals and does not overlap any unavailable interval. It throws `IllegalArgumentException` for a null slot. It covers only the doctor's own availability, not specialty, room, or patient constraints.

### 3.1 Appointment and schedule construction

```java
Appointment appointment = new Appointment(request, doctor, room, timeSlot);
Schedule schedule = new Schedule(List.of(appointment));
Schedule emptySchedule = new Schedule(List.of());
```

`Schedule` requires a `List<Appointment>` argument; it has **no zero-argument constructor**. The current implementation rejects duplicate appointment-request IDs within a schedule by throwing `IllegalArgumentException`. A schedule may be incomplete or violate hospital constraints; constructing a `Schedule` does not establish feasibility.

### 3.2 Time interval semantics

`TimeSlot` uses `LocalDateTime` endpoints and half-open interval semantics, **`[start, end)`**. Two intervals that meet at a common endpoint do not overlap. The constructor requires non-null endpoints with `start` strictly before `end`, and throws `IllegalArgumentException` otherwise. `overlaps` checks intersection, while `contains` checks interval containment.

### 3.3 Domain invariants

Validation in the domain model is partial. In the current implementation:

- `Appointment` requires all four constructor arguments to be non-null.
- `TimeSlot` enforces non-null endpoints and `start < end`.
- `Schedule` rejects duplicate request IDs.
- `Patient`, `Room`, `Doctor`, and `AppointmentRequest` do not validate their fields. For example, a null patient or specialty, a zero or negative duration, or any urgency value is accepted. Passing a null list or set to these constructors fails with a `NullPointerException` from the defensive copy, not from an explicit check.

Structural validation of an optimization problem is performed separately by `OptimizationProblemValidator`. Scheduling feasibility requires additional checks, which belong to the fitness evaluator. In particular, an appointment may need verification against doctor specialty and availability, patient availability, room equipment, and simultaneous resource assignments. These concerns must not be conflated with schedule completeness.

## 4. Optimization problem

The optimization package provides a common problem container:

```java
OptimizationProblem problem = new OptimizationProblem(
    doctors,
    rooms,
    requests
);

List<Doctor> doctors = problem.getDoctors();
List<Room> rooms = problem.getRooms();
List<AppointmentRequest> requests = problem.getRequests();
```

`OptimizationProblem` makes defensive copies of the supplied lists. A null list or a null element throws a `NullPointerException`. Algorithms should treat the input problem as read-only and must not mutate shared problem data as a side effect of optimization.

### 4.1 Weekly assignment helpers

The caller supplies the week's Monday explicitly as a `LocalDate`:

```java
Map<Long, List<Appointment>> domains = AssignmentDomains.build(problem, monday);
ExhaustiveSolver.solve(problem, evaluator, monday);
```

`AssignmentDomains` belongs to `scheduler-optimizers`, in `optimization.branchandbound`; the independent tiny-instance
oracle `ExhaustiveSolver` belongs to `scheduler-test-support`. Both reject null
week starts and non-Monday dates. Availability windows are clipped to
`[monday.atStartOfDay(), monday.plusWeeks(1).atStartOfDay())`; each appointment
must fit completely inside that week. An appointment may end exactly at the
following Monday's midnight. The 15-minute grid checks still apply.

The domain map contains every problem request ID, in problem request order.
Each value lists that request's compatible doctor/room/time assignments; an
empty list means it has no valid assignment in the selected week. Duplicate IDs
are rejected by the shared problem validator rather than overwriting a domain.

## 5. Fitness evaluation contract

### 5.1 Evaluator interface

```java
public interface FitnessEvaluator {
    FitnessBreakdown evaluate(
        OptimizationProblem problem,
        Schedule schedule
    );
}
```

A production fitness implementation evaluates the same scheduling constraints for every algorithm. Algorithm implementations should use the shared evaluator rather than introducing algorithm-specific scoring rules for comparable experiments.

### 5.2 Fitness representation and ordering

```java
FitnessBreakdown score = new FitnessBreakdown(hardViolations, softCost);

int violations = score.hardViolations();
double cost = score.softCost();
boolean improved = score.isBetterThan(previousScore);
```

`FitnessBreakdown` contains:

- `hardViolations`: nonnegative number of hard-constraint violations.
- `softCost`: finite, nonnegative soft-constraint cost.
- `violationDetails`: immutable `List<FitnessBreakdown.ViolationDetail>`; each detail contains `String constraintId`, positive `int count`, and an immutable `Set<Long> requestIds` identifying affected requests. Constraint IDs must be non-null and nonblank; collections and their elements must be non-null.

Invalid numeric values, blank constraint IDs and inconsistent diagnostic totals throw `IllegalArgumentException`. Null diagnostic fields/elements throw `NullPointerException`. `isBetterThan` throws `IllegalArgumentException` when given null.

**Comparison is lexicographic and minimized:**

1. A candidate with fewer hard violations is always preferred.
2. If hard violations are equal, the candidate with the lower soft cost is preferred.
   Consequently, a reduction in soft cost never compensates for an increase in hard violations. Implementations must use this common ordering when reporting or selecting their best candidate.

The canonical constructor is `FitnessBreakdown(int hardViolations, double softCost, List<ViolationDetail> violationDetails)`. The two-argument constructor remains available and supplies an empty list. Empty details mean diagnostics were not supplied; nonempty details must account for the entire hard total. Counts are summed using `long` to avoid integer overflow. Diagnostics do not participate in `isBetterThan`; record equality includes them.

Constraint identifiers, counting conventions, and grouping of affected request IDs are defined by the evaluator, not by `FitnessBreakdown`. The current representation exposes the aggregate soft cost; it does not define individual raw or weighted soft-cost terms or scalar-energy encoding.

### 5.3 Completeness is a separate concern

```java
boolean complete = ScheduleCompletenessValidator.isComplete(problem, schedule);
```

`ScheduleCompletenessValidator` is a utility class with a static `isComplete` method. It returns true when the schedule contains every request in the problem exactly once and nothing else. Requests are matched by ID only, and the method does not null-check its arguments. If the problem itself contains duplicate request IDs, the method can never return true, because a `Schedule` cannot hold duplicates.

This structural property does **not** imply that doctor, patient, room, specialty, or equipment constraints are satisfied. Fitness evaluation and completeness validation serve different purposes.

## 6. Optimization execution contract

### 6.1 Common algorithm interface

```java
public interface Optimizer {
    String getName();

    OptimizationResult optimize(
        OptimizationRequest request,
        ProgressListener listener
    );
}
```

Each optimization algorithm implements `Optimizer`, accepts the common request, reports progress through the listener, and returns an `OptimizationResult`. The listener is expected to be non-null; the interface does not define behavior for a null listener, and the test `FakeOptimizer` rejects one with a `NullPointerException`. Callers that do not care about progress should pass a no-op listener.

### 6.2 Input types

```java
public record OptimizationParameters(long seed, int maxIterations) { }

public record OptimizationRequest(
    OptimizationProblem problem,
    OptimizationParameters parameters,
    FitnessEvaluator fitnessEvaluator,
    Schedule initialSchedule,
    Set<Long> lockedRequestIds,
    StoppingPolicy stoppingPolicy,
    RunControl runControl
) { }
```

The seed supports reproducible stochastic runs when an algorithm uses randomness. `maxIterations` must be nonnegative and must equal `stoppingPolicy.maxIterations()`. Every component is required and non-null. Locks are defensively copied, reject null elements, and must name requests in the problem and initial schedule.

The constructor delegates structural validation to `OptimizationProblemValidator.validate(problem)` and schedule coverage validation to `ScheduleCompletenessValidator.isComplete(problem, initialSchedule)`. The initial schedule must contain exactly all problem request IDs, with no extras. Completeness does not establish feasibility; initial hard violations are allowed. The caller must supply a complete starting schedule, either from existing assignments or from a separate construction mechanism.

The evaluator configuration must remain fixed throughout execution. Each execution must receive a fresh, dedicated `RunControl`, constructed at run start before method-specific initialization; its timer starts at construction. The API does not detect control reuse or freeze mutable evaluator internals. The listener remains an argument to `Optimizer.optimize`.

Callers supply all seven components explicitly.

`StoppingPolicy` retains its time/iteration/stagnation checks, including precedence: time, iterations, then stagnation. Its `StopReason` enum also represents natural termination and cancellation: `COMPLETED`, `LOCAL_OPTIMUM`, `EXHAUSTIVE_SEARCH`, `CANCELLED`, and `INTERRUPTED`. Only the original three limit reasons are returned by `stopReason(...)`; optimizers supply the others. `EXHAUSTIVE_SEARCH` means a correctly completed certifying exact search, including branch-and-bound that safely prunes branches rather than enumerating every assignment.

### 6.3 Progress notification

```java
public record OptimizationProgress(
    int iteration,
    FitnessBreakdown bestFitness,
    Optional<RunDetails> runDetails
) { }

@FunctionalInterface
public interface ProgressListener {
    void onProgress(OptimizationProgress progress);
}
```

The iteration number must be nonnegative and the reported fitness must be non-null. Progress is communicated through a callback, so the presentation layer can observe an algorithm without introducing JavaFX dependencies into the core. Any required UI-thread dispatching is the responsibility of the UI integration layer.

The two-argument progress constructor remains available and leaves `runDetails` empty. Events from `OptimizationRunTracker` include a stable run ID, evaluation count, active elapsed time from `RunControl`, and an immutable best-schedule snapshot. The `hardViolations()` accessor returns the total from `bestFitness`.

The tracker emits synchronously on the optimizer thread at iteration zero and after each completed iteration. The initial scoring call counts as one evaluation, including when the run has zero budget. Each later scoring call adds one evaluation, and only a completed iteration advances the iteration count. A stop during a partially evaluated iteration adds a final event at the same completed-iteration count with the latest evaluation count and best schedule. Active elapsed time excludes paused checkpoint waits.

### 6.4 Result type

```java
public record OptimizationResult(
    Schedule bestSchedule,
    FitnessBreakdown bestFitness,
    List<FitnessBreakdown> history,
    OptimizationStatus status,
    StoppingPolicy.StopReason stopReason,
    int completedIterations,
    long evaluationCount,
    Duration activeElapsed,
    Duration wallElapsed
) { }
```

All reference fields are required. History is defensively copied, including rejection of null elements. Counts and durations must be nonnegative, with active time no greater than wall time.

Solution status and termination reason are independent:

| `OptimizationStatus` | Required best fitness | Meaning |
| --- | --- | --- |
| `FEASIBLE` | Zero hard violations | A feasible retained best; no global optimality claim |
| `NO_FEASIBLE_SOLUTION_FOUND` | Positive hard violations | No feasible solution found; no infeasibility proof |
| `OPTIMAL` | Zero hard violations | Completed certifying exact search proved optimality |
| `INFEASIBLE` | Positive hard violations | Completed certifying exact search proved no feasible solution exists |

The last two statuses require `EXHAUSTIVE_SEARCH`. For example, `FEASIBLE` with `TIME_LIMIT` is valid; `OPTIMAL` with `TIME_LIMIT` is rejected. Proof is an assertion made by a correctly implemented exact algorithm: the result constructor checks status/fitness/reason consistency but cannot verify the search proof. Heuristics must never emit proof statuses. An infeasibility result retains the global best candidate without claiming that its hard violations were minimized.

Tracker results contain one best-fitness history entry per emitted event. The history starts with the initial fitness; its recorded best value improves only on strict improvement under `FitnessBreakdown.isBetterThan`, and repeated values are allowed. Equal scores retain the earlier schedule. At zero budget, the supplied initial schedule is returned after its baseline evaluation.

`OptimizationRunTracker.bestFitness()` exposes the retained score for status selection. `finish(OptimizationStatus, StoppingPolicy.StopReason)` publishes any pending partial-iteration progress and builds the result using the retained global best, completed-iteration count, evaluation count, and control times. Active time is read before wall time, so a progressing clock preserves their ordering. Times are elapsed since control construction, sampled at finish after final synchronous progress delivery; paused checkpoint waits count only toward wall time.

### 6.5 Integration example

```java
OptimizationRequest request = new OptimizationRequest(
    problem,
    new OptimizationParameters(42L, 1000),
    evaluator,          // Shared evaluator with fixed configuration
    initialSchedule,    // Complete, possibly with hard violations
    Set.of(),           // Locked request IDs
    new StoppingPolicy(1000, Optional.empty(), OptionalInt.empty()),
    new RunControl()    // Fresh control for this execution
);

OptimizationResult result = optimizer.optimize(
    request,
    progress -> System.out.println(
        "Iteration " + progress.iteration()
            + ": " + progress.bestFitness()
    )
);

Schedule bestSchedule = result.bestSchedule();
FitnessBreakdown bestFitness = result.bestFitness();
```

In this example, `optimizer` is a concrete implementation of `Optimizer` and `evaluator` is a `FitnessEvaluator` instance.

### 6.6 Canonical schedule serialization

`CanonicalScheduleSerializer.serialize(schedule)` writes one assignment per line, sorted numerically by request ID. Fields are `requestId,doctorId,roomId,start,end`. Dates use `ISO_LOCAL_DATE_TIME`, without an added time zone. Lines are joined with LF, with no header or trailing newline. An empty schedule yields an empty string. Execution metadata is excluded. Compare the strings or hash their UTF-8 bytes when verifying fixed-quota reproducibility.

### 6.7 Lifecycle control and schedule moves

`RunControl` coordinates cooperative pause, resume and cancellation. The worker calls `checkpoint()` to check cancellation and wait if a pause has been requested. A checkpoint returns `false` on cancellation and `true` when execution may continue. Interrupted waits propagate `InterruptedException`. Timing uses a monotonic clock, which can be injected for deterministic tests. Wall time includes paused waits; active time excludes them.

`MoveDescriptor` defines four immutable schedule operations:

| Move | Effect |
| --- | --- |
| `MoveAppointment` | Change the start time while preserving the doctor, room and request duration |
| `SwapAppointments` | Exchange two appointment start times while preserving their resources and durations |
| `ChangeDoctor` | Change the assigned doctor |
| `ChangeRoom` | Change the assigned room |

`applyTo(schedule, problem, lockedRequestIds)` returns a new schedule without modifying the original. Moves that affect locked request IDs are rejected, including swaps involving either locked request. Moves do not guarantee feasibility; the fitness evaluator assesses the resulting schedule.

All candidates must preserve completeness and the original doctor, room, start and end of each locked assignment. The test optimizer validates these properties before scoring candidates. The tracker does not validate candidates; implementations must enforce the contract when constructing schedules, applying moves or repairing candidates.

### 6.8 Branch-and-bound optimizer

`scheduler-optimizers` supplies `optimization.branchandbound.BranchAndBoundOptimizer`. The selected week's
Monday is explicit, and the optimizer implements the shared `Optimizer` interface:

```java
BranchAndBoundOptimizer optimizer = new BranchAndBoundOptimizer(monday);
OptimizationResult result = optimizer.optimize(request, listener);

// Reuse a fitness already computed for this exact initial schedule/problem/configuration.
OptimizationResult cachedResult = optimizer.optimize(request, initialFitness, listener);
```

The cached overload trusts the caller's fitness and does not evaluate the initial
schedule again. Its evaluation counter includes that supplied baseline evaluation.
Each run keeps its own state, preserving the input schedule and problem.

The search visits requests in problem order and domain options in their generated
order. It skips options overlapping an assigned appointment for the same doctor,
room or patient. For each locked request, the only permitted assignment is its
initial doctor, room, start and end. Unlocked requests can use any valid option
compatible with those reservations. A completed search reports infeasibility
if a lock has no valid slot at its fixed time or two locks conflict. A feasible
starting schedule must belong to the selected week's grid and valid domains.

For `DefaultFitnessEvaluator`, a branch's lower bound is
`waitWeight * waitingCostOfAssignedAppointments`. The evaluator exposes this as
`waitingCostLowerBound(partialSchedule)`, reusing its waiting formula. Remaining
waiting, idle gaps and workload imbalance are bounded by zero. A branch is pruned
when this bound is at least the current feasible incumbent's soft cost. Other
evaluator implementations use a conservative zero bound because their objective
is not known. Full fitness evaluation is performed only for complete search leaves.

One iteration is one visited search node, including the root and bound-pruned
nodes. Time, iteration and stagnation limits, cancellation, pause/resume and thread
interruption use the shared controls. The search checks controls before domain
preparation, while preparing request domains for search, and within recursion and
option loops. Domain generation itself completes before the next control check.

Completed search returns `OPTIMAL` if a feasible schedule exists, or `INFEASIBLE`
otherwise. An interrupted or limited search reports `FEASIBLE` or
`NO_FEASIBLE_SOLUTION_FOUND`, without a proof claim. As required by the shared
contract, the complete initial schedule remains the fallback when no feasible
solution is found; its nonzero hard score must not be presented as a valid booking.

### 6.9 Tabu search

`optimization.tabu.TabuSearchOptimizer` uses the shared neighborhood, moves,
fitness ordering and run tracker. For example:

```java
var config = new TabuSearchConfig(15, true, true, 20);
var optimizer = new TabuSearchOptimizer(monday, config);
OptimizationResult result = optimizer.optimize(request, listener);
```

Each iteration scans the current timetable's neighbors and takes the best
admissible move, including a worsening move. Ties retain neighborhood order.
The inverse of an accepted move is forbidden for the next `tenure` scans.
Aspiration allows a forbidden move only if it strictly improves the global
best. With diversification enabled, after `diversificationAfter` scans without
a new best or diversification, memory is cleared and a seeded uniform draw
selects an admissible neighbor. Every evaluated improvement is retained in the
global best even when diversification selects another current timetable.

A scan containing only forbidden moves advances the iteration count so the
memory can expire. An empty neighborhood completes the run. Time, iteration,
stagnation, pause, cancel and interruption checks also run inside scans.
Locks remain unchanged through the shared neighborhood and move application.
Results use `FEASIBLE` or `NO_FEASIBLE_SOLUTION_FOUND`.

`TabuSearchOptimizer.registration()` supplies a tested registration for
`tabu.v1` for the catalog owner to integrate. It accepts the engine object
`{"tenure":15,"aspiration":true,"diversification":true,"diversificationAfter":20}`;
`{}` uses these defaults. Unknown/duplicate keys, wrong types and nonpositive
integer settings are rejected. The existing UI's common settings envelope
must be handled by the application adapter.

## 7. Cross-component integration requirements

1. **Single model:** All components exchange the shared domain types rather than maintaining incompatible copies of schedules or requests.
2. **Single algorithm API:** Every optimization implementation conforms to `Optimizer`.
3. **Consistent evaluation:** Comparable algorithm runs use the same fitness implementation, constraint definitions, and comparison rule.
4. **Dependency direction:** The core remains independent of JavaFX and PostgreSQL; adapters translate data at integration boundaries.
5. **Reproducibility:** Stochastic algorithms should honor the supplied seed where applicable; experimental comparisons must record the relevant parameters.
6. **Correct claims:** A heuristic result must not be described as proven globally optimal, or as proof of infeasibility, without an appropriate exact-method justification.

## 8. Verification

The core includes JUnit tests for domain behavior, request validation, result invariants, schedule completeness, fitness diagnostics/ordering, lifecycle control, and canonical serialization. The `scheduler-test-support` artifact publishes `AbstractOptimizerContractTest`; concrete subclasses execute its tests through JUnit. Its baseline contract tests and test-only `FakeOptimizer(List<List<Schedule>> batches)` reside in test-support's test sources. The fake obtains evaluator, policy, control and locks from the request and uses predetermined candidates to exercise integration. It never certifies optimality or infeasibility. The fake detects thread interruption at stopping checkpoints, including interruption during paused waits, and preserves the interrupt flag when returning `INTERRUPTED`. Cooperative cancellation reports `CANCELLED`. Interruption is cooperative: an evaluation already running must return before the next checkpoint can detect it.

From the repository root on Windows:

```powershell
.\mvnw.cmd -o -pl scheduler-core -am test
.\mvnw.cmd -o -B -ntp -pl scheduler-optimizers,scheduler-test-support -am test
.\mvnw.cmd -o test
```

Run using Java 17. The `-o` flag enables offline Maven execution and requires dependencies to be available in the local cache. A successful build verifies the compiled modules and their current tests. It does not establish correctness of unimplemented algorithms or end-to-end hospital scheduling.

PostgreSQL migrations, database setup and the four-PC verification checklist are
documented in the [persistence module](../scheduler-persistence/README.md).

## 9. Persistence integration

The `com.hospitalscheduler.repository` contracts expose the shared optimizer
objects. `HospitalRepository.loadProblem(hospitalCode, monday)` returns an
`OptimizationProblem`. `ScheduleRepository.saveResult(metadata, result, locks)`
accepts an `OptimizationResult`; `loadResult(code, problem)` restores it, and
`loadSchedule(code, problem)` returns the shared `Schedule`. The supplied problem
provides the existing request/doctor/room objects used to hydrate appointments.

The persistence adapter converts database instants through the hospital zone,
combines doctor absences/breaks, maps specialty/equipment codes to strings, and
maps urgency with a documented configurable integer convention. Unsupported
requirements are rejected explicitly. The existing domain constructors and
optimizer interfaces remain the integration authority.

`HospitalWeek` is the richer editing data contract. `ScheduleSnapshot` represents
storage metadata and assignment IDs; its score/history use `FitnessBreakdown`.
Optimizer code continues to consume `OptimizationProblem`, `Schedule` and
`OptimizationResult`. The consolidated V002 defines both score components, every
history entry, optimizer status, execution metadata and diagnostics directly. Legacy scalar scores remain available without automatic
conversion into unknown hard/soft values.

See [repository usage and mapping rules](../scheduler-persistence/docs/database-setup.md#shared-core-integration).

`HospitalRepository` exposes explicit deletion methods for editable hospital
entities. Scoped resources require hospital code plus entity code; shared patients
and catalogs use global codes. Missing records return false; external references
raise `HospitalEntityInUseException`. Each deletion includes its owned details in
one transaction while preserving saved schedule history.

## 10. Deterministic Greedy construction

`com.hospitalscheduler.optimization.greedy` in `scheduler-optimizers` provides:

```java
new GreedyScheduleConstructor(LocalDate weekStart);
Schedule construct(OptimizationProblem problem, FitnessEvaluator evaluator);
Schedule construct(OptimizationProblem problem, FitnessEvaluator evaluator,
                   List<Appointment> lockedAppointments);
new GreedyOptimizer(GreedyScheduleConstructor constructor);
```

The week starts on the supplied Monday at local midnight and ends at the next Monday, exclusively. All interval boundaries must have zero seconds/nanoseconds and align to 15 minutes. Durations must be positive multiples of 15 minutes and no longer than the week. Malformed values are rejected without rounding. Availability, working and unavailability intervals may extend outside this week: their original boundaries are validated and retained, while candidate appointments are restricted to the week. No input interval is silently rewritten. Empty patient availability is an infeasible domain, not unrestricted availability.

Seeds must be structurally complete, preserve the problem's operational request/resource data, and have exact requested durations within the selected week. Equivalent separately instantiated references are accepted; inconsistent same-ID references are rejected. Locks passed to standalone construction may cover only a subset of requests; duplicate or unknown lock IDs are rejected. Valid locked appointment objects are preserved exactly, including medical conflicts between locks.

Requests are processed by descending urgency, then ascending request ID. Search order is ascending start time, doctor ID, then room ID. A candidate must fit entirely within one patient window and one doctor working interval, avoid all doctor unavailability, satisfy specialty/equipment requirements, and avoid doctor, room and patient collisions with locks and already constructed assignments. Intervals are half-open; adjacency is permitted. Unprocessed seed assignments maintain completeness but do not reserve resources during construction.

If no feasible placement exists, fallback evaluates at most three distinct complete schedules for that request, in this order:

1. Its existing structurally valid seed assignment.
2. The first candidate satisfying all individual medical constraints while ignoring collisions. If none exists, choose the lowest-ID matching-specialty doctor and equipment-compatible room (or lowest IDs if unavailable), at the earliest patient-window start that accommodates the duration inside the week, otherwise week start.
3. Those preferred resources at week start.

Fallback uses the supplied evaluator and strict lexicographic comparison; ties preserve the earlier choice. Every candidate preserves all other assignments and locks. This is a bounded heuristic, not a search for the optimal infeasible assignment. Without a supplied seed, standalone construction first creates a complete scaffold using the preferred-resource rule and provided locks. Scaffolding itself invokes no evaluator. The constructor returns its final construction, even when an earlier candidate scored better. `GreedyOptimizer` independently retains the best of the supplied initial schedule and every scored complete candidate through `OptimizationRunTracker`.

One iteration finalizes one unlocked request. There is one construction pass; locked requests consume no iterations, and excess quota does not repeat the pass. Every evaluator invocation is counted once, including the optimizer's baseline evaluation. There is one construction evaluation for a feasible placement and at most three for fallback. Thus a full optimizer pass makes at most `1 + 3U` evaluations for `U` unlocked requests. The standalone constructor makes at most `3U` calls. It needs no `OptimizationRequest`, so it can supply the mandatory complete initial schedule to any optimizer. Shared seed preparation may precede creation of a fresh `RunControl` only when the same timing convention applies to every compared method.

Before construction, between placements, within candidate/collision scans and around evaluator calls, the optimizer checks limits, interruption and cooperative run control. Existing limit precedence is time, iteration, stagnation; limits are checked before interruption/cancellation. Interruption is checked before and after a paused checkpoint, and its flag is preserved. An evaluation already running and finite input-validation/sorting work cannot be preempted. Zero quota still scores and publishes the initial schedule. Mid-placement stops retain a complete global best and publish evaluated partial-iteration progress without advancing the iteration count. Status is derived from the retained best and is only `FEASIBLE` or `NO_FEASIBLE_SOLUTION_FOUND`; natural exhaustion reports `COMPLETED`, never proof of optimality or infeasibility.

For `N` requests, `D` doctors, `R` rooms and `T <= 672` grid starts, candidate search performs at most `O(N*T*D*R*(N+W))` work, where `W` bounds interval checks. Full scoring is performed only `O(N)` times, not for every resource-time combination; the shared evaluator's own cost is additional. Schedules and placement state require `O(N + D + R)` working storage, excluding progress history and input data. Cancellation latency includes one evaluator call and finite work between checkpoints.

The implementation uses the existing local civil-time model. It adds no time zone, room-type or room-availability attributes and makes no DST-aware elapsed-duration guarantee. Shared horizon/grid validation and time-zone conversion remain integration requirements. The existing evaluator's overlapping-unavailability soft-cost behavior and scalar-energy bound require separate review; Greedy does not change either formula or use scalar energy. Its fitness configuration must remain fixed during execution. Persistence-backed service orchestration, UI threading and native packaging are separate integrations.

Test-support depends on core. Optimizers depends on test-support only in test scope; JUnit is not an optimizer production dependency. The baseline fake contract and inherited Greedy contract are executed as concrete JUnit test classes, without a core-to-test-support dependency or duplicated contract.

## 11. Shared optimization extension contracts

These additive APIs retain `Optimizer`, `OptimizationRequest`, `OptimizationParameters`,
`OptimizationResult`, `FitnessEvaluator` and the four existing `MoveDescriptor` records.
They do not implement additional algorithms, repository corrections or UI execution.

### 11.1 Structural initialization

`GreedyScheduleConstructor`, constructed with the selected Monday, also exposes:

```java
public Schedule createSeed(OptimizationProblem problem, List<Appointment> lockedAppointments);
```

This extracts the same deterministic scaffold used by `construct`. It preserves
locked objects, validates references, exact durations and the weekly grid, and
creates exactly one appointment per request without calling any evaluator. Empty
problems are accepted. Medical conflicts can remain; a scaffold is not a feasibility
claim. Both existing `construct` overloads preserve their behavior.

Shared initialization can precede creation of `RunControl` only under an explicit
common comparison policy, with its duration reported separately. Engine-specific
initialization, random population construction, calibration, repair and local
improvement consume the engine's active budget. The baseline is scored and counted
once by the optimizer, including at zero iteration budget. Creating a structural
seed must not invoke a hidden, separately budgeted optimizer.

### 11.2 Neighborhood

`com.hospitalscheduler.optimization.Neighborhood` is a core utility:

```java
public Neighborhood(LocalDate monday);
public Iterator<MoveDescriptor> enumerate(OptimizationProblem problem, Schedule schedule,
        Set<Long> lockedRequestIds, BooleanSupplier checkpoint);
public Optional<MoveDescriptor> sample(OptimizationProblem problem, Schedule schedule,
        Set<Long> lockedRequestIds, RandomGenerator random, int maxAttempts,
        BooleanSupplier checkpoint);
```

Inputs must be structurally complete, use known resource IDs and exact request
durations, and fit the week's 15-minute grid. Unknown locks are errors. Inputs are
not modified. Enumeration snapshots and sorts requests/resources by ID, then lazily
visits, for each unlocked request: start moves in ascending time, swaps with larger
unlocked IDs, doctor changes, room changes. It omits no-ops and swaps whose preserved
durations cross the week boundary. Apply yielded moves with the existing
`move.applyTo(schedule, problem, locks)`; no second move representation is used.
Medical constraints are deliberately left to the common evaluator, so infeasible
candidates remain searchable. `AssignmentDomains` remains the exact-search helper;
this neighborhood does not construct a doctor-room-time cross product.

The callback is checked during traversal. Cancellation makes that iterator terminal.
Repeated `hasNext()` does not consume another move; one prefetched move may remain
available, so consumers must also checkpoint before evaluation. Do not interpret
cancellation as neighborhood exhaustion or proof of a local optimum. Validation and
sorting are finite initialization work, rather than preemptible operations.

Sampling chooses an unlocked request and one of four move types, then a time,
partner or resource. Each attempt is bounded and checkpointed. Invalid/no-op proposals
consume an attempt. The distribution is not uniform over the full neighborhood;
determinism requires the same inputs, independent seeded RNG and attempt quota.
An empty result means no candidate was obtained within the attempts or cancellation,
not proof that none exists. Negative attempts are rejected; zero attempts returns empty.

### 11.3 Local improvement and shared evaluation accounting

The following types are in `scheduler-optimizers`, with no app dependency:

```java
// com.hospitalscheduler.optimization.common
public record EvaluatedSchedule(Schedule schedule, FitnessBreakdown fitness) {}

// com.hospitalscheduler.optimization.genetic
@FunctionalInterface
public interface LocalImprover {
    EvaluatedSchedule improve(EvaluatedSchedule initial, LocalSearchContext context);
}
public interface LocalSearchContext {
    OptimizationProblem problem();
    Set<Long> lockedRequestIds();
    Neighborhood neighborhood();
    RandomGenerator random();
    boolean checkpoint();
    Optional<EvaluatedSchedule> evaluate(Schedule candidate);
    long evaluationCount();
    Optional<StoppingPolicy.StopReason> stopReason();
    static LocalSearchContext bounded(OptimizationRequest request, Neighborhood neighborhood,
            RandomGenerator random, OptimizationRunTracker tracker, long maxEvaluations);
}
```

`bounded` returns a worker-confined adapter. The parent must supply its own request,
RNG and tracker, after that tracker has recorded the baseline. The local quota counts
successfully scored local candidates only, not the baseline. Every such evaluation
is recorded once in that same global tracker. Completeness, canonical scheduling entity data, weekly structure and
all locked assignment fields are validated before scoring. The shared
`ScheduleReferenceValidator` contains the operational-data checks extracted from
Greedy: request/patient identity, specialty, duration, urgency, availability and
equipment, plus doctor specialty/availability and room equipment. Display labels
do not affect scheduling identity. Equivalent separately instantiated entities are
accepted; altered same-ID scheduling data is rejected before tracker updates. No direct evaluator,
iteration-completion or tracker-finish operation is exposed to the improver.

Checkpoints enforce the parent's time/iteration/stagnation limits, interruption
and cooperative pause/cancel controls. Reached policy limits precede interruption;
the interruption flag is preserved. A zero/exhausted local quota returns false or
empty without claiming a global stopping reason. `stopReason` reports an observed
global stop only. An empty evaluation result means no score was computed.

An evaluator call cannot be preempted. Its successfully returned score is retained
even if the call crossed a deadline or triggered cancellation; the next checkpoint
observes the stop. Exceptions propagate and fail the run; they must not be converted
into a fabricated successful result or silently retried. Completing local search
does not complete a parent generation. Parent completion/finish publishes the
retained best, including a partially evaluated generation.

GA selects which already-scored children receive improvement and provides
one capped context per selected child. The improver returns the initial child or a
candidate evaluated through that context, never a worse child or unrelated cached
fitness. The parent must verify the returned pair before accepting it. HC and memetic
implementations reuse this seam without starting another optimizer, tracker, clock
or RNG. Standalone HC uses the same neighborhood and its own normal run context.

### 11.4 Typed registration and configuration

`com.hospitalscheduler.optimization.OptimizerRegistry` lives in optimizers so UI,
services and experiments can share it:

```java
public record Registration<C>(ScheduleSnapshot.Algorithm algorithm,
        Function<String, C> parseConfig, BiFunction<LocalDate, C, Optimizer> factory) {}
public OptimizerRegistry(Collection<Registration<?>> registrations);
public List<ScheduleSnapshot.Algorithm> algorithms();
public ScheduleSnapshot.Algorithm algorithm(String algorithmId);
public Optimizer create(String algorithmId, LocalDate monday, String engineConfigJson);
public static OptimizerRegistry implemented();
```

`Registration` is nested in the registry. The immutable catalog rejects duplicate
and unknown IDs and returns metadata in ID order. Parsers produce validated typed
configs before factories are invoked. Factories must return a fresh engine for
each run and retain no run-specific mutable state. Config parsers must reject unknown
keys, invalid ranges and unsupported variants rather than silently ignoring options.

`implemented()` registers `greedy.v1`, `bb.v1`, `ga.v1`, `hc.v1`, `tabu.v1` and `sa.v1`. Greedy and B&B use typed
`NoConfig` and accept only an empty JSON object (with JSON whitespace inside). GA uses
`GeneticConfig` (section 13). Reserved ID `memetic.v1`
remains outside the default catalog. Tabu Search uses its existing composable
`TabuSearchOptimizer.registration()`; its implementation and settings are unchanged.
There is no placeholder engine and no dependency on JavaFX, app classes or JDBC.

The registry receives only the `engine` object, not common settings. UI and experiment
adapters use the same versioned persistence envelope, for example:

```json
{
  "schemaVersion": 1,
  "algorithmId": "greedy.v1",
  "seed": 42,
  "maxIterations": 100,
  "maxActiveTimeNanos": 30000000000,
  "maxStagnantIterations": null,
  "weights": {"waiting": 1.0, "idle": 1.0, "load": 1.0},
  "initialization": "structural-seed.v1",
  "engine": {}
}
```

Null time/stagnation fields mean no corresponding limit. Weights are finite,
nonnegative and frozen per run. Algorithm IDs/enum values are stable codes, not
translated labels. Serialize validated effective defaults, not raw UI text. The
complete envelope goes to `RunMetadata.parametersJson`; only the engine subobject
goes to the registry. Seed and stopping policy must match the typed request fields.
`OptimizationConfigurationCodec` validates and encodes this envelope, rejecting
unknown versions, missing/unknown/duplicate fields, unsupported settings and numeric
overflow. It does not change the existing UI's legacy configuration producer. Future algorithm registrations
supply their typed parsers and tests, without independent parsing implementations
of the common envelope. Dataset/configuration hashing must use canonical encoding
of all comparison inputs, including initialization policy. The codec emits canonical
configuration JSON; dataset hashing and the experiment manifest remain downstream work.

### 11.5 Application execution contracts

These public types reside in `com.hospitalscheduler.service`. Their concrete
implementations are `DefaultOptimizationService` and `DefaultRunManager` (section 12):

```java
public interface OptimizationService {
    record PreparedSchedule(HospitalWeek week, OptimizationProblem problem,
            Schedule initialSchedule, Set<Long> lockedRequestIds) {}
    record RunSettings(ScheduleSnapshot.RunMetadata metadata, String engineConfigJson,
            OptimizationParameters parameters, StoppingPolicy stoppingPolicy,
            FitnessEvaluator evaluator) {}
    record CompletedRun(PreparedSchedule prepared, ScheduleSnapshot.RunMetadata metadata,
            OptimizationResult result) {}
    record ExecutionPlan(PreparedSchedule prepared, RunSettings settings, Optimizer optimizer) {
        public OptimizationRequest request(RunControl control);
        public CompletedRun completed(OptimizationResult result);
    }
    PreparedSchedule prepare(String hospitalCode, LocalDate monday,
            Optional<String> initialScheduleCode, Set<Long> additionalLockedRequestIds);
    ExecutionPlan plan(PreparedSchedule prepared, RunSettings settings);
    ScheduleSnapshot.StoredResult save(CompletedRun run);
    Optional<ScheduleSnapshot.StoredResult> load(String scheduleCode, OptimizationProblem problem);
    default CompletedRun execute(PreparedSchedule prepared, RunSettings settings,
            RunControl control, ProgressListener listener);
}
public record RunEvent(UUID runId, OptimizationProgress progress) {}
public interface RunHandle {
    UUID id();
    CompletionStage<OptimizationResult> result();
    void pause();
    void resume();
    void cancel();
}
public interface RunManager extends AutoCloseable {
    RunHandle submit(Optimizer optimizer, Function<RunControl, OptimizationRequest> requestFactory,
            Consumer<RunEvent> listener);
    void close();
}
```

Record constructors enforce null handling, defensive lock copies, structural
completeness/grid, hospital/week metadata consistency and seed/iteration-limit
consistency. `CompletedRun` also rejects changed locks without scoring again. It
preserves the exact result object and all nine result fields/diagnostics.
`RunSettings` itself does not parse the full persisted envelope. The concrete
service validates configuration, evaluator weights and algorithm metadata in `plan`.

The concrete service receives existing `HospitalRepository`, `ScheduleRepository`,
`CoreModelMapper::toProblem` and registry through constructor injection. It loads and
maps one immutable week snapshot, preserving persisted canonical IDs. The editor's
`HospitalDataService` must save/reload entities before preparing a DB-backed run,
not after optimization. Loading a candidate retains stored locks plus explicitly
added locks; unlocking requires an explicit action. Legacy results without execution
metadata must remain identified as legacy rather than receive invented zero counters.

`plan` binds one fresh optimizer to prepared inputs and validated settings, and does
not start its timer. The manager composes without creating alternative request types:

```java
OptimizationService.ExecutionPlan plan = service.plan(prepared, settings);
RunHandle handle = manager.submit(plan.optimizer(), plan::request, display::accept);
CompletionStage<OptimizationService.CompletedRun> completed =
        handle.result().thenApply(plan::completed);
// Saving is a separate explicit user action after a completed run is selected.
```

The default synchronous `execute` performs only this delegation. Save uses the existing
`ScheduleRepository.saveResult` and returns its stored identity. A successful save
followed by read-back failure must report that identity; do not retry an insertion
blindly. Neither execution nor candidate saving confirms operational bookings.

The manager implementation uses bounded worker and queue capacities and
rejects saturation explicitly. It creates `RunControl` on worker entry, so queue
waiting is excluded. Each run has independent inputs, RNG, controls and result.
Queued pause/cancel intentions must be applied safely; cancelling before execution
must not fabricate a completed optimizer result. Cancellation/interruption during
execution returns the optimizer's partial result where available. Other failures
complete the stage exceptionally. Expose a read-only completion stage. The manager
ID in `RunEvent` is the UI correlation key; preserve optimizer-generated details.
Pause request is not acknowledgement of a checkpoint wait. Closing cancels queued
and active work and awaits shutdown for a bounded period.

No service or manager dispatches JavaFX calls. UI listeners must marshal updates to
the FX thread, discard stale run events, and throttle display only; retain the full
result history. Listener errors must be surfaced, not silently discarded. Parallel
UI races are distinct from sequential fair comparison experiments.

### 11.6 Rescheduling and persistence extension boundaries

The rescheduling preparation/counting methods below are implemented in section 14.
`StabilityFitnessEvaluator` remains a reserved signature, not a provided placeholder:

```java
// ReschedulingService, app service package
public ReschedulingService(LocalDate monday);
public Schedule prepareInitialSchedule(OptimizationProblem updatedProblem,
        Schedule previousSchedule, Set<Long> lockedRequestIds);
public long countChangedAssignments(Schedule previousSchedule, Schedule candidate);

// StabilityFitnessEvaluator, core optimization package
public StabilityFitnessEvaluator(FitnessEvaluator delegate,
        Schedule previousSchedule, double maximumBaseSoftCost);
public FitnessBreakdown evaluate(OptimizationProblem problem, Schedule schedule);
```

Rescheduling remaps old request/doctor/room IDs to updated canonical objects before
building a complete candidate. It retains surviving appointment doctor/room/start
triplets, adds new requests exactly once using shared seed rules and reevaluates
under the updated problem. A newly incompatible lock must produce an explicit
error identifying the affected requests, not an automatic unlock. Duration changes
must not silently alter locked endpoints. Removal of old requests needs an explicit
policy before that scenario is supported.

Change counting covers old requests whose doctor, room or start changed; a new
urgency is not a displacement. The delegated evaluator's hard diagnostics remain
unchanged. Stability priority is `(hard violations, changed old assignments, base
soft cost)`. The fitness owner must prove a bounded, finite, precision-safe encoding
and scalar energy over all accepted candidates before this priority is claimed.
An arbitrary multiplier is insufficient. Exact search must use the existing zero
bound for a wrapper unless an admissible specialized bound is established.

`ScheduleRepository` has no public confirmation operation today. Candidate saving
must not be repurposed as confirmation. The later business service must recompute
validation and require H=0; the persistence owner must supply transactional,
version-checked replacement with global doctor/room exclusions and rollback. Freeze
that additive repository seam with its owner rather than call concrete JDBC methods
from UI or invent another repository. The additive `ExperimentRepository` /
`ExperimentSnapshot` port and V003 migration
associate frozen input instances with results already saved through `ScheduleRepository`.
SQL summaries and history replay use those existing immutable result tables.
See [the persistence handoff](../scheduler-persistence/docs/experiment-storage.md).
Experiments reuse the registry, common requests, results and injected ports
without depending on application service classes.

## 12. Repository-backed execution and managed runs

### 12.1 Configuration codec

`OptimizationConfiguration` and `OptimizationConfigurationCodec` reside in
`com.hospitalscheduler.optimization.config`, available to both app and experiments.
The configuration record holds `algorithmId`, `seed`, `maxIterations`,
`Optional<Duration> maxActiveTime`, `OptionalInt maxStagnantIterations`,
`Weights(waiting,idle,load)`, `initialization` and canonical `engineConfigJson`. The
existing seven-argument constructor supplies default engine settings. It exposes `parameters()` and
`stoppingPolicy()` for the existing request types.

The codec provides `decode(String)`, `encode(OptimizationConfiguration)`,
`engineConfig(String)`, `evaluator(OptimizationConfiguration)` and
`matchesEvaluator(OptimizationConfiguration,FitnessEvaluator)`. Schema v1 requires
all fields shown in section 11.4; null is allowed only for absent stopping limits.
Supported algorithms are Greedy, B&B, GA, Hill Climbing, Tabu Search and Simulated Annealing. Greedy and B&B require an empty engine
object; GA accepts the typed options in section 13. Hill Climbing accepts `strategy`
(`STEEPEST_DESCENT` by default or `FIRST_IMPROVEMENT`), `maxRestarts` (default 0,
nonnegative) and `restartSteps` (default 4, positive). Tabu Search reuses its existing
settings: `tenure` (default 15, positive), `aspiration` (default true),
`diversification` (default true) and `diversificationAfter` (default 20, positive).
Omitted options receive these defaults; canonical encoding records all effective settings.
The Boolean Tabu options require JSON booleans. Stability mode remains restricted
to the previously verified Greedy, B&B and GA engines; HC, Tabu and SA reject that objective.
SA uses the existing cooling and optimizer constructors with the following engine options:

| Setting | Default | Accepted values |
| --- | --- | --- |
| `cooling` | `GEOMETRIC` | `GEOMETRIC`, `LINEAR` |
| `initialTemperature` | 100 | finite, positive |
| `minTemperature` | 0.01 | finite, positive, at most initial temperature |
| `alpha` | 0.95 | geometric only, strictly between 0 and 1 |
| `step` | 1 | linear only, finite and positive |
| `hardPenaltyWeight` | 10000 | finite and positive |
| `autoCalibrateT0` | false | JSON boolean |
| `targetInitialAcceptance` | 0.8 | strictly between 0 and 1 |
| `calibrationSamples` | 20 | nonnegative integer |
| `reheatingEnabled` | false | JSON boolean |
| `reheatStagnationThreshold` | 50 | positive integer |
| `reheatFactor` | 2 | finite, greater than 1 |
| `maxReheats` | 3 | nonnegative integer |

Canonical SA JSON includes all effective options and only the selected cooling rate.
Unknown options, duplicate fields, wrong types and irrelevant cooling parameters are rejected.
SA acceptance and calibration use the same lexicographic transition cost. Let `dH` and `dS`
be candidate minus current fitness and P be the configured positive `hardPenaltyWeight`:

- At equal H, the transition cost is `dS`, preserving ordinary soft-cost units.
- Otherwise it is `sign(dH) * (P * abs(dH) + max(0, sign(dH) * dS))`.

Opposing soft changes cannot cancel a hard change; reinforcing soft changes increase its
magnitude. The sign therefore agrees with shared hard-first ordering for every valid
FitnessBreakdown, independently of cost scale, repeated shifts or workload ratios. The
two magnitude terms are nonnegative; overflow saturates to Double.MAX_VALUE without
cancellation or sign reversal. Same-H subtraction of finite nonnegative costs remains
finite and retains every representable strict improvement, including subnormal differences.
The transition is antisymmetric. Metropolis acceptance remains `exp(-positiveCost/T)`,
and calibration uses the mean of these same positive transition costs. Calibration avoids
overflow and caps unrepresentable temperatures. No soft-cost ceiling or runtime bound rejection
is imposed by the optimizer.

This is a lexicographic transition rule, not a difference of one global scalar potential;
it does not claim equilibrium sampling or detailed balance. Absolute scalar helpers
`energy(...)` and `delta(...)` remain available for explicitly bounded scalar inputs,
but are not used for optimization or calibration. Their existing validation remains intact.
The shared hard-penalty estimate is not a general bound: waiting depends on the actual
time horizon, idle cost counts each shift, and workload imbalance depends on assigned
minutes divided by each positive net availability. Duplicating those fitness calculations
to create an SA-specific bound is avoided. The shared rounded absolute scalar-energy
method is also unsuitable for preserving very small same-H soft differences.

Initialization
is `structural-seed.v1` or `saved-schedule.v1`, matching the actual preparation source.
Unknown algorithms, initialization modes, versions, fields, duplicate keys, fractional
integer settings and out-of-range numbers are errors. Weights must be finite and
nonnegative; a nonzero JSON value underflowing to double zero is rejected. Input
size/depth are bounded. The fixed-envelope parser adds no JSON dependency.

Encoding is deterministic, with fixed field order and normalized numeric values.
Decode/reencode before hashing configuration. Persistence may reformat JSON (for
example JSONB); round-trip verification compares configuration values, not raw text.
The codec's immutable evaluator delegates to the existing shared fitness implementation
and retains its exact-search lower-bound API. No fitness formula or bound is corrected
here. Use the service settings factory: arbitrary evaluator instances are rejected
because their weights cannot be verified through the frozen evaluator interface.

### 12.2 Service composition

```java
CoreModelMapper mapper = new CoreModelMapper();
DefaultOptimizationService service = new DefaultOptimizationService(
        hospitalRepository, scheduleRepository, mapper::toProblem,
        OptimizerRegistry.implemented());

OptimizationService.PreparedSchedule prepared = service.prepare(
        hospitalCode, monday, Optional.empty(), lockedIds);
OptimizationConfiguration config = new OptimizationConfiguration(
        "greedy.v1", 42L, 100, Optional.of(Duration.ofSeconds(30)), OptionalInt.empty(),
        new OptimizationConfiguration.Weights(1, 1, 1), "structural-seed.v1");
OptimizationService.RunSettings settings = service.settings(prepared, candidateCode, config);
OptimizationService.ExecutionPlan plan = service.plan(prepared, settings);

// Keep one manager for the application's execution lifetime, rather than closing it here.
DefaultRunManager manager = new DefaultRunManager(2, 8, Duration.ofSeconds(5));
RunHandle handle = manager.submit(plan.optimizer(), plan::request, progressConsumer);
CompletionStage<OptimizationService.CompletedRun> completed =
        handle.result().thenApply(plan::completed);
```

`prepare` loads one week and invokes the injected mapper once. It rejects unsaved
or inconsistent IDs and validates original window boundaries before mapper clipping.
Weeks crossing a zone transition are rejected explicitly until transition-aware
scheduling is supported. A saved result is remapped onto current canonical problem
objects while retaining its assignments and stored locks; additional locks are
unioned. Missing saved codes, incompatible locks or stale references are errors.
Data editing and entity saving stay in the existing editor service. Preparation
does not save entities or candidates. Locked-subset feasibility uses the shared
evaluator; full run scoring begins in the optimizer.

Prepared snapshots belong to the service instance that created them; weak ownership
entries retain initialization provenance without retaining completed snapshots
indefinitely. `settings(prepared, code, config)` creates canonical metadata and a
matching evaluator. `plan` validates those settings and constructs a fresh engine.
The integrated B&B implementation supports compatible locks; the obsolete service
rejection has been removed. Rescheduling preparation rejects medically incompatible
locks before any selected optimizer starts.

Once the user selects a completed run, invoke `service.save(completedRun)` as an
explicit action off the FX thread. It saves once, verifies the returned candidate,
reloads it and checks all nine result fields, diagnostics, locks and metadata.
The return value is the verified `StoredResult`. Never automatically retry a write
after `SavedCandidateVerificationException`: its `scheduleCode()` and `storedId()`
identify the written candidate and its cause explains the verification failure.
`service.load(code, problem)` returns canonical references and complete execution
metadata. Unsupported legacy configurations or missing execution metrics are rejected,
not reconstructed with fabricated zeros. Underlying repository exceptions propagate.
No path calls confirmation or changes a candidate to CONFIRMED.

The application rejects locked appointments with hard medical violations or collisions
between locks. It evaluates only the locked subset with `DefaultFitnessEvaluator`, so
unlocked requests are neither reported missing nor treated as immutable conflicts.
This policy is stronger than the optimizer seed contract, which can retain infeasible
locks and report diagnostics. Structural duration, reference and weekly-grid checks
remain at their existing boundaries.

Preparation currently rejects any hospital week containing a timezone offset
transition. Endpoint conversion alone cannot establish an elapsed-time policy for the
shared local civil-time model. Original window endpoints are checked against the
shared quarter-hour predicate before mapper clipping, including discarded windows.

Canonical schedule reconstruction in the service remains pending a shared extraction
from `CoreModelMapper`: `load(code, problem)` has no authoritative hospital timezone.
The service does not guess a zone or change repository contracts to reuse the mapper.

### 12.3 Executor lifecycle

`DefaultRunManager(int workers,int queueCapacity)` uses a five-second shutdown timeout;
the overload also takes `Duration shutdownTimeout`. Workers must be positive; queue
capacity and timeout are nonnegative. A zero-capacity queue uses direct handoff.
Submission after close or while saturated throws `RejectedExecutionException` on
the submitting thread. A request factory must use the worker-supplied `RunControl`.

Each accepted handle has a distinct manager ID and a read-only completion view.
Listeners execute on worker threads; listener/factory/optimizer failures complete
that run exceptionally. Do not block progress listeners or completion callbacks;
dispatch UI work to the FX thread and retain manager IDs for stale-event filtering.
Controls are independent. Pause intentions survive queuing; resume clears them.
Cancelling a queued run removes it without invoking its request factory. Its stage
fails with a `CancellationException` cause (wrapped by completion-stage operations).
Cancelling an active run signals its control and retains the optimizer's cooperative
partial result. Pause requests are not acknowledgement that a worker is already paused.

`close` rejects new work, cancels queued/active runs and waits for at most the configured
termination interval. It preserves interruption and avoids waiting for itself when
called from a worker. At timeout it interrupts workers and completes remaining
stages with cancellation. No unsafe thread termination is used: an uncooperative
engine can continue until it returns, on a daemon worker, and cannot replace a closed
handle's result. Close from application shutdown code; it is idempotent.

Real JDBC migration/round-trip and atomic data-version checks still require persistence
integration tests. The service does not introduce competing SQL, migrations or
confirmation semantics, nor does it repair existing fitness, B&B or UI defects.

## 13. Genetic Algorithm

`GeneticOptimizer(LocalDate monday, GeneticConfig config)` implements `Optimizer`.
The one-argument constructor uses defaults. `GeneticOptimizer(monday, config,
LocalImprover)` supplies the existing local-search extension; standalone GA does not
install an improver. No Hill Climbing or Memetic Algorithm implementation is included.

### 13.1 Chromosomes and initialization

A chromosome is an existing immutable `Schedule`, with one canonical request ID per
gene and doctor/room/start assignments; duration determines its end. Operators use
ascending request-ID order, not the input list order. Every population retains the
supplied baseline in its first slot. The remaining slots use RANDOM (uniform doctor,
room and valid weekly grid start), GREEDY (one exact shared Greedy construction,
then bounded seeded neighborhood variations), or MIXED (alternating Greedy-derived
and random, beginning with the exact Greedy individual). Each later Greedy-derived
slot samples at most `samplingAttempts` shared move descriptors and scores a changed
schedule once. A failed bounded draw or a fully locked schedule can retain a duplicate;
there is no unbounded uniqueness retry.
No external feasible witness is injected. Random individuals receive bounded repair.
Greedy initialization is checkpointed through its existing constructive callbacks;
placements do not increment parent generations. Every actual scoring call is charged
once to the shared tracker. Greedy callbacks expose the selected scored state, so
population initialization retains only that pair rather than every construction
intermediate. A stop during evaluation still retains the evaluated global best,
while the selected construction state remains the last completed placement.

### 13.2 Operators and repair

Tournament selection samples with replacement. Roulette selects by descending rank
weight after lexicographic hard/soft minimization; tied scores share their average
rank and therefore equal weight, including positive and negative zero soft costs.
Ordering delegates to `FitnessBreakdown.isBetterThan`. One cumulative roulette
distribution is prepared per generation; subsequent selections use binary search.
One-point crossover permits cuts from zero through
chromosome length; uniform crossover chooses each gene independently. Mutation uses
`Neighborhood.sample` and `MoveDescriptor.applyTo`, including time moves, swaps,
doctor changes and room changes. Locks are excluded from mutation and preserved in
crossover, initialization, repair and local improvement.

Elites are copied unchanged before offspring generation. The tracker retains every
scored global improvement, independently of elitism. Repair samples at most
`repairAttempts` alternatives with at most `samplingAttempts` move draws each, accepts
only lexicographic improvement and stops when hard violations reach zero. It is a
bounded heuristic, not a feasibility guarantee or exhaustive repair. Failed repair
retains the best complete individual and its evaluator diagnostics. GA never claims
certified infeasibility or optimality.

### 13.3 Engine settings

Common seed, limits, weights and baseline provenance stay in the existing envelope.
`initialization` inside the engine selects population construction; the envelope's
`initialization` continues to identify the actual structural/saved baseline source.
Unknown, duplicate, mistyped and out-of-range engine options are rejected. Missing
options receive defaults; persistence writes all effective options canonically.

| Engine key | Default | Accepted values |
| --- | --- | --- |
| populationSize | 30 | 1..10000 |
| initialization | MIXED | RANDOM, GREEDY, MIXED |
| selection | TOURNAMENT | TOURNAMENT, ROULETTE |
| tournamentSize | 3 | 1..10000; sampling with replacement |
| crossover | UNIFORM | ONE_POINT, UNIFORM |
| crossoverProbability | 0.8 | finite 0..1 |
| mutationProbability | 0.2 | finite 0..1 |
| eliteCount | 2 | 0..populationSize |
| repairAttempts | 32 | 0..1000000 |
| samplingAttempts | 16 | 1..1000000 |
| localImprovementFraction | 0.2 | finite 0..1; requires an installed improver |
| localEvaluationQuota | 20 | 0..1000000 per selected child |

Changing population size below the default elite count requires an explicit valid
`eliteCount`. A fully elite population is allowed and advances generations without
creating offspring. Zero crossover/mutation probabilities disable those operators.

### 13.4 Execution and local improvement

The initial evaluation counts once, including zero-budget and cancelled runs. One
iteration is a fully completed generation; population construction, repair and local
search only add fitness evaluations. A stop inside a generation retains scored best
candidates and publishes the partial evaluation count without completing that
generation. Pause, cancellation, interruption, time and stagnation use the existing
`LocalSearchContext`, `RunControl`, `StoppingPolicy` and `OptimizationRunTracker`.
Fitness evaluation itself is cooperative and cannot be preempted.

After offspring repair, the best `ceil(children * localImprovementFraction)` children
receive local improvement, in fitness order. Fraction or quota zero disables the
hook. Each selected child gets one existing bounded context sharing the parent RNG,
tracker, control and stopping policy. The parent verifies that the returned pair is
the original child or a pair evaluated through that child's context, and is not worse.
Unscored, unrelated, worse or lock-changing outputs are rejected. Local evaluations
update the global best immediately, even when the generation is subsequently stopped.
With fixed seed, iteration budget and deterministic evaluator/improver, canonical
schedules, fitness histories and evaluation counts are reproducible; IDs and elapsed
times are intentionally excluded from that comparison.

```java
Optimizer optimizer = OptimizerRegistry.implemented().create("ga.v1", monday,
        "{\"populationSize\":20,\"eliteCount\":2,\"selection\":\"ROULETTE\"}");
OptimizationResult result = optimizer.optimize(request, progressListener);
```

The configuration record has an additional constructor accepting engine JSON as its
last argument. Service settings propagate that canonical object to the registry and
reject any mismatch with the persisted envelope. Existing callers using the original
constructor retain default engine settings.

Local-improvement provenance still retains every pair scored through an individual
child context until that invocation ends. Its memory use is proportional to the local
quota times schedule size; the default quota is 20, but very large quotas can retain
substantial memory. Compact provenance or quota redesign is deferred. This does not
weaken validation or permit accepting an unscored local result.

## 14. Rescheduling preparation and immutable editing

### 14.1 Scope and objective status

`ReschedulingService(LocalDate monday)` prepares absence and newly persisted urgent
request scenarios from a completed stored timetable. Save/reload hospital edits through
the existing data service first. `prepare(optimizationService, source, additionalLocks)`
loads the updated week and maps it once through `DefaultOptimizationService`. The
existing `CoreModelMapper.toSchedule` uses the authoritative hospital timezone to
restore source assignments with updated canonical entities. All surviving assignments
retain doctor, room, start and end; the shared Greedy scaffold supplies only missing
requests. No unrelated starting timetable is generated.

`PreparedRescheduling` retains the complete immutable `Stored` source (ID, code,
status, creation time, metadata and original assignments), the canonical reference
schedule and the normal `OptimizationService.PreparedSchedule`. Its reference must
round-trip to the original stored assignments. Persisted locks are unioned with
explicit additional locks and medically incompatible locks are rejected with shared
evaluator diagnostics. Removed requests/resources and changed durations require an
explicit policy and are rejected in this slice. Existing transition-week restrictions
continue to apply.

`planBaseFitness(...)` opts into the existing `(H,S)` objective. `planStability(...)`
provides the restricted exact-integer `(H,C,S)` mode in section 15. Shared fitness
classes, teammate algorithms and stopping contracts remain unchanged. General
fractional/workload stability and scalar-energy optimizers are not enabled.

### 14.2 Runs, diagnostics and saving

```java
ReschedulingService rescheduling = new ReschedulingService(monday);
var prepared = rescheduling.prepare(optimizationService, sourceVersion, additionalLocks);
// config.initialization() must be "saved-schedule.v1".
var plan = rescheduling.planBaseFitness(optimizationService, prepared, newCandidateCode, config);
RunHandle handle = runManager.submit(plan.optimizer(), plan::request, eventListener);
var completed = handle.result().thenApply(plan::completed);
var diagnostics = completed.thenApply(run -> rescheduling.diagnostics(prepared, run));
// Later, only on an explicit save action:
// rescheduling.saveCandidate(optimizationService, prepared, selectedCompletedRun);
```

`Diagnostics.before` re-evaluates the complete prepared starting timetable against
updated data, including new requests. `after` re-evaluates the result with the run's
persisted configuration and must match its recorded best fitness. Diagnostic scoring
is outside run counters and does not alter any OptimizationResult field. Changed IDs
are old requests whose doctor, room or start changed; newly inserted requests are
excluded. End-only differences are not displacements; structural validation still
requires exact duration. Removed old requests are errors. `compareStability` compares
diagnostics by `(H,C,S)` for reporting only, using shared fitness ordering for the soft
tie-break. This comparison is never substituted for optimizer fitness.

Saving reuses the existing explicit candidate workflow and checks fitness before
writing. The candidate code must differ from the source code. The source is never
confirmed, archived, replaced or overwritten. Base-fitness preparation retains source provenance in memory. Stability mode also
persists the source identity and reference triplets through the optional objective
configuration described below. There is still no hospital-data revision token or
transactional source-version foreign key; optimistic replacement remains a
persistence-owner contract, not competing SQL.

### 14.3 Business editing operations

`ScheduleService(monday, evaluator)` is headless. `evaluate(problem,schedule,locks)`
returns immutable `State(EvaluatedSchedule, lockedRequestIds)`. `edit(problem,state,move)`
uses the existing `MoveDescriptor.applyTo`, rejects locked moves and structural/grid
errors, validates canonical scheduling data and immediately recomputes fitness.
Conflicting candidates remain inspectable with their hard diagnostics.
`withLock(problem,state,requestId,locked)` returns a new state; locking validates the
selected locked subset through the shared evaluator, while unlocking is explicit.
Cached state fitness is not trusted by `requireFeasibleForConfirmation`: it recomputes
fitness and rejects H>0. That method checks a local precondition only and performs no
confirmation or database write.

The repository still has no public confirmation/replacement port. Atomic revision
checks, global doctor/room exclusion, replacement and rollback remain persistence
integration requirements. The UI adapter must dispatch events on the FX thread and
retain the source/prepared record while displaying diagnostics; no JavaFX controller,
JDBC implementation or UI data service is changed by this slice.

## 15. Restricted exact-integer stability objective

`planStability(optimization, prepared, candidateCode, baseConfig)` captures the actual
source reference, validates weights/bounds and creates a normal ExecutionPlan. The
verified catalog is Greedy, GA and B&B. No HC, Tabu, SA or Memetic registration is
added by this change. The evaluator implements FitnessEvaluator through composition,
so B&B takes its existing zero lower bound instead of the base waiting-cost bound.
FitnessBreakdown, FitnessEvaluator, DefaultFitnessEvaluator and teammate algorithms
are unchanged. The extracted existing `ScheduleChanges.changedRequestIds` rule is
shared by the service and evaluator; new requests do not contribute to C.

### 15.1 Bound and exactness proof

Accepted data are complete canonical schedules on the selected Monday's 15-minute
week, with positive grid durations <=10080 minutes. All request availability, doctor
working hours and unavailability windows must already be clipped to that week and
aligned to the grid. Invalid data are rejected before delegation. Waiting and idle
weights must be nonnegative integers <=2^53-1; workload weight must be exactly zero.
The JSON decoder checks integer weights before conversion to double, including
fractional decimals which would otherwise round to an integer.

Let U be the sum of max(urgency,0), K the number of doctor working-hour intervals,
and w_wait,w_idle the integer weights. For every accepted candidate, feasible or not:

- Each positive waiting delay is an integer number of quarter hours <=672, so
  unweighted waiting <=672*U.
- Positive gaps between appointments sorted by start are disjoint within each
  working interval. Subtracting unavailable overlap and clamping at zero cannot
  increase a gap. Idle <=672*K, including overlapping or duplicate working intervals
  counted separately. Using doctor count instead of interval count would be unsafe.
- Thus 0<=S<=B=672*(w_wait*U+w_idle*K). B is computed with BigInteger before narrowing.
  No bound is inferred from the initial schedule or only feasible candidates.
- Every contributing delay/gap is integral on this grid. With a positive integer
  weight, the bound ensures each nonnegative product and partial sum stays within
  the exact integer range of double. Zero-weight terms contribute exactly zero;
  workload is computed by the unchanged delegate but is finite and has weight zero.
  Therefore the returned S is an exact integer. Runtime guards also reject any
  fractional or out-of-bound raw score.

Set M=B+1 and freeze B in the objective metadata. With N old reference requests,
require B<2^53-1 and N*M+B<=2^53-1, using checked integer arithmetic. Since 0<=C<=N,
M*C+S is an exactly representable nonnegative double integer. Encoding is computed
with checked long multiplication/addition and converted to double only at the end.
If C decreases by one, the minimum improvement in encoded cost is M-B=1, regardless
of S. For equal C, encoded ordering is exactly S ordering. H and its diagnostics are
returned unchanged, so existing fitness comparison implements `(H,C,S)` exactly.
Stagnation/best tracking use that same encoded ordering without another clock or run.

Unsupported weights, unclipped/off-grid windows, changed bounds, missing reference
entities and unsafe numeric ranges are explicit errors. Integer exactness is not
claimed for general fractional weights, workload imbalance or arbitrary scalar-energy
algorithms. No arbitrary penalty constant is used.

### 15.2 Backward-compatible objective metadata and persistence

OptimizationConfiguration adds optional StabilityObjective; the existing seven- and
eight-argument constructors remain available and produce base-fitness settings. Old
schema-v1 JSON is unchanged. Stability JSON adds one optional versioned object:

```json
"objective": {
  "type": "stability-integer.v1",
  "sourceVersionId": 99,
  "sourceCode": "confirmed-source",
  "monday": "2026-11-16",
  "softBound": 2688,
  "reference": {
    "1": {"doctorId": 1, "roomId": 1, "start": "2026-11-16T09:00"}
  }
}
```

References contain only the old IDs and local-civil-time triplets used by the existing
change rule. They are sorted by request ID for canonical encoding. The source version
and code remain traceable without requiring a new SQL column. The integer encoding
rule is fixed by its objective version; M is reconstructed as B+1. Unknown versions,
fields, duplicate references and invalid ranges are rejected. Metadata exceeding the
existing 65536-character configuration limit is rejected before execution/saving.
Older readers reject this new objective field rather than treating encoded scores as
ordinary soft cost.

`codec.evaluator(config, problem)` reconstructs the decorator with current canonical
entities and verifies the frozen bound. Calling the context-free evaluator factory
with a stability configuration fails explicitly. Service provenance checks bind the
evaluator to its exact problem snapshot. Saved results retain encoded soft costs and
encoded histories, preserving all nine result fields. Existing PostgreSQL soft-cost
and history columns are double precision and parameters are JSONB; no migration or
JDBC implementation change is needed. The existing candidate save/read-back checks
compare the complete configuration, including the objective. Stability loads also
recompute and verify encoded best fitness; incompatible supplied data are rejected.

Diagnostics expose raw before/after FitnessBreakdown separately from changed IDs/count;
encoded optimizer fitness is not relabelled as raw S. UI progress/history consumers
must label the encoded objective accordingly. A different dataset can invalidate the
bound or score; this configuration is not a replacement for a dataset snapshot or
revision-checked confirmation transaction. Actual JDBC round-trip execution remains
part of persistence integration testing; focused service tests use the existing
in-memory repository.
