# Hospital Scheduler: Fitness Evaluation Specification

**Technical specification**  
**Module:** `scheduler-core`  
**Language:** Java 17  
**Packages:** `com.hospitalscheduler.model`, `com.hospitalscheduler.optimization`  
**Scope:** Shared fitness evaluation rules, counting conventions, violation diagnostics, soft-cost formulas, and reference test fixtures

## 1. Purpose and scope

This document defines the exact mathematical and domain rules used by implementations of `FitnessEvaluator` to score a candidate `Schedule` against an `OptimizationProblem`.

All seven optimization methods (Greedy, Branch-and-Bound, Hill Climbing, Simulated Annealing, Tabu Search, Genetic Algorithm, and Memetic Algorithm) rely on this shared specification so that:

1. Feasibility (`hardViolations == 0`) has strict priority over comfort and efficiency metrics (`softCost`).
2. Candidate comparisons and progress curves are directly comparable across algorithms.
3. Unit tests (`HardConstraintsTest` and `SoftCostsTest`) can verify each rule against hand-computed reference fixtures.

## 2. Time representation and interval semantics

The domain model represents time intervals with `TimeSlot(LocalDateTime start, LocalDateTime end)` using half-open semantics **`[start, end)`**:

- **Overlap (`slotA.overlaps(slotB)`):**
  $$\text{overlaps}([a_1, b_1), [a_2, b_2)) \iff a_1 < b_2 \;\land\; a_2 < b_1$$
  Two back-to-back appointments where $b_1 = a_2$ (for example `09:00–09:30` and `09:30–10:00`) are adjacent and do **not** overlap.
- **Containment (`window.contains(slot)`):**
  $$\text{contains}([w_1, w_2), [a, b)) \iff w_1 \le a \;\land\; b \le w_2$$
- **Duration in minutes:**
  $$\text{durationMinutes}([a, b)) = \text{ChronoUnit.MINUTES.between}(a, b)$$
- **Grid convention (15-minute slots):**
  Standard hospital schedules align timestamps and durations to 15-minute increments (`1 slot = 15 minutes`). When soft costs are expressed in 15-minute slot units, a duration or delay of $\Delta t$ minutes corresponds to $\Delta t / 15.0$ slots.

## 3. Hard constraints ($H$)

Hard constraints represent mandatory operational rules. Every violation increments `hardViolations` ($H \in \mathbb{N}$). A schedule is **feasible** if and only if $H = 0$ and the schedule is structurally complete (`ScheduleCompletenessValidator.isComplete(problem, schedule)`).

### 3.1 Structural completeness penalty (if evaluated on an incomplete or unreferenced schedule)

While `ScheduleCompletenessValidator` checks structural completeness separately, the fitness evaluator also guards against missing or unreferenced requests:

- **Missing problem request:** $+1$ hard violation per `AppointmentRequest` in `problem.getRequests()` that has no corresponding `Appointment` in `schedule.getAppointments()`.
- **Unknown request / doctor / room:** $+1$ hard violation if an `Appointment` references a request, doctor, or room whose ID is not present in `problem`.

### 3.2 Pairwise resource collisions (counted per unordered pair $\{i, j\}$ with $i < j$)

Given the list of appointments $A = [a_0, a_1, \dots, a_{m-1}]$ in the schedule, every unordered pair of distinct appointments $\{a_i, a_j\}$ ($0 \le i < j < m$) whose time slots overlap (`a_i.getTimeSlot().overlaps(a_j.getTimeSlot())`) is checked for three independent collision types:

| Rule ID | Constraint | Condition on overlapping pair $\{a_i, a_j\}$ ($i < j$) | Penalty |
| --- | --- | --- | --- |
| **H-C1** | Doctor collision | `a_i.getDoctor().getId() == a_j.getDoctor().getId()` | $+1$ per pair |
| **H-C2** | Room collision | `a_i.getRoom().getId() == a_j.getRoom().getId()` | $+1$ per pair |
| **H-C3** | Patient collision | `a_i.getRequest().getPatient().getId() == a_j.getRequest().getPatient().getId()` | $+1$ per pair |

**Counting notes:**
- Pairs are **unordered**: two overlapping appointments on the same doctor contribute **1** doctor collision (not 2). Three mutually overlapping appointments on the same doctor contribute $\binom{3}{2} = 3$ doctor collisions (not 6).
- Collisions across different resources are independent: if two overlapping appointments share **both** the same doctor and the same room, they contribute $+1$ doctor collision and $+1$ room collision ($+2$ total).

### 3.3 Per-appointment validity constraints (counted per appointment and per violated rule)

For each scheduled appointment $a \in A$ with request $r = a.\text{getRequest}()$, doctor $d = a.\text{getDoctor}()$, room $u = a.\text{getRoom}()$, and time slot $t = a.\text{getTimeSlot}()$:

| Rule ID | Constraint | Valid condition | Penalty if violated |
| --- | --- | --- | --- |
| **H-A1** | Doctor specialty | `d.getSpecialty().equals(r.getSpecialty())` | $+1$ |
| **H-A2** | Doctor working hours | $\exists w \in d.\text{getWorkingHours}() : w.\text{contains}(t)$ | $+1$ |
| **H-A3** | Doctor unavailability / breaks | $\forall b \in d.\text{getUnavailableSlots}() : \neg b.\text{overlaps}(t)$ | $+1$ |
| **H-A4** | Patient availability | $\exists p \in r.\text{getAvailableSlots}() : p.\text{contains}(t)$ | $+1$ |
| **H-A5** | Appointment duration | $\text{ChronoUnit.MINUTES.between}(t.\text{getStart}(), t.\text{getEnd}()) == r.\text{getDurationMinutes}()$ | $+1$ |
| **H-A6** | Required room equipment | $u.\text{getEquipment}().\text{containsAll}(r.\text{getRequiredEquipment}())$ | $+1$ |

**Counting notes:**
- Rules **H-A1** through **H-A6** are evaluated independently on each appointment so that local-search algorithms receive a smooth gradient when resolving one violation at a time.
- Notice that `d.isAvailable(t)` in `Doctor` returns `true` when both **H-A2** (within working hours) and **H-A3** (no overlap with unavailable slots/breaks) hold. Separating **H-A2** and **H-A3** in the violation count distinguishes scheduling outside a shift from overlapping a break or absence within a shift.

### 3.4 Total hard violations and diagnostic details (`FitnessBreakdown.ViolationDetail`)

$$H = H_{\text{missing/unknown}} + H_{\text{C1}} + H_{\text{C2}} + H_{\text{C3}} + \sum_{a \in A} \left( H_{\text{A1}}(a) + H_{\text{A2}}(a) + H_{\text{A3}}(a) + H_{\text{A4}}(a) + H_{\text{A5}}(a) + H_{\text{A6}}(a) \right)$$

`DefaultFitnessEvaluator` populates `FitnessBreakdown.violationDetails()` with one `FitnessBreakdown.ViolationDetail(String constraintId, int count, Set<Long> requestIds)` per violated rule, in deterministic insertion order, such that the sum of all `count` values equals `hardViolations`:

| Constant in `DefaultFitnessEvaluator` | `constraintId` string | `requestIds` content |
| --- | --- | --- |
| `MISSING_OR_UNKNOWN_REFERENCE` | `"H-REF_MISSING_OR_UNKNOWN"` | Missing request IDs or request IDs referencing unknown doctor/room/request |
| `DOCTOR_COLLISION` | `"H-C1_DOCTOR_COLLISION"` | Both request IDs of each colliding pair on the same doctor |
| `ROOM_COLLISION` | `"H-C2_ROOM_COLLISION"` | Both request IDs of each colliding pair in the same room |
| `PATIENT_COLLISION` | `"H-C3_PATIENT_COLLISION"` | Both request IDs of each colliding pair for the same patient |
| `DOCTOR_SPECIALTY` | `"H-A1_DOCTOR_SPECIALTY"` | Request IDs assigned to a doctor with a different specialty |
| `DOCTOR_WORKING_HOURS` | `"H-A2_DOCTOR_WORKING_HOURS"` | Request IDs scheduled outside the assigned doctor's working hours |
| `DOCTOR_UNAVAILABILITY` | `"H-A3_DOCTOR_UNAVAILABILITY"` | Request IDs overlapping a doctor's unavailable period or break |
| `PATIENT_AVAILABILITY` | `"H-A4_PATIENT_AVAILABILITY"` | Request IDs scheduled outside the patient's availability windows |
| `APPOINTMENT_DURATION` | `"H-A5_APPOINTMENT_DURATION"` | Request IDs whose time slot duration differs from `durationMinutes` |
| `ROOM_EQUIPMENT` | `"H-A6_ROOM_EQUIPMENT"` | Request IDs assigned to a room missing required equipment |

## 4. Soft costs ($S$)

Soft costs quantify schedule quality among candidate schedules. All raw soft-cost terms are finite and non-negative ($\ge 0$). The total weighted soft cost is:

$$S = w_{\text{wait}} \cdot C_{\text{wait}} + w_{\text{idle}} \cdot C_{\text{idle}} + w_{\text{load}} \cdot C_{\text{load}}$$

with default weights $w_{\text{wait}} = 1.0$, $w_{\text{idle}} = 1.0$, $w_{\text{load}} = 1.0$ (all weights must be finite and $\ge 0$).

### 4.1 Urgent waiting cost ($C_{\text{wait}}$)

Each request $r$ carries an integer urgency factor $u_r = \max(0, r.\text{getUrgency}())$ on a standard 1–5 clinical scale, and a list of patient availability windows $r.\text{getAvailableSlots}()$:

| Urgency level (`urgency`) | Clinical category | Waiting cost multiplier ($u_r$) |
| :---: | --- | :---: |
| **1** | Routine / follow-up consultation | $1$ |
| **2** | Low priority | $2$ |
| **3** | Moderate priority | $3$ |
| **4** | High priority / semi-urgent | $4$ |
| **5** | Critical / immediate urgent consultation | $5$ |

Let $t_{\text{earliest}}(r)$ be the earliest start timestamp among $r.\text{getAvailableSlots}()$:

$$t_{\text{earliest}}(r) = \min_{p \in r.\text{getAvailableSlots}()} p.\text{getStart}()$$

For a scheduled appointment $a$ at slot $t = [t_{\text{start}}, t_{\text{end}})$, the waiting delay in 15-minute slot units is:

$$\text{delaySlots}(a) = \max\left(0.0,\; \frac{\text{ChronoUnit.MINUTES.between}(t_{\text{earliest}}(r), t_{\text{start}})}{15.0}\right)$$

*(If `r.getAvailableSlots()` is empty, $\text{delaySlots}(a) = 0.0$, as the missing availability is already penalized by hard rule **H-A4**).*

The total urgent waiting cost is:

$$C_{\text{wait}} = \sum_{a \in A} u_r \times \text{delaySlots}(a)$$

### 4.2 Doctor idle gaps cost ($C_{\text{idle}}$)

Idle gaps measure unproductive empty time between consecutive appointments inside the same working shift of a doctor, excluding mandatory unavailable periods (such as lunch breaks).

For each doctor $d \in \text{problem.getDoctors}()$ and each working shift $w \in d.\text{getWorkingHours}()$:

1. Collect all appointments assigned to doctor $d$ that lie within $w$ (`w.contains(a.getTimeSlot())`), sorted by `start` time ascending: $a_{(1)}, a_{(2)}, \dots, a_{(k)}$.
2. If $k < 2$, the shift contributes $0.0$ idle gaps.
3. For each consecutive pair $(a_{(j)}, a_{(j+1)})$ ($1 \le j < k$) where $t_{\text{end}, j} \le t_{\text{start}, j+1}$, define the gap interval $g_j = [t_{\text{end}, j}, t_{\text{start}, j+1})$.
4. Subtract the duration of any intersection between $g_j$ and the doctor's unavailable/break intervals $b \in d.\text{getUnavailableSlots}()$:
   $$\text{netIdleMinutes}(g_j) = \max\left(0,\; \text{minutes}(g_j) - \sum_{b \in d.\text{getUnavailableSlots}()} \text{overlapMinutes}(g_j, b)\right)$$
5. Express the net idle time in 15-minute slot units:
   $$C_{\text{idle}} = \sum_{d} \sum_{w} \sum_{j=1}^{k-1} \frac{\text{netIdleMinutes}(g_j)}{15.0}$$

### 4.3 Doctor workload imbalance cost ($C_{\text{load}}$)

Workload balance compares the utilization ratios of eligible doctors so that part-time and full-time doctors are compared fairly.

For each doctor $d \in \text{problem.getDoctors}()$:

1. **Net available capacity in minutes ($\text{availMinutes}(d)$):** total minutes across $d.\text{getWorkingHours}()$ minus the overlap minutes with $d.\text{getUnavailableSlots}()$.
2. **Eligible doctors ($D_{\text{eligible}}$):** doctors with $\text{availMinutes}(d) > 0$. (Doctors with zero available capacity are excluded to prevent division by zero).
3. **Assigned workload in minutes ($\text{assignedMinutes}(d)$):** sum of durations of appointments in $A$ assigned to doctor $d$.
4. **Utilization ratio ($r_d$):**
   $$r_d = \frac{\text{assignedMinutes}(d)}{\text{availMinutes}(d)}$$

If $|D_{\text{eligible}}| \le 1$, $C_{\text{load}} = 0.0$. Otherwise, let the mean utilization across eligible doctors be:

$$\bar{r} = \frac{1}{|D_{\text{eligible}}|} \sum_{d \in D_{\text{eligible}}} r_d$$

The workload imbalance cost (scaled to 15-minute slot units or dimensionless deviation sum) is the sum of absolute deviations from the mean:

$$C_{\text{load}} = \sum_{d \in D_{\text{eligible}}} |r_d - \bar{r}|$$

## 5. Lexicographic comparison, scalar energy $E$, and rescheduling mode

### 5.1 Lexicographic ordering (`FitnessBreakdown.isBetterThan`)

Candidate schedules are always compared lexicographically by `FitnessBreakdown(hardViolations, softCost)`:

1. Lower `hardViolations` ($H$) strictly wins.
2. When `hardViolations` are equal, lower `softCost` ($S$) wins.

### 5.2 Scalar energy $E = M \times H + S$ for Simulated Annealing

Algorithms such as Simulated Annealing require a single scalar objective $E$ to compute $\Delta E = E_{\text{candidate}} - E_{\text{current}}$ and the Metropolis acceptance probability $\exp(-\Delta E / T)$.

To guarantee that **no soft-cost improvement can ever offset a single hard-constraint violation**, the penalty multiplier $M$ must satisfy:

$$M > S_{\max}$$

where $S_{\max}$ is a strict upper bound on $S$ for the given `OptimizationProblem` and weights:

- Let $W_{\text{slots}}$ be the total span of the scheduling horizon in 15-minute slots (for a full 7-day week, $W_{\text{slots}} = 7 \times 24 \times 4 = 672$).
- Upper bound on waiting cost:
  $$C_{\text{wait},\max} = \sum_{r \in \text{requests}} \max(0, r.\text{getUrgency}()) \times W_{\text{slots}}$$
- Upper bound on idle gaps:
  $$C_{\text{idle},\max} = |\text{doctors}| \times W_{\text{slots}}$$
- Upper bound on workload imbalance:
  $$C_{\text{load},\max} = |\text{doctors}| \times W_{\text{slots}}$$
- Safe penalty multiplier:
  $$S_{\max} = w_{\text{wait}} C_{\text{wait},\max} + w_{\text{idle}} C_{\text{idle},\max} + w_{\text{load}} C_{\text{load},\max}$$
  $$M = \lfloor S_{\max} \rfloor + 1000.0$$

With $M > S_{\max}$, any schedule with $H = 0$ has $E = S < M \le M \cdot H' + S'$ for all $H' \ge 1$.

### 5.3 Dynamic rescheduling stability ($C_{\text{change}}$)

When rescheduling from an existing reference schedule $S_{\text{ref}}$ after an unexpected doctor absence or urgent request addition:

- Let $C_{\text{change}}$ be the count of previously existing requests $r \in S_{\text{ref}}$ whose assigned `(doctorId, roomId, timeSlot)` differs from their assignment in $S_{\text{ref}}$. Newly added urgent requests are not present in $S_{\text{ref}}$ and are not counted in $C_{\text{change}}$.
- Priority follows $(H, C_{\text{change}}, S)$: feasibility remains mandatory ($H$ minimized first), while $C_{\text{change}}$ is incorporated into the objective with a weight $w_{\text{change}}$ (or lexicographic tier $M_C > S_{\max}$) to perturb as few existing patients as possible.

## 6. Hand-computed reference fixtures (2 to 6 requests)

These baseline scenarios define the exact expected values for `HardConstraintsTest` and `SoftCostsTest`.

Assume a base Monday date `2026-11-16`:
- Doctor `D1` (Cardiology): working hours `08:00–12:00`, unavailable break `10:00–10:30` (net available = `210 min` = `14 slots`).
- Doctor `D2` (Cardiology): working hours `08:00–12:00`, no break (net available = `240 min` = `16 slots`).
- Doctor `D3` (Dermatology): working hours `08:00–12:00`, no break (net available = `240 min` = `16 slots`).
- Room `R1`: equipment `{"ECG", "ULTRASOUND"}`.
- Room `R2`: equipment `{"ECG"}` (missing `"ULTRASOUND"`).

| Fixture ID | Scenario description | Requests & Assignments | Expected $H$ | Violated rule(s) | Expected $S$ (default weights $1.0$) |
| --- | --- | --- | --- | --- | --- |
| **F01** | Valid two-request baseline | `Req1` (P1, Cardiology, 30m, urgency 2, avail `08:00–12:00`, `{"ECG"}`) $\rightarrow$ `(D1, R1, 08:00–08:30)`<br>`Req2` (P2, Cardiology, 30m, urgency 1, avail `08:00–12:00`, `{"ECG"}`) $\rightarrow$ `(D2, R2, 08:00–08:30)` | `0` | None | $C_{\text{wait}} = 0.0$<br>$C_{\text{idle}} = 0.0$<br>$r_{D1} = 30/210 = 1/7$, $r_{D2} = 30/240 = 1/8$, $\bar{r} = 15/112$<br>$C_{\text{load}} = \frac{1}{56} \approx 0.017857$ |
| **F02** | Adjacent appointments (no overlap) | `Req1` $\rightarrow$ `(D1, R1, 08:00–08:30)`<br>`Req2` $\rightarrow$ `(D1, R1, 08:30–09:00)` (only `D1` in problem) | `0` | None (`08:30` endpoint is shared, half-open intervals do not overlap) | $C_{\text{wait}} = 2 \times 0 + 1 \times 2 = 2.0$<br>$C_{\text{idle}} = 0.0$<br>$C_{\text{load}} = 0.0 \implies S = 2.0$ |
| **F03** | Double doctor collision | `Req1` $\rightarrow$ `(D1, R1, 08:00–08:30)`<br>`Req2` $\rightarrow$ `(D1, R2, 08:15–08:45)` | `1` | **H-C1** (1 unordered pair on `D1`; rooms `R1` and `R2` are distinct) | Computed normally alongside $H=1$ |
| **F04** | Triple doctor collision | `Req1`, `Req2`, `Req3` all assigned to `(D1, R1/R2/R3, 08:00–08:30)` | `3` | **H-C1** ($\binom{3}{2} = 3$ unordered pairs on `D1`) | — |
| **F05** | Double room collision | `Req1` $\rightarrow$ `(D1, R1, 08:00–08:30)`<br>`Req2` $\rightarrow$ `(D2, R1, 08:15–08:45)` | `1` | **H-C2** (1 unordered pair on `R1`; doctors `D1` and `D2` are distinct) | — |
| **F06** | Patientunavailable window | `Req1` (avail `09:00–12:00`) $\rightarrow$ `(D1, R1, 08:00–08:30)` | `1` | **H-A4** (outside patient availability) | — |
| **F07** | Wrong doctor specialty | `Req1` (Cardiology) $\rightarrow$ `(D3 [Dermatology], R1, 08:00–08:30)` | `1` | **H-A1** (specialty mismatch) | — |
| **F08** | Doctor break overlap | `Req1` (30m) $\rightarrow$ `(D1, R1, 09:45–10:15)` (overlaps `D1` break `10:00–10:30`) | `1` | **H-A3** (overlaps doctor unavailable slot) | — |
| **F09** | Missing room equipment | `Req1` (requires `{"ECG", "ULTRASOUND"}`) $\rightarrow$ `(D1, R2 [{"ECG"}], 08:00–08:30)` | `1` | **H-A6** (missing `"ULTRASOUND"`) | — |
| **F10** | Soft costs: wait + idle gap (break excluded) | Only `D1` (`08:00–12:00`, break `10:00–10:30`):<br>`Req1` (urgency 4, avail `08:00–12:00`, 30m) $\rightarrow$ `08:30–09:00` (delay = 30m = 2 slots)<br>`Req2` (urgency 1, avail `08:00–12:00`, 30m) $\rightarrow$ `11:00–11:30` (delay = 180m = 12 slots) | `0` | None | $C_{\text{wait}} = 4 \times 2 + 1 \times 12 = 20.0$<br>Gap `09:00–11:00` = 120m minus 30m break = 90m = $6.0$ slots $\implies C_{\text{idle}} = 6.0$<br>$C_{\text{load}} = 0.0$ (1 doctor) $\implies S = 26.0$ |
