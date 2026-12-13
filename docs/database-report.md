# Database report — one-page LaTeX section

The section below describes the actual implementation. Table names are exact; related tables are grouped to keep the report to one page. Copy the complete block into a `.tex` file, or copy its body into your report. It uses standard LaTeX packages and compact A4 formatting. A LaTeX compiler is not installed here, so the final page count should be checked in your report template.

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
\begin{center}\large\textbf{PostgreSQL Persistence and Data Integrity}\end{center}

\textbf{Purpose and architecture.}
Hospital data and saved timetables must survive application restarts.
The application uses PostgreSQL through JDBC. Business services depend on
\texttt{HospitalRepository}, \texttt{ScheduleRepository} and
\texttt{ExperimentRepository}; their JDBC implementations contain the SQL.
This separates scheduling logic from database access. Separate connection
profiles support local PostgreSQL and remote Supabase PostgreSQL, with SSL
for the remote profile.

\textbf{Main tables and relationships.}
All tables below belong to the \texttt{hospital} schema. Primary and foreign
keys link resources, requests, saved versions and experiment results.

{\fontsize{8.2}{9.2}\selectfont
\begin{tabularx}{\linewidth}{@{}>{\raggedright\arraybackslash}p{.35\linewidth} X@{}}
\textbf{Tables} & \textbf{Stored information and links} \\\hline
\texttt{hospital}, \texttt{department}, \texttt{specialty}
& Hospital identity and time zone; departments belong to a hospital,
and specialties belong to a department. \\
\texttt{doctor}, \texttt{doctor\_specialty}; \texttt{room}, \texttt{room\_type}, \texttt{equipment}, \texttt{room\_equipment}
& Doctors and rooms belong to departments. Link tables record each
doctor's qualifications and each room's equipment; room types classify rooms. \\
\texttt{patient}, \texttt{appointment\_request}
& Patient identity and contact details; each request links a patient to
a specialty, duration, urgency and any required room type. \\
\texttt{doctor\_availability}, \texttt{doctor\_absence}, \texttt{doctor\_break}; \texttt{patient\_availability}, \texttt{patient\_time\_preference}; \texttt{request\_availability}, \texttt{request\_equipment}
& Working periods, days off and breaks; patient availability and preferred
times; request-specific time windows and equipment requirements. \\
\texttt{schedule\_week}, \texttt{schedule}, \texttt{algorithm}
& A hospital week has saved timetable versions. Each version records its
algorithm, JSON parameters, seed, final fitness and candidate/confirmed/archived status. \\
\texttt{candidate\_assignment}, \texttt{confirmed\_appointment}
& Each saved assignment links a schedule and request to a doctor, room,
time interval and lock flag. Confirmed reservations reference exact saved assignments. \\
\texttt{schedule\_execution}, \texttt{schedule\_fitness\_history}, \texttt{schedule\_fitness\_detail}
& Execution time, iterations, evaluations and stop reason; recorded fitness
samples and constraint-violation details, all linked to a saved schedule. \\
\texttt{experiment}, \texttt{experiment\_instance}, \texttt{experiment\_run}
& Comparison settings and generated input datasets. Each run links an
experiment instance to a saved schedule execution and its results. \\
\end{tabularx}}

\textbf{Save, reload and confirm.}
Intermediate timetables explored by an optimizer stay in memory.
Saving stores its final best result as a candidate; loading restores that
version's assignments, locks, fitness and history. Candidates may contain
conflicts for review. Confirmation requires zero hard violations and
atomically replaces the week's previous confirmed reservations, archiving
the old version. A version check detects a competing confirmation.
Transactions roll back failed writes; JDBC batch inserts save assignments
and history efficiently. Repository operations include:
\begin{lstlisting}[language=Java]
ScheduleSnapshot.StoredResult saveResult(ScheduleSnapshot.RunMetadata metadata,
    OptimizationResult result, Set<Long> lockedRequestIds);
Optional<ScheduleSnapshot.StoredResult> loadResult(
    String scheduleCode, OptimizationProblem problem);
\end{lstlisting}

\textbf{Integrity and comparison history.}
Java validation gives immediate feedback and checks scheduling rules.
PostgreSQL additionally rejects overlapping confirmed reservations,
including competing writes. The \texttt{btree\_gist} extension supports
resource equality in GiST exclusion constraints; \texttt{\&\&} tests range
overlap. Half-open intervals permit adjacent appointments.
\begin{lstlisting}[language=SQL]
occupied_at tstzrange GENERATED ALWAYS AS
  (tstzrange(starts_at, ends_at, '[)')) STORED,
CONSTRAINT confirmed_doctor_no_overlap
  EXCLUDE USING gist (doctor_id WITH =, occupied_at WITH &&),
CONSTRAINT confirmed_room_no_overlap
  EXCLUDE USING gist (room_id WITH =, occupied_at WITH &&)
\end{lstlisting}
Experiment runs retain their seeds, configurations and fitness histories
for later comparison. SQL aggregates provide saved-run counts, means and
standard deviations; saved samples redraw past convergence curves.
Experiments do not confirm hospital appointments.

\textbf{Implementation files.}
\texttt{scheduler-persistence/src/main/resources/db/migration/} contains
\texttt{V001\_\_hospital.sql}, \texttt{V002\_\_schedules.sql} and
\texttt{V003\_\_experiments.sql}. Repository interfaces are in
\texttt{scheduler-core/.../repository/}; SQL implementations are
\texttt{HospitalRepositoryJdbc.java}, \texttt{ScheduleRepositoryJdbc.java}
and \texttt{ExperimentRepositoryJdbc.java} in
\texttt{scheduler-persistence/.../persistence/}.
\texttt{CoreModelMapper.java} maps stored assignments to the scheduling model.
\texttt{HospitalDataService.java} coordinates save/load/confirm;
\texttt{DatabaseConfig.java} and \texttt{DatabaseProfiles.java} configure connections.
\end{document}
```

Source locations (`...` in the report abbreviates `src/main/java/com/hospitalscheduler`):

- Schema: [V001 — hospital data](../scheduler-persistence/src/main/resources/db/migration/V001__hospital.sql), [V002 — schedules and integrity](../scheduler-persistence/src/main/resources/db/migration/V002__schedules.sql), [V003 — experiments](../scheduler-persistence/src/main/resources/db/migration/V003__experiments.sql).
- Interfaces: [HospitalRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/HospitalRepository.java), [ScheduleRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/ScheduleRepository.java), [ExperimentRepository](../scheduler-core/src/main/java/com/hospitalscheduler/repository/ExperimentRepository.java).
- JDBC: [HospitalRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/HospitalRepositoryJdbc.java), [ScheduleRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/ScheduleRepositoryJdbc.java), [ExperimentRepositoryJdbc](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/ExperimentRepositoryJdbc.java), [CoreModelMapper](../scheduler-persistence/src/main/java/com/hospitalscheduler/persistence/CoreModelMapper.java).
- Application: [HospitalDataService](../scheduler-app/src/main/java/com/hospitalscheduler/service/HospitalDataService.java), [DatabaseConfig](../scheduler-app/src/main/java/com/hospitalscheduler/service/DatabaseConfig.java), [DatabaseProfiles](../scheduler-app/src/main/java/com/hospitalscheduler/service/DatabaseProfiles.java).
- Database tests: [ScheduleRepositoryJdbcIT](../scheduler-persistence/src/test/java/com/hospitalscheduler/persistence/ScheduleRepositoryJdbcIT.java), [ExperimentRepositoryJdbcIT](../scheduler-persistence/src/test/java/com/hospitalscheduler/persistence/ExperimentRepositoryJdbcIT.java), [RealisticDatabaseAcceptance](../scheduler-app/src/test/java/com/hospitalscheduler/service/RealisticDatabaseAcceptance.java).
