# Database and optimization algorithms — one-page LaTeX section

The section below describes the actual database, Branch and Bound, and Tabu Search implementations. Related tables and implementation references are grouped to keep the report compact. Copy the complete block into a `.tex` file, or copy its body into your report. It uses compact A4 formatting intended for one page. A LaTeX compiler is not installed here, so check the final page count in your report template.

```latex
\documentclass[a4paper,10pt]{article}
\usepackage[margin=1.4cm]{geometry}
\usepackage[T1]{fontenc}
\usepackage{tabularx,array,listings}
\pagestyle{empty}
\setlength{\parindent}{0pt}
\setlength{\parskip}{3pt}
\renewcommand{\arraystretch}{1.03}
\lstset{basicstyle=\ttfamily\scriptsize,breaklines=true,
  aboveskip=3pt,belowskip=3pt,columns=fullflexible}
\begin{document}
\fontsize{9}{10.2}\selectfont
\begin{center}\large\textbf{Persistence, Branch and Bound, and Tabu Search}\end{center}

\textbf{Purpose and architecture.}
PostgreSQL stores hospital data and saved timetables across restarts.
Business services depend on
\texttt{HospitalRepository}, \texttt{ScheduleRepository} and
\texttt{ExperimentRepository}; JDBC implementations contain the SQL.
Separate connection profiles support local PostgreSQL and Supabase, with
SSL for remote connections.

\textbf{Main tables and relationships.}
Tables in the \texttt{hospital} schema are linked through primary and foreign keys.

{\fontsize{8.2}{9.2}\selectfont
\begin{tabularx}{\linewidth}{@{}>{\raggedright\arraybackslash}p{.35\linewidth} X@{}}
\textbf{Tables} & \textbf{Stored information and links} \\\hline
\texttt{hospital}, \texttt{department}, \texttt{specialty}
& Hospital identity and time zone; departments belong to a hospital,
specialties to a department. \\
\texttt{doctor}, \texttt{doctor\_specialty}; \texttt{room}, \texttt{room\_type}, \texttt{equipment}, \texttt{room\_equipment}
& Department resources, doctor qualifications, room types and equipment.
Link tables connect doctors to specialties and rooms to equipment. \\
\texttt{patient}, \texttt{appointment\_request}
& Patient details; requests link patients to a specialty, duration,
urgency and any required room type. \\
\texttt{doctor\_availability}, \texttt{doctor\_absence}, \texttt{doctor\_break}; \texttt{patient\_availability}, \texttt{patient\_time\_preference}; \texttt{request\_availability}, \texttt{request\_equipment}
& Doctor working periods, absences and breaks; patient availability and
preferences; request-specific windows and equipment requirements. \\
\texttt{schedule\_week}, \texttt{schedule}, \texttt{algorithm}
& Hospital weeks and timetable versions, with algorithm, JSON parameters,
seed, final fitness and candidate/confirmed/archived status. \\
\texttt{candidate\_assignment}, \texttt{confirmed\_appointment}
& Saved assignments link schedules and requests to doctors, rooms,
times and locks. Confirmed reservations reference exact saved assignments. \\
\texttt{schedule\_execution}, \texttt{schedule\_fitness\_history}, \texttt{schedule\_fitness\_detail}
& Execution times, counters and stop reason; fitness samples and
violation details, linked to a saved schedule. \\
\texttt{experiment}, \texttt{experiment\_instance}, \texttt{experiment\_run}
& Comparison settings and generated datasets. Each run links an
experiment instance to a saved schedule execution. \\
\end{tabularx}}

\textbf{Save, reload and confirm.}
Intermediate search timetables stay in memory. Saving stores the final best
result as a candidate; loading restores its assignments, locks, fitness and
history. Candidates may contain conflicts. Confirmation requires zero hard
violations and atomically replaces the week's reservations, archiving the
previous version. A version check detects competing confirmations.
Transactions roll back failures; batch inserts save assignments and history.
\begin{lstlisting}[language=Java]
ScheduleSnapshot.StoredResult saveResult(ScheduleSnapshot.RunMetadata metadata,
    OptimizationResult result, Set<Long> lockedRequestIds);
Optional<ScheduleSnapshot.StoredResult> loadResult(
    String scheduleCode, OptimizationProblem problem);
\end{lstlisting}

\textbf{Integrity and comparison history.}
Java checks scheduling rules and gives immediate feedback. PostgreSQL
also rejects overlapping confirmed reservations. With \texttt{btree\_gist},
GiST constraints combine resource equality with range overlap
(\texttt{\&\&}); half-open intervals allow adjacent appointments.
\begin{lstlisting}[language=SQL]
occupied_at tstzrange GENERATED ALWAYS AS
  (tstzrange(starts_at, ends_at, '[)')) STORED,
CONSTRAINT confirmed_doctor_no_overlap
  EXCLUDE USING gist (doctor_id WITH =, occupied_at WITH &&),
CONSTRAINT confirmed_room_no_overlap
  EXCLUDE USING gist (room_id WITH =, occupied_at WITH &&)
\end{lstlisting}
Experiments retain seeds, settings and fitness histories. SQL aggregates
provide counts, means and standard deviations; saved samples redraw curves.
These runs do not confirm hospital appointments.

\textbf{Branch and Bound.}
This exact method builds a timetable one request at a time, exploring valid
doctor, room and start-time choices on the 15-minute grid. It rejects
overlaps and prunes branches whose lower-bound cost cannot improve the best
feasible result. Locked appointments keep their assignments. A completed
search can certify the optimum on this grid; an interrupted search returns
the best result found without that guarantee. The application limits its
use to small instances of up to 15 requests because the search grows quickly.

\textbf{Tabu Search.}
Starting from the current timetable, this method considers moving or
swapping appointments and changing their doctor or room. It chooses the
best allowed neighbor, even when temporarily worse, while retaining the
best timetable found. A tabu list blocks reversing recent moves for a
configurable number of iterations to discourage cycles. Aspiration allows
a tabu move if it improves the best result; diversification explores other
moves after stagnation. Locks are preserved. It stops at the configured
limits and provides no proof of optimality. Both algorithms share the
\texttt{Optimizer} interface and fitness evaluator; their saved results
use the same repository and schedule tables.

\textbf{Implementation files.}
Schema: \texttt{V001\_\_hospital.sql}, \texttt{V002\_\_schedules.sql},
\texttt{V003\_\_experiments.sql} under \texttt{scheduler-persistence/.../db/migration/}.
SQL:
\texttt{HospitalRepositoryJdbc.java}, \texttt{ScheduleRepositoryJdbc.java}
and \texttt{ExperimentRepositoryJdbc.java}.
Integration: \texttt{CoreModelMapper.java}, \texttt{HospitalDataService.java},
\texttt{DatabaseConfig.java}, \texttt{DatabaseProfiles.java}.
Algorithms: \texttt{BranchAndBoundOptimizer.java} in
\texttt{optimization/branchandbound/}; \texttt{TabuSearchOptimizer.java},
\texttt{TabuList.java} and \texttt{TabuSearchConfig.java} in
\texttt{optimization/tabu/}, under \texttt{scheduler-optimizers}.
\end{document}
```

Source locations (`...` in the report abbreviates `src/main/java/com/hospitalscheduler`):

- Schema: [V001 — hospital data](../scheduler-persistence/src/main/resources/db/migration/V001__hospital.sql), [V002 — schedules and integrity](../scheduler-persistence/src/main/resources/db/migration/V002__schedules.sql), [V003 — experiments](../scheduler-persistence/src/main/resources/db/migration/V003__experiments.sql).
- Interfaces: [HospitalRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/HospitalRepository.java), [ScheduleRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/ScheduleRepository.java), [ExperimentRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/ExperimentRepository.java).
- JDBC: [HospitalRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/HospitalRepositoryJdbc.java), [ScheduleRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/ScheduleRepositoryJdbc.java), [ExperimentRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/ExperimentRepositoryJdbc.java), [CoreModelMapper](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/CoreModelMapper.java).
- Application: [HospitalDataService](../scheduler-app/src/main/java/com/hospitalscheduler/service/HospitalDataService.java), [DatabaseConfig](../scheduler-app/src/main/java/com/hospitalscheduler/service/DatabaseConfig.java), [DatabaseProfiles](../scheduler-app/src/main/java/com/hospitalscheduler/service/DatabaseProfiles.java).
- Database tests: [ScheduleRepositoryJdbcIT](../scheduler-persistence/src/test/java/com/hospitalscheduler/persistence/ScheduleRepositoryJdbcIT.java), [ExperimentRepositoryJdbcIT](../scheduler-persistence/src/test/java/com/hospitalscheduler/persistence/ExperimentRepositoryJdbcIT.java), [RealisticDatabaseAcceptance](../scheduler-app/src/test/java/com/hospitalscheduler/service/RealisticDatabaseAcceptance.java).
- Branch and Bound: [BranchAndBoundOptimizer](../scheduler-optimizers/src/main/java/com/hospitalscheduler/optimization/branchandbound/BranchAndBoundOptimizer.java), [AssignmentDomains](../scheduler-optimizers/src/main/java/com/hospitalscheduler/optimization/branchandbound/AssignmentDomains.java).
- Tabu Search: [TabuSearchOptimizer](../scheduler-optimizers/src/main/java/com/hospitalscheduler/optimization/tabu/TabuSearchOptimizer.java), [TabuList](../scheduler-optimizers/src/main/java/com/hospitalscheduler/optimization/tabu/TabuList.java), [TabuSearchConfig](../scheduler-optimizers/src/main/java/com/hospitalscheduler/optimization/tabu/TabuSearchConfig.java).
