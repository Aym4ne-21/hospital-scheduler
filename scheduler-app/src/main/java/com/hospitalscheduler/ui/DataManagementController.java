package com.hospitalscheduler.ui;

import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.HospitalWeek.*;
import com.hospitalscheduler.service.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * J1-YO & J2-YO — Youness : DataManagementController.
 * - 4 tables métier (Demandes, Médecins, Salles, Patients)
 * - Générateur d'instances reproductibles (0..150, seed, profils FAISABLE/EQUILIBRE/STRESS) avec traçabilité affichée
 * - Import / Export JSON versionné (schemaVersion = 1)
 * - Formulaire complet Création & Modification de patients/demandes avec choix d'horaires début/fin et validation lisible
 */
public final class DataManagementController {

    private static final DateTimeFormatter WIN_FMT = DateTimeFormatter.ofPattern("EEE dd/MM HH:mm", java.util.Locale.ENGLISH);
    private static final DateTimeFormatter HHMM_FMT = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ENGLISH);

    private final VBox rootNode = new VBox(14);
    private final HospitalDataService dataService;

    // 5 Tables métier
    private final TableView<Request> requestTable = new TableView<>();
    private final TableView<Department> departmentTable = new TableView<>();
    private final TableView<Doctor> doctorTable = new TableView<>();
    private final TableView<Room> roomTable = new TableView<>();
    private final TableView<Patient> patientTable = new TableView<>();

    // Formulaire Création / Modification — Demandes & Patients
    private final Label formTitleLabel = new Label("Add an appointment request");
    private final TextField patientNameField = new TextField();
    private final TextField patientEmailField = new TextField();
    private final ComboBox<String> specialtyCombo = new ComboBox<>();
    private final ComboBox<Integer> durationCombo = new ComboBox<>();
    private final ComboBox<Urgency> urgencyCombo = new ComboBox<>();
    private final ComboBox<String> equipmentCombo = new ComboBox<>();
    private final ComboBox<String> dayCombo = new ComboBox<>();
    private final ComboBox<String> startTimeCombo = new ComboBox<>();
    private final ComboBox<String> endTimeCombo = new ComboBox<>();
    private final TextArea preferredWindowsField = new TextArea();
    private final Button saveFormBtn = new Button("+ Add request");
    private final Button cancelEditBtn = new Button("Cancel edit");
    private final Label formErrorLabel = new Label();

    private String editingRequestCode = null;

    // Formulaire Départements
    private final TextField deptCodeField = new TextField();
    private final TextField deptNameField = new TextField();
    private final Label deptMsgLabel = new Label();

    // Formulaire Médecins (spécialités, horaires, pauses, jours off)
    private final TextField docCodeField = new TextField();
    private final TextField docNameField = new TextField();
    private final TextField docEmailField = new TextField();
    private final ComboBox<String> docDeptCombo = new ComboBox<>();
    private final FlowPane docSpecialtiesBox = new FlowPane(10, 6);
    private final Map<String, CheckBox> docSpecialtyChecks = new LinkedHashMap<>();
    private final Spinner<Integer> docStartHourSpinner = new Spinner<>(6, 20, 8);
    private final Spinner<Integer> docEndHourSpinner = new Spinner<>(7, 22, 18);
    private final CheckBox docHasBreakCheck = new CheckBox("Lunch break");
    private final Spinner<Integer> docBreakStartSpinner = new Spinner<>(10, 16, 12);
    private final Spinner<Integer> docBreakEndSpinner = new Spinner<>(11, 17, 13);
    private final List<CheckBox> docDayOffChecks = new ArrayList<>();
    private final Label docMsgLabel = new Label();

    // Formulaire Salles (type & équipements)
    private final TextField roomCodeField = new TextField();
    private final TextField roomNameField = new TextField();
    private final ComboBox<String> roomDeptCombo = new ComboBox<>();
    private final ComboBox<String> roomTypeCombo = new ComboBox<>();
    private final FlowPane roomEquipBox = new FlowPane(10, 6);
    private final Map<String, CheckBox> roomEquipChecks = new LinkedHashMap<>();
    private final Label roomMsgLabel = new Label();

    // Générateur & Traçabilité + Import/Export JSON
    private final Spinner<Integer> genSizeSpinner = new Spinner<>(0, 150, 15);
    private final TextField genSeedField = new TextField("42");
    private final ComboBox<InstanceGenerator.Profile> genProfileCombo = new ComboBox<>();
    private final Label generatorTraceLabel = new Label();

    public DataManagementController(HospitalDataService dataService) {
        this.dataService = dataService;
        buildUI();
        refreshDynamicCombos();
        dataService.addStateListener(() -> {
            if (javafx.application.Platform.isFxApplicationThread()) refreshDynamicCombos();
            else javafx.application.Platform.runLater(this::refreshDynamicCombos);
        });
    }

    public VBox getRoot() {
        return rootNode;
    }

    // [NOTE] Construit toute la page "Hospital data" : barre générateur/JSON, 4 onglets tableaux et formulaire vertical.
    private void buildUI() {
        rootNode.setPadding(new Insets(20, 26, 26, 26));
        rootNode.setSpacing(16);
        rootNode.setStyle("-fx-background-color: transparent;");

        VBox headerBox = new VBox(3);
        Label title = new Label("Hospital data");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("View and edit hospital resources and requests, or generate and import test data.");
        subtitle.getStyleClass().add("page-subtitle");
        headerBox.getChildren().addAll(title, subtitle);

        VBox generatorCard = buildGeneratorCard();

        VBox tablesCard = new VBox(10);
        tablesCard.getStyleClass().add("card");
        tablesCard.setPadding(new Insets(14, 16, 16, 16));

        TabPane tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.setPrefHeight(285);

        setupRequestTable();
        setupDepartmentTable();
        setupDoctorTable();
        setupRoomTable();
        setupPatientTable();

        tabs.getTabs().addAll(
                new Tab("Requests", requestTable),
                new Tab("Departments", departmentTable),
                new Tab("Doctors", doctorTable),
                new Tab("Rooms", roomTable),
                new Tab("Patients", patientTable)
        );
        tablesCard.getChildren().add(tabs);

        VBox editorCard = new VBox(10);
        editorCard.getStyleClass().add("card");
        editorCard.setPadding(new Insets(16, 18, 18, 18));

        TabPane editorTabs = new TabPane();
        editorTabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        editorTabs.getTabs().addAll(
                new Tab("Request and patient", buildRequestFormCard()),
                new Tab("Department", buildDepartmentFormCard()),
                new Tab("Doctor", buildDoctorFormCard()),
                new Tab("Room", buildRoomFormCard())
        );
        editorCard.getChildren().add(editorTabs);

        rootNode.getChildren().addAll(headerBox, generatorCard, tablesCard, editorCard);
    }

    // [NOTE] Construit la carte du générateur d'instances (taille, graine, profil), démo et boutons Export/Import JSON.
    private VBox buildGeneratorCard() {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(16, 18, 14, 18));

        Label genTitle = new Label("Test data and JSON import / export");
        genTitle.getStyleClass().add("card-title");

        genSizeSpinner.setEditable(true);
        genSizeSpinner.setPrefWidth(82);
        genSeedField.setPrefWidth(80);
        genProfileCombo.getItems().addAll(InstanceGenerator.Profile.values());
        genProfileCombo.setValue(InstanceGenerator.Profile.FAISABLE);

        Button generateBtn = new Button("Generate test data");
        generateBtn.getStyleClass().add("btn-primary");
        generateBtn.setOnAction(e -> handleGenerate());

        Button exportJsonBtn = new Button("Export JSON");
        exportJsonBtn.getStyleClass().add("btn-teal");
        exportJsonBtn.setOnAction(e -> handleExportJson());

        Button importJsonBtn = new Button("Import JSON");
        importJsonBtn.getStyleClass().add("btn-purple");
        importJsonBtn.setOnAction(e -> handleImportJson());

        FlowPane row = new FlowPane(10, 8);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getChildren().addAll(
                new Label("Request count:"), genSizeSpinner,
                new Label("Seed:"), genSeedField,
                new Label("Profile:"), genProfileCombo,
                generateBtn, exportJsonBtn, importJsonBtn
        );

        generatorTraceLabel.setWrapText(true);
        generatorTraceLabel.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #334155; -fx-background-color: #F8FAFC; -fx-border-color: #E2E8F0; -fx-border-radius: 5px; -fx-padding: 6 10; -fx-background-radius: 5px;");
        card.getChildren().addAll(genTitle, row, generatorTraceLabel);
        return card;
    }

    // [NOTE] Construit le formulaire vertical (création/modification d'une demande et de son patient) avec validation.
    private VBox buildRequestFormCard() {
        VBox card = new VBox(14);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(20, 24, 20, 24));
        formTitleLabel.getStyleClass().add("card-title");

        Label formSubtitle = new Label("Enter the details below to add or edit an appointment request.");
        formSubtitle.getStyleClass().add("page-subtitle");

        patientNameField.setPromptText("e.g. Youssef El Amrani");
        patientEmailField.setPromptText("e.g. y.elamrani@example.com (optional)");

        durationCombo.getItems().addAll(15, 30, 45, 60, 90, 120);
        durationCombo.setValue(30);

        urgencyCombo.getItems().addAll(Urgency.values());
        urgencyCombo.setValue(Urgency.ROUTINE);

        dayCombo.getItems().addAll("Monday", "Tuesday", "Wednesday", "Thursday", "Friday");
        dayCombo.setValue("Monday");

        // Créneaux de 15 min entre 08:00 et 18:00 (alignement D03)
        for (int mins = 8 * 60; mins <= 18 * 60; mins += 15) {
            String label = String.format("%02d:%02d", mins / 60, mins % 60);
            if (mins < 18 * 60) startTimeCombo.getItems().add(label);
            if (mins > 8 * 60) endTimeCombo.getItems().add(label);
        }
        startTimeCombo.setValue("08:00");
        endTimeCombo.setValue("18:00");

        preferredWindowsField.setPrefRowCount(2);
        preferredWindowsField.setPromptText("MONDAY 09:00 11:00 1\nTUESDAY 14:00 16:00 1");
        // Conteneur vertical : chaque champ l'un au-dessus de l'autre avec son libellé au-dessus de la case
        VBox fieldsStack = new VBox(12);
        fieldsStack.setMaxWidth(560);
        fieldsStack.getChildren().addAll(
                createLabeledField("Patient full name *", patientNameField),
                createLabeledField("Patient email (optional)", patientEmailField),
                createLabeledField("Medical specialty *", specialtyCombo),
                createLabeledField("Appointment duration (minutes) *", durationCombo),
                createLabeledField("Urgency *", urgencyCombo),
                createLabeledField("Required equipment", equipmentCombo),
                createLabeledField("Available day *", dayCombo),
                createLabeledField("Available from *", startTimeCombo),
                createLabeledField("Available until *", endTimeCombo),
                createLabeledField("Optional preferences: DAY start end weight (one per line)", preferredWindowsField)
        );

        saveFormBtn.getStyleClass().add("btn-success");
        saveFormBtn.setMinWidth(Region.USE_PREF_SIZE);
        saveFormBtn.setOnAction(e -> handleSaveForm());

        Button loadEditBtn = new Button("Edit selected");
        loadEditBtn.getStyleClass().add("btn-amber");
        loadEditBtn.setMinWidth(Region.USE_PREF_SIZE);
        loadEditBtn.setOnAction(e -> handleStartEdit());

        cancelEditBtn.getStyleClass().add("btn-soft");
        cancelEditBtn.setMinWidth(Region.USE_PREF_SIZE);
        cancelEditBtn.setVisible(false);
        cancelEditBtn.setManaged(false);
        cancelEditBtn.setOnAction(e -> exitEditMode());

        Button deleteBtn = new Button("Delete selected");
        deleteBtn.getStyleClass().add("btn-danger");
        deleteBtn.setMinWidth(Region.USE_PREF_SIZE);
        deleteBtn.setOnAction(e -> {
            Request sel = requestTable.getSelectionModel().getSelectedItem();
            if (sel != null) {
                if (sel.code().equals(editingRequestCode)) exitEditMode();
                dataService.removeRequest(sel);
            }
        });

        FlowPane actionsBar = new FlowPane(10, 8);
        actionsBar.setAlignment(Pos.CENTER_LEFT);
        actionsBar.setPadding(new Insets(6, 0, 0, 0));
        actionsBar.getChildren().addAll(saveFormBtn, loadEditBtn, cancelEditBtn, deleteBtn);

        formErrorLabel.setWrapText(true);
        formErrorLabel.setTextFill(Color.web("#DC2626"));
        formErrorLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12px;");

        card.getChildren().addAll(formTitleLabel, formSubtitle, fieldsStack, actionsBar, formErrorLabel);
        return card;
    }

    // [NOTE] Construit le formulaire CRUD pour créer, modifier ou supprimer un département.
    private VBox buildDepartmentFormCard() {
        VBox box = new VBox(12);
        box.setPadding(new Insets(16, 10, 10, 10));

        Label title = new Label("Add or edit a department");
        title.getStyleClass().add("card-title");

        deptCodeField.setPromptText("e.g. DEP-DERMA");
        deptNameField.setPromptText("e.g. Dermatology");

        VBox fields = new VBox(10);
        fields.setMaxWidth(520);
        fields.getChildren().addAll(
                createLabeledField("Department code *", deptCodeField),
                createLabeledField("Department name *", deptNameField)
        );

        Button saveBtn = new Button("Save department");
        saveBtn.getStyleClass().add("btn-success");
        saveBtn.setOnAction(e -> handleSaveDepartment());

        Button editBtn = new Button("Load selected");
        editBtn.getStyleClass().add("btn-amber");
        editBtn.setOnAction(e -> handleLoadDepartmentForEdit());

        Button deleteBtn = new Button("Delete selected");
        deleteBtn.getStyleClass().add("btn-danger");
        deleteBtn.setOnAction(e -> handleDeleteDepartment());

        FlowPane actions = new FlowPane(10, 8, saveBtn, editBtn, deleteBtn);
        deptMsgLabel.setWrapText(true);
        deptMsgLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12px;");

        box.getChildren().addAll(title, fields, actions, deptMsgLabel);
        return box;
    }

    // [NOTE] Construit le formulaire CRUD pour créer ou modifier un médecin (spécialités, horaires, pause, jours off).
    private VBox buildDoctorFormCard() {
        VBox box = new VBox(12);
        box.setPadding(new Insets(16, 10, 10, 10));

        Label title = new Label("Add or edit a doctor");
        title.getStyleClass().add("card-title");

        docCodeField.setPromptText("e.g. DOC-05");
        docNameField.setPromptText("e.g. Dr. Nadia Bennani");
        docEmailField.setPromptText("e.g. n.bennani@example.com (optional)");

        docStartHourSpinner.setPrefWidth(82);
        docEndHourSpinner.setPrefWidth(82);
        docBreakStartSpinner.setPrefWidth(82);
        docBreakEndSpinner.setPrefWidth(82);
        docHasBreakCheck.setSelected(true);

        HBox hoursRow = new HBox(10,
                new Label("Start hour:"), docStartHourSpinner,
                new Label("End hour:"), docEndHourSpinner);
        hoursRow.setAlignment(Pos.CENTER_LEFT);

        HBox breakRow = new HBox(10,
                docHasBreakCheck,
                new Label("From hour:"), docBreakStartSpinner,
                new Label("Until hour:"), docBreakEndSpinner);
        breakRow.setAlignment(Pos.CENTER_LEFT);

        FlowPane daysOffPane = new FlowPane(12, 6);
        docDayOffChecks.clear();
        String[] days = {"Monday", "Tuesday", "Wednesday", "Thursday", "Friday"};
        for (int i = 0; i < days.length; i++) {
            CheckBox cb = new CheckBox(days[i]);
            docDayOffChecks.add(cb);
            daysOffPane.getChildren().add(cb);
        }

        VBox fields = new VBox(10);
        fields.setMaxWidth(600);
        fields.getChildren().addAll(
                createLabeledField("Doctor code *", docCodeField),
                createLabeledField("Full name *", docNameField),
                createLabeledField("Email (optional)", docEmailField),
                createLabeledField("Department *", docDeptCombo),
                new VBox(5, createSectionLabel("Specialties *"), docSpecialtiesBox),
                new VBox(5, createSectionLabel("Working hours (Mon–Fri)"), hoursRow),
                new VBox(5, createSectionLabel("Daily break"), breakRow),
                new VBox(5, createSectionLabel("Days off (check unavailable days)"), daysOffPane)
        );

        Button saveBtn = new Button("Save doctor");
        saveBtn.getStyleClass().add("btn-success");
        saveBtn.setOnAction(e -> handleSaveDoctor());

        Button editBtn = new Button("Load selected");
        editBtn.getStyleClass().add("btn-amber");
        editBtn.setOnAction(e -> handleLoadDoctorForEdit());

        Button deleteBtn = new Button("Delete selected");
        deleteBtn.getStyleClass().add("btn-danger");
        deleteBtn.setOnAction(e -> handleDeleteDoctor());

        FlowPane actions = new FlowPane(10, 8, saveBtn, editBtn, deleteBtn);
        docMsgLabel.setWrapText(true);
        docMsgLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12px;");

        box.getChildren().addAll(title, fields, actions, docMsgLabel);
        return box;
    }

    // [NOTE] Construit le formulaire CRUD pour créer ou modifier une salle (département, type, équipements).
    private VBox buildRoomFormCard() {
        VBox box = new VBox(12);
        box.setPadding(new Insets(16, 10, 10, 10));

        Label title = new Label("Add or edit a room");
        title.getStyleClass().add("card-title");

        roomCodeField.setPromptText("e.g. ROOM-202");
        roomNameField.setPromptText("e.g. Room 202 - Consultation");

        VBox fields = new VBox(10);
        fields.setMaxWidth(560);
        fields.getChildren().addAll(
                createLabeledField("Room code *", roomCodeField),
                createLabeledField("Room name *", roomNameField),
                createLabeledField("Department *", roomDeptCombo),
                createLabeledField("Room type *", roomTypeCombo),
                new VBox(5, createSectionLabel("Available equipment"), roomEquipBox)
        );

        Button saveBtn = new Button("Save room");
        saveBtn.getStyleClass().add("btn-success");
        saveBtn.setOnAction(e -> handleSaveRoom());

        Button editBtn = new Button("Load selected");
        editBtn.getStyleClass().add("btn-amber");
        editBtn.setOnAction(e -> handleLoadRoomForEdit());

        Button deleteBtn = new Button("Delete selected");
        deleteBtn.getStyleClass().add("btn-danger");
        deleteBtn.setOnAction(e -> handleDeleteRoom());

        FlowPane actions = new FlowPane(10, 8, saveBtn, editBtn, deleteBtn);
        roomMsgLabel.setWrapText(true);
        roomMsgLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12px;");

        box.getChildren().addAll(title, fields, actions, roomMsgLabel);
        return box;
    }

    private Label createSectionLabel(String text) {
        Label lbl = new Label(text);
        lbl.getStyleClass().add("section-label");
        return lbl;
    }

    // [NOTE] Crée un bloc vertical contenant le nom du champ juste au-dessus de la case de saisie.
    private VBox createLabeledField(String labelText, Control inputControl) {
        Label lbl = new Label(labelText);
        lbl.getStyleClass().add("section-label");
        lbl.setMinWidth(Region.USE_PREF_SIZE);

        inputControl.setMaxWidth(Double.MAX_VALUE);
        inputControl.setPrefHeight(36);

        VBox fieldBox = new VBox(5, lbl, inputControl);
        fieldBox.setMaxWidth(Double.MAX_VALUE);
        return fieldBox;
    }

    // [NOTE] Configure les colonnes du tableau Demandes (avec badges colorés pour URGENT/PRIORITY/ROUTINE).
    @SuppressWarnings("unchecked")
    private void setupRequestTable() {
        TableColumn<Request, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(
                d.getValue().code() + (d.getValue().id() > 0 ? " (#" + d.getValue().id() + ")" : " (new)")));
        codeCol.setPrefWidth(120);

        TableColumn<Request, String> patCol = new TableColumn<>("Patient");
        patCol.setCellValueFactory(d -> {
            String pCode = d.getValue().patientCode();
            String displayName = pCode;
            for (Patient p : dataService.getPatients()) {
                if (p.code().equals(pCode)) {
                    displayName = p.displayName();
                    break;
                }
            }
            return new SimpleStringProperty(displayName);
        });
        patCol.setPrefWidth(155);

        TableColumn<Request, String> specCol = new TableColumn<>("Specialty");
        specCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().specialtyCode()));
        specCol.setPrefWidth(125);

        TableColumn<Request, String> durCol = new TableColumn<>("Duration");
        durCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().durationMinutes() + " min"));
        durCol.setPrefWidth(70);

        TableColumn<Request, String> urgCol = new TableColumn<>("Urgency");
        urgCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().urgency().name()));
        urgCol.setPrefWidth(95);
        urgCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    setText(null);
                    Label pill = new Label(item);
                    Urgency u = Urgency.valueOf(item);
                    if (u == Urgency.URGENT) {
                        pill.getStyleClass().add("badge-urgent");
                    } else if (u == Urgency.PRIORITY) {
                        pill.getStyleClass().add("badge-priority");
                    } else {
                        pill.getStyleClass().add("badge-routine");
                    }
                    setGraphic(pill);
                }
            }
        });

        TableColumn<Request, String> statusCol = new TableColumn<>("Status");
        statusCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().status().name()));
        statusCol.setPrefWidth(75);

        TableColumn<Request, String> eqCol = new TableColumn<>("Required equipment");
        eqCol.setCellValueFactory(d -> new SimpleStringProperty(
                d.getValue().equipment().isEmpty() ? "None" : formatEquipment(d.getValue().equipment(), false)));
        eqCol.setPrefWidth(130);

        TableColumn<Request, String> winCol = new TableColumn<>("Patient availability");
        winCol.setCellValueFactory(d -> new SimpleStringProperty(formatWindows(d.getValue().availability())));
        winCol.setPrefWidth(210);

        requestTable.getColumns().addAll(codeCol, patCol, specCol, durCol, urgCol, statusCol, eqCol, winCol);
    }

    @SuppressWarnings("unchecked")
    private void setupDepartmentTable() {
        TableColumn<Department, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().code() + " (#" + d.getValue().id() + ")"));
        codeCol.setPrefWidth(160);

        TableColumn<Department, String> nameCol = new TableColumn<>("Department name");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().name()));
        nameCol.setPrefWidth(320);

        departmentTable.getColumns().addAll(codeCol, nameCol);
    }

    @SuppressWarnings("unchecked")
    private void setupDoctorTable() {
        TableColumn<Doctor, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().code() + " (#" + d.getValue().id() + ")"));
        codeCol.setPrefWidth(110);

        TableColumn<Doctor, String> nameCol = new TableColumn<>("Doctor");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().displayName()));
        nameCol.setPrefWidth(160);

        TableColumn<Doctor, String> specCol = new TableColumn<>("Specialties");
        specCol.setCellValueFactory(d -> new SimpleStringProperty(String.join(", ", d.getValue().specialtyCodes())));
        specCol.setPrefWidth(150);

        TableColumn<Doctor, String> deptCol = new TableColumn<>("Department");
        deptCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().departmentCode()));
        deptCol.setPrefWidth(110);

        TableColumn<Doctor, String> availCol = new TableColumn<>("Working hours");
        availCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().availability().size() + " windows"));
        availCol.setPrefWidth(110);

        TableColumn<Doctor, String> unavailCol = new TableColumn<>("Breaks / absences");
        unavailCol.setCellValueFactory(d -> new SimpleStringProperty(
                d.getValue().breaks().size() + " breaks, " + d.getValue().absences().size() + " absences"));
        unavailCol.setPrefWidth(150);

        TableColumn<Doctor, String> emailCol = new TableColumn<>("Email");
        emailCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().email() == null ? "" : d.getValue().email()));
        emailCol.setPrefWidth(160);

        doctorTable.getColumns().addAll(codeCol, nameCol, specCol, deptCol, availCol, unavailCol, emailCol);
    }

    @SuppressWarnings("unchecked")
    private void setupRoomTable() {
        TableColumn<Room, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().code() + " (#" + d.getValue().id() + ")"));
        codeCol.setPrefWidth(120);

        TableColumn<Room, String> nameCol = new TableColumn<>("Room name");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().name()));
        nameCol.setPrefWidth(210);

        TableColumn<Room, String> deptCol = new TableColumn<>("Department");
        deptCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().departmentCode()));
        deptCol.setPrefWidth(120);

        TableColumn<Room, String> typeCol = new TableColumn<>("Type");
        typeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().roomTypeCode()));
        typeCol.setPrefWidth(100);

        TableColumn<Room, String> eqCol = new TableColumn<>("Available equipment");
        eqCol.setCellValueFactory(d -> new SimpleStringProperty(formatEquipment(d.getValue().equipment(), true)));
        eqCol.setPrefWidth(320);

        roomTable.getColumns().addAll(codeCol, nameCol, deptCol, typeCol, eqCol);
    }

    @SuppressWarnings("unchecked")
    private void setupPatientTable() {
        TableColumn<Patient, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().code() + " (#" + d.getValue().id() + ")"));
        codeCol.setPrefWidth(120);

        TableColumn<Patient, String> nameCol = new TableColumn<>("Patient");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().displayName()));
        nameCol.setPrefWidth(190);

        TableColumn<Patient, String> emailCol = new TableColumn<>("Email");
        emailCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().email() == null ? "" : d.getValue().email()));
        emailCol.setPrefWidth(190);

        TableColumn<Patient, String> winCol = new TableColumn<>("Weekly availability");
        winCol.setCellValueFactory(d -> new SimpleStringProperty(formatWindows(d.getValue().availability())));
        winCol.setPrefWidth(240);

        TableColumn<Patient, String> prefCol = new TableColumn<>("Preferences");
        prefCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().preferences().size() + " preferences"));
        prefCol.setPrefWidth(95);

        patientTable.getColumns().addAll(codeCol, nameCol, emailCol, winCol, prefCol);
    }

    private String formatEquipment(List<EquipmentQuantity> list, boolean parentheses) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            EquipmentQuantity e = list.get(i);
            if (parentheses) {
                sb.append(e.equipmentCode()).append(" (x").append(e.quantity()).append(")");
            } else {
                sb.append(e.equipmentCode()).append(" x").append(e.quantity());
            }
        }
        return sb.toString();
    }

    private String formatWindows(List<Window> windows) {
        if (windows == null || windows.isEmpty()) return "None (missing)";
        ZoneId zone = dataService.getCurrentWeek().hospital().timeZone();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < windows.size(); i++) {
            if (i > 0) sb.append(" ; ");
            Window w = windows.get(i);
            sb.append(LocalDateTime.ofInstant(w.startsAt(), zone).format(WIN_FMT))
                    .append("-")
                    .append(LocalDateTime.ofInstant(w.endsAt(), zone).toLocalTime());
        }
        return sb.toString();
    }

    // [NOTE] Recharge les 4 tableaux, la ligne de traçabilité dataset et les listes déroulantes dès que les données changent.
    private void refreshDynamicCombos() {
        HospitalWeek week = dataService.getCurrentWeek();
        if (week == null) return;

        requestTable.getItems().setAll(dataService.getRequests());
        departmentTable.getItems().setAll(dataService.getDepartments());
        doctorTable.getItems().setAll(dataService.getDoctors());
        roomTable.getItems().setAll(dataService.getRooms());
        patientTable.getItems().setAll(dataService.getPatients());

        // Informations du jeu de données actif
        HospitalWeekJsonCodec.DatasetMetadata meta = dataService.getLastDatasetMetadata();
        String friendlySource = meta.source();
        if ("InstanceGenerator".equals(friendlySource)) {
            friendlySource = "Generator";
        }
        String seedStr = meta.seed() == null ? "—" : String.valueOf(meta.seed());
        generatorTraceLabel.setText(String.format(
                "Active data: %s • %d requests • Seed: %s • Profile: %s",
                friendlySource, week.requests().size(), seedStr, switch (meta.profile()) { case "FAISABLE" -> "Feasible"; case "EQUILIBRE" -> "Balanced"; case "STRESS" -> "Stress"; default -> meta.profile(); }));

        String prevSpec = specialtyCombo.getValue();
        List<String> specCodes = new ArrayList<>();
        for (Specialty s : week.specialties()) {
            specCodes.add(s.code());
        }
        specialtyCombo.getItems().setAll(specCodes);
        if (prevSpec != null && specialtyCombo.getItems().contains(prevSpec)) {
            specialtyCombo.setValue(prevSpec);
        } else if (!specialtyCombo.getItems().isEmpty()) {
            specialtyCombo.setValue(specialtyCombo.getItems().get(0));
        }

        String prevEq = equipmentCombo.getValue();
        equipmentCombo.getItems().clear();
        equipmentCombo.getItems().add("(None)");
        for (Equipment eq : week.equipment()) {
            equipmentCombo.getItems().add(eq.code());
        }
        equipmentCombo.setValue(prevEq != null && equipmentCombo.getItems().contains(prevEq) ? prevEq : "(None)");

        // Synchronise les listes déroulantes et cases à cocher des formulaires Médecin / Salle
        List<String> deptCodes = new ArrayList<>();
        for (Department d : week.departments()) {
            deptCodes.add(d.code());
        }
        refreshComboItems(docDeptCombo, deptCodes);
        refreshComboItems(roomDeptCombo, deptCodes);

        List<String> roomTypeCodes = new ArrayList<>();
        for (RoomType rt : week.roomTypes()) {
            roomTypeCodes.add(rt.code());
        }
        refreshComboItems(roomTypeCombo, roomTypeCodes);

        // Cases à cocher Spécialités (Médecin)
        List<String> prevCheckedSpecs = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : docSpecialtyChecks.entrySet()) {
            if (entry.getValue().isSelected()) prevCheckedSpecs.add(entry.getKey());
        }
        docSpecialtiesBox.getChildren().clear();
        docSpecialtyChecks.clear();
        for (Specialty s : week.specialties()) {
            CheckBox cb = new CheckBox(s.code());
            if (prevCheckedSpecs.contains(s.code())) cb.setSelected(true);
            docSpecialtyChecks.put(s.code(), cb);
            docSpecialtiesBox.getChildren().add(cb);
        }

        // Cases à cocher Équipements (Salle)
        List<String> prevCheckedEquip = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : roomEquipChecks.entrySet()) {
            if (entry.getValue().isSelected()) prevCheckedEquip.add(entry.getKey());
        }
        roomEquipBox.getChildren().clear();
        roomEquipChecks.clear();
        for (Equipment eq : week.equipment()) {
            CheckBox cb = new CheckBox(eq.code());
            if (prevCheckedEquip.contains(eq.code())) cb.setSelected(true);
            roomEquipChecks.put(eq.code(), cb);
            roomEquipBox.getChildren().add(cb);
        }
    }

    private void refreshComboItems(ComboBox<String> combo, List<String> items) {
        String prev = combo.getValue();
        combo.getItems().setAll(items);
        if (prev != null && combo.getItems().contains(prev)) {
            combo.setValue(prev);
        } else if (!combo.getItems().isEmpty()) {
            combo.setValue(combo.getItems().get(0));
        }
    }

    // [NOTE] Pré-remplit le formulaire avec la demande sélectionnée dans le tableau pour passer en mode Édition.
    private void handleStartEdit() {
        Request sel = requestTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setFormMessage("Select a request in the table to edit it.", true);
            return;
        }
        editingRequestCode = sel.code();
        Patient pat = null;
        for (Patient p : dataService.getPatients()) {
            if (p.code().equals(sel.patientCode())) {
                pat = p;
                break;
            }
        }

        patientNameField.setText(pat != null ? pat.displayName() : sel.patientCode());
        patientEmailField.setText(pat != null && pat.email() != null ? pat.email() : "");
        specialtyCombo.setValue(sel.specialtyCode());
        durationCombo.setValue(sel.durationMinutes());
        urgencyCombo.setValue(sel.urgency());
        equipmentCombo.setValue(sel.equipment().isEmpty() ? "(None)" : sel.equipment().get(0).equipmentCode());

        if (!sel.availability().isEmpty()) {
            ZoneId zone = dataService.getCurrentWeek().hospital().timeZone();
            Window w = sel.availability().get(0);
            LocalDateTime s = LocalDateTime.ofInstant(w.startsAt(), zone);
            LocalDateTime e = LocalDateTime.ofInstant(w.endsAt(), zone);
            int dayIdx = (int) Math.max(0, Math.min(4, ChronoUnit.DAYS.between(dataService.getCurrentWeek().startsOn(), s.toLocalDate())));
            dayCombo.getSelectionModel().select(dayIdx);
            String sStr = s.toLocalTime().format(HHMM_FMT);
            String eStr = e.toLocalTime().format(HHMM_FMT);
            if (startTimeCombo.getItems().contains(sStr)) startTimeCombo.setValue(sStr);
            if (endTimeCombo.getItems().contains(eStr)) endTimeCombo.setValue(eStr);
        }

        preferredWindowsField.setText(pat == null ? "" : pat.preferences().stream()
                .map(p -> p.weekday() + " " + p.startsAt() + " " + p.endsAt() + " " + p.weight())
                .collect(java.util.stream.Collectors.joining("\n")));
        formTitleLabel.setText("Edit request " + sel.code() + " (patient " + sel.patientCode() + ") :");
        saveFormBtn.setText("Save changes");
        saveFormBtn.getStyleClass().removeAll("btn-success", "btn-primary");
        saveFormBtn.getStyleClass().add("btn-primary");
        cancelEditBtn.setVisible(true);
        cancelEditBtn.setManaged(true);
        setFormMessage("Editing " + sel.code() + ".", false);
    }

    private void exitEditMode() {
        editingRequestCode = null;
        preferredWindowsField.clear();
        patientNameField.clear();
        patientEmailField.clear();
        formTitleLabel.setText("Add an appointment request:");
        saveFormBtn.setText("+ Add request");
        saveFormBtn.getStyleClass().removeAll("btn-success", "btn-primary");
        saveFormBtn.getStyleClass().add("btn-success");
        cancelEditBtn.setVisible(false);
        cancelEditBtn.setManaged(false);
        formErrorLabel.setText("");
    }

    // [NOTE] Valide les champs saisis et appelle HospitalDataService pour créer ou modifier la demande.
    private void handleSaveForm() {
        String name = patientNameField.getText().trim();
        String spec = specialtyCombo.getValue();
        int dur = durationCombo.getValue() != null ? durationCombo.getValue() : 30;
        int dayIndex = Math.max(0, dayCombo.getSelectionModel().getSelectedIndex());
        LocalTime startTime = LocalTime.parse(startTimeCombo.getValue());
        LocalTime endTime = LocalTime.parse(endTimeCombo.getValue());

        if (!startTime.isBefore(endTime)) {
            setFormMessage("Invalid availability: start time (" + startTime + ") must be before end time (" + endTime + ").", true);
            return;
        }

        HospitalWeek week = dataService.getCurrentWeek();
        Window win = DemoInstanceFactory.windowOf(
                week.startsOn(), dayIndex,
                startTime.getHour(), startTime.getMinute(),
                endTime.getHour(), endTime.getMinute(),
                week.hospital().timeZone());
        String eq = "(None)".equals(equipmentCombo.getValue()) ? null : equipmentCombo.getValue();

        try {
            List<Preference> preferences = parsePreferences(preferredWindowsField.getText());
            if (editingRequestCode == null) {
                dataService.addRequestWithPatient(
                        name, patientEmailField.getText().trim(), spec, null,
                        dur, urgencyCombo.getValue(), win, eq, preferences);
                exitEditMode();
                setFormMessage("Request added.", false);
            } else {
                String code = editingRequestCode;
                dataService.updateRequestAndPatient(
                        code, name, patientEmailField.getText().trim(), spec,
                        dur, urgencyCombo.getValue(), win, eq, preferences);
                exitEditMode();
                setFormMessage("Request " + code + " updated.", false);
            }
        } catch (RuntimeException ex) {
            setFormMessage("Validation error: " + ex.getMessage(), true);
        }
    }

    public static List<Preference> parsePreferences(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<Preference> preferences = new ArrayList<>();
        for (String line : text.strip().split("\\R")) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length != 4) throw new IllegalArgumentException("Preference format: DAY HH:mm HH:mm weight.");
            preferences.add(new Preference(java.time.DayOfWeek.valueOf(fields[0].toUpperCase(java.util.Locale.ROOT)),
                    LocalTime.parse(fields[1]), LocalTime.parse(fields[2]), Integer.parseInt(fields[3])));
        }
        return List.copyOf(preferences);
    }

    // [NOTE] Lance InstanceGenerator avec la taille, la graine et le profil saisis dans l'interface.
    private void handleGenerate() {
        int size = genSizeSpinner.getValue();
        long seed;
        try {
            seed = Long.parseLong(genSeedField.getText().trim());
        } catch (NumberFormatException e) {
            setFormMessage("Random seed must be a valid whole number.", true);
            return;
        }
        exitEditMode();
        dataService.generateInstance(size, seed, genProfileCombo.getValue());
        setFormMessage("Generated test data (" + size + " requests, seed " + seed + ", profile " + genProfileCombo.getValue() + ").", false);
    }

    // [NOTE] Ouvre un FileChooser pour sauvegarder la semaine courante en JSON sur le PC.
    private void handleExportJson() {
        FileChooser chooser = createJsonFileChooser("Export week (JSON)");
        chooser.setInitialFileName("hospital-week-" + dataService.getCurrentWeek().startsOn() + ".json");
        File file = chooser.showSaveDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            dataService.exportCurrentWeekToJson(file.toPath());
            setFormMessage("JSON exported: " + file.getName(), false);
        } catch (Exception ex) {
            setFormMessage("Could not export JSON: " + ex.getMessage(), true);
        }
    }

    // [NOTE] Ouvre un FileChooser pour importer un fichier JSON dans l'application.
    private void handleImportJson() {
        FileChooser chooser = createJsonFileChooser("Import week (JSON)");
        File file = chooser.showOpenDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            exitEditMode();
            HospitalWeekJsonCodec.VersionedDataset loaded = dataService.importWeekFromJson(file.toPath());
            setFormMessage("JSON imported (" + loaded.week().requests().size() + " requests).", false);
        } catch (Exception ex) {
            setFormMessage("Could not import JSON: " + ex.getMessage(), true);
        }
    }

    private FileChooser createJsonFileChooser(String title) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON files (*.json)", "*.json"));
        Path datasetsDir = Path.of("datasets");
        if (Files.isDirectory(datasetsDir)) {
            chooser.setInitialDirectory(datasetsDir.toFile());
        }
        return chooser;
    }

    private void setFormMessage(String msg, boolean isError) {
        formErrorLabel.setText(msg);
        formErrorLabel.setTextFill(isError ? Color.web("#DC2626") : Color.web("#059669"));
    }

    private void setTargetMessage(Label lbl, String msg, boolean isError) {
        lbl.setText(msg);
        lbl.setTextFill(isError ? Color.web("#DC2626") : Color.web("#059669"));
    }

    // ==================== HANDLERS CRUD DÉPARTEMENTS / MÉDECINS / SALLES ====================

    private void handleSaveDepartment() {
        try {
            dataService.saveDepartment(deptCodeField.getText(), deptNameField.getText());
            setTargetMessage(deptMsgLabel, "Department saved.", false);
            deptCodeField.clear();
            deptNameField.clear();
        } catch (RuntimeException ex) {
            setTargetMessage(deptMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }

    private void handleLoadDepartmentForEdit() {
        Department sel = departmentTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(deptMsgLabel, "Select a department in the Departments tab.", true);
            return;
        }
        deptCodeField.setText(sel.code());
        deptNameField.setText(sel.name());
        setTargetMessage(deptMsgLabel, "Department " + sel.code() + " loaded for editing.", false);
    }

    private void handleDeleteDepartment() {
        Department sel = departmentTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(deptMsgLabel, "Select a department to delete.", true);
            return;
        }
        try {
            dataService.removeDepartment(sel.code());
            setTargetMessage(deptMsgLabel, "Department " + sel.code() + " deleted.", false);
        } catch (RuntimeException ex) {
            setTargetMessage(deptMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }

    private void handleSaveDoctor() {
        List<String> selectedSpecs = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : docSpecialtyChecks.entrySet()) {
            if (entry.getValue().isSelected()) selectedSpecs.add(entry.getKey());
        }
        List<Integer> daysOff = new ArrayList<>();
        for (int i = 0; i < docDayOffChecks.size(); i++) {
            if (docDayOffChecks.get(i).isSelected()) daysOff.add(i);
        }
        Integer breakStart = docHasBreakCheck.isSelected() ? docBreakStartSpinner.getValue() : null;
        Integer breakEnd = docHasBreakCheck.isSelected() ? docBreakEndSpinner.getValue() : null;
        try {
            dataService.saveDoctor(
                    docCodeField.getText(),
                    docNameField.getText(),
                    docEmailField.getText(),
                    docDeptCombo.getValue(),
                    selectedSpecs,
                    docStartHourSpinner.getValue(),
                    docEndHourSpinner.getValue(),
                    breakStart,
                    breakEnd,
                    daysOff);
            setTargetMessage(docMsgLabel, "Doctor saved.", false);
        } catch (RuntimeException ex) {
            setTargetMessage(docMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }

    private void handleLoadDoctorForEdit() {
        Doctor sel = doctorTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(docMsgLabel, "Select a doctor in the Doctors tab.", true);
            return;
        }
        docCodeField.setText(sel.code());
        docNameField.setText(sel.displayName());
        docEmailField.setText(sel.email() != null ? sel.email() : "");
        docDeptCombo.setValue(sel.departmentCode());
        for (Map.Entry<String, CheckBox> entry : docSpecialtyChecks.entrySet()) {
            entry.getValue().setSelected(sel.specialtyCodes().contains(entry.getKey()));
        }
        ZoneId zone = dataService.getCurrentWeek().hospital().timeZone();
        if (!sel.availability().isEmpty()) {
            Window first = sel.availability().get(0);
            int sH = LocalDateTime.ofInstant(first.startsAt(), zone).getHour();
            int eH = LocalDateTime.ofInstant(first.endsAt(), zone).getHour();
            docStartHourSpinner.getValueFactory().setValue(sH);
            docEndHourSpinner.getValueFactory().setValue(eH);
        }
        docHasBreakCheck.setSelected(!sel.breaks().isEmpty());
        if (!sel.breaks().isEmpty()) {
            Window b = sel.breaks().get(0).window();
            docBreakStartSpinner.getValueFactory().setValue(LocalDateTime.ofInstant(b.startsAt(), zone).getHour());
            docBreakEndSpinner.getValueFactory().setValue(LocalDateTime.ofInstant(b.endsAt(), zone).getHour());
        }
        for (CheckBox cb : docDayOffChecks) cb.setSelected(false);
        for (Absence abs : sel.absences()) {
            LocalDateTime start = LocalDateTime.ofInstant(abs.window().startsAt(), zone);
            int idx = (int) ChronoUnit.DAYS.between(dataService.getCurrentWeek().startsOn(), start.toLocalDate());
            if (idx >= 0 && idx < docDayOffChecks.size()) {
                docDayOffChecks.get(idx).setSelected(true);
            }
        }
        setTargetMessage(docMsgLabel, "Doctor " + sel.displayName() + " loaded for editing.", false);
    }

    private void handleDeleteDoctor() {
        Doctor sel = doctorTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(docMsgLabel, "Select a doctor to delete.", true);
            return;
        }
        try {
            dataService.removeDoctor(sel.code());
            setTargetMessage(docMsgLabel, "Doctor " + sel.displayName() + " deleted.", false);
        } catch (RuntimeException ex) {
            setTargetMessage(docMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }

    private void handleSaveRoom() {
        List<EquipmentQuantity> equipList = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : roomEquipChecks.entrySet()) {
            if (entry.getValue().isSelected()) {
                equipList.add(new EquipmentQuantity(entry.getKey(), 1));
            }
        }
        try {
            dataService.saveRoom(
                    roomCodeField.getText(),
                    roomNameField.getText(),
                    roomDeptCombo.getValue(),
                    roomTypeCombo.getValue(),
                    equipList);
            setTargetMessage(roomMsgLabel, "Room saved.", false);
        } catch (RuntimeException ex) {
            setTargetMessage(roomMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }

    private void handleLoadRoomForEdit() {
        Room sel = roomTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(roomMsgLabel, "Select a room in the Rooms tab.", true);
            return;
        }
        roomCodeField.setText(sel.code());
        roomNameField.setText(sel.name());
        roomDeptCombo.setValue(sel.departmentCode());
        roomTypeCombo.setValue(sel.roomTypeCode());
        for (CheckBox cb : roomEquipChecks.values()) cb.setSelected(false);
        for (EquipmentQuantity eq : sel.equipment()) {
            CheckBox cb = roomEquipChecks.get(eq.equipmentCode());
            if (cb != null) cb.setSelected(true);
        }
        setTargetMessage(roomMsgLabel, "Room " + sel.name() + " loaded for editing.", false);
    }

    private void handleDeleteRoom() {
        Room sel = roomTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setTargetMessage(roomMsgLabel, "Select a room to delete.", true);
            return;
        }
        try {
            dataService.removeRoom(sel.code());
            setTargetMessage(roomMsgLabel, "Room " + sel.name() + " deleted.", false);
        } catch (RuntimeException ex) {
            setTargetMessage(roomMsgLabel, "Error: " + ex.getMessage(), true);
        }
    }
}
