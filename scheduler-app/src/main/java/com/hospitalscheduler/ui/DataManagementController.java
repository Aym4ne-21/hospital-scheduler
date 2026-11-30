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
import java.util.List;

/**
 * J1-YO & J2-YO — Youness : DataManagementController.
 * - 4 tables métier (Demandes, Médecins, Salles, Patients)
 * - Générateur d'instances reproductibles (0..150, seed, profils FAISABLE/EQUILIBRE/STRESS) avec traçabilité affichée
 * - Import / Export JSON versionné (schemaVersion = 1)
 * - Formulaire complet Création & Modification de patients/demandes avec choix d'horaires début/fin et validation lisible
 */
public final class DataManagementController {

    private static final DateTimeFormatter WIN_FMT = DateTimeFormatter.ofPattern("EEE dd/MM HH:mm");
    private static final DateTimeFormatter HHMM_FMT = DateTimeFormatter.ofPattern("HH:mm");

    private final VBox rootNode = new VBox(14);
    private final HospitalDataService dataService;

    // 4 Tables métier
    private final TableView<Request> requestTable = new TableView<>();
    private final TableView<Doctor> doctorTable = new TableView<>();
    private final TableView<Room> roomTable = new TableView<>();
    private final TableView<Patient> patientTable = new TableView<>();

    // Formulaire Création / Modification
    private final Label formTitleLabel = new Label("Ajouter une Demande de Consultation");
    private final TextField patientNameField = new TextField();
    private final TextField patientEmailField = new TextField();
    private final ComboBox<String> specialtyCombo = new ComboBox<>();
    private final ComboBox<Integer> durationCombo = new ComboBox<>();
    private final ComboBox<Urgency> urgencyCombo = new ComboBox<>();
    private final ComboBox<String> equipmentCombo = new ComboBox<>();
    private final ComboBox<String> dayCombo = new ComboBox<>();
    private final ComboBox<String> startTimeCombo = new ComboBox<>();
    private final ComboBox<String> endTimeCombo = new ComboBox<>();
    private final Button saveFormBtn = new Button("+ Ajouter Demande");
    private final Button cancelEditBtn = new Button("Annuler Édition");
    private final Label formErrorLabel = new Label();

    private String editingRequestCode = null;

    // Générateur & Traçabilité + Import/Export JSON
    private final Spinner<Integer> genSizeSpinner = new Spinner<>(0, 150, 15);
    private final TextField genSeedField = new TextField("42");
    private final ComboBox<InstanceGenerator.Profile> genProfileCombo = new ComboBox<>();
    private final Label generatorTraceLabel = new Label();

    public DataManagementController(HospitalDataService dataService) {
        this.dataService = dataService;
        buildUI();
        refreshDynamicCombos();
        dataService.addStateListener(this::refreshDynamicCombos);
    }

    public VBox getRoot() {
        return rootNode;
    }

    // [NOTE] Construit toute la page "Données & Demandes" : barre générateur/JSON, 4 onglets tableaux et formulaire vertical.
    private void buildUI() {
        rootNode.setPadding(new Insets(20, 26, 26, 26));
        rootNode.setSpacing(16);
        rootNode.setStyle("-fx-background-color: transparent;");

        VBox headerBox = new VBox(3);
        Label title = new Label("Gestion des Données Hospitalières");
        title.getStyleClass().add("page-title");
        Label subtitle = new Label("Tables synchronisées avec HospitalWeek, import/export JSON v1, formulaires création/édition et générateur tracé.");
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
        setupDoctorTable();
        setupRoomTable();
        setupPatientTable();

        tabs.getTabs().addAll(
                new Tab("Demandes", requestTable),
                new Tab("Médecins", doctorTable),
                new Tab("Salles", roomTable),
                new Tab("Patients", patientTable)
        );
        tablesCard.getChildren().add(tabs);

        VBox formCard = buildRequestFormCard();

        rootNode.getChildren().addAll(headerBox, generatorCard, tablesCard, formCard);
    }

    // [NOTE] Construit la carte du générateur d'instances (taille, graine, profil), démo et boutons Export/Import JSON.
    private VBox buildGeneratorCard() {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(16, 18, 14, 18));

        Label genTitle = new Label("Générateur d'Instance Reproductible (0..150) & Import / Export JSON v1");
        genTitle.getStyleClass().add("card-title");

        genSizeSpinner.setEditable(true);
        genSizeSpinner.setPrefWidth(82);
        genSeedField.setPrefWidth(80);
        genProfileCombo.getItems().addAll(InstanceGenerator.Profile.values());
        genProfileCombo.setValue(InstanceGenerator.Profile.FAISABLE);

        Button generateBtn = new Button("Générer Instance");
        generateBtn.getStyleClass().add("btn-primary");
        generateBtn.setOnAction(e -> handleGenerate());

        Button resetDemoBtn = new Button("Démo (6)");
        resetDemoBtn.getStyleClass().add("btn-soft");
        resetDemoBtn.setOnAction(e -> {
            exitEditMode();
            dataService.loadDemoDataset(dataService.getCurrentWeek().startsOn());
        });

        Button exportJsonBtn = new Button("Exporter JSON");
        exportJsonBtn.getStyleClass().add("btn-teal");
        exportJsonBtn.setOnAction(e -> handleExportJson());

        Button importJsonBtn = new Button("Importer JSON");
        importJsonBtn.getStyleClass().add("btn-purple");
        importJsonBtn.setOnAction(e -> handleImportJson());

        FlowPane row = new FlowPane(10, 8);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getChildren().addAll(
                new Label("Taille :"), genSizeSpinner,
                new Label("Graine :"), genSeedField,
                new Label("Profil :"), genProfileCombo,
                generateBtn, resetDemoBtn, exportJsonBtn, importJsonBtn
        );

        generatorTraceLabel.setWrapText(true);
        generatorTraceLabel.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #0B63F6; -fx-background-color: #EFF6FF; -fx-padding: 6 12; -fx-background-radius: 8px; -fx-font-weight: bold;");
        card.getChildren().addAll(genTitle, row, generatorTraceLabel);
        return card;
    }

    // [NOTE] Construit le formulaire vertical (création/modification d'une demande et de son patient) avec validation.
    private VBox buildRequestFormCard() {
        VBox card = new VBox(14);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(20, 24, 20, 24));
        formTitleLabel.getStyleClass().add("card-title");

        Label formSubtitle = new Label("Renseignez les informations ci-dessous pour créer ou modifier une demande de consultation.");
        formSubtitle.getStyleClass().add("page-subtitle");

        patientNameField.setPromptText("Ex : Youssef El Amrani");
        patientEmailField.setPromptText("Ex : y.elamrani@email.ma (optionnel)");

        durationCombo.getItems().addAll(15, 30, 45, 60, 90, 120);
        durationCombo.setValue(30);

        urgencyCombo.getItems().addAll(Urgency.values());
        urgencyCombo.setValue(Urgency.ROUTINE);

        dayCombo.getItems().addAll("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi");
        dayCombo.setValue("Lundi");

        // Créneaux de 15 min entre 08:00 et 18:00 (alignement D03)
        for (int mins = 8 * 60; mins <= 18 * 60; mins += 15) {
            String label = String.format("%02d:%02d", mins / 60, mins % 60);
            if (mins < 18 * 60) startTimeCombo.getItems().add(label);
            if (mins > 8 * 60) endTimeCombo.getItems().add(label);
        }
        startTimeCombo.setValue("08:00");
        endTimeCombo.setValue("18:00");

        // Conteneur vertical : chaque champ l'un au-dessus de l'autre avec son libellé au-dessus de la case
        VBox fieldsStack = new VBox(12);
        fieldsStack.setMaxWidth(560);
        fieldsStack.getChildren().addAll(
                createLabeledField("Nom complet du patient *", patientNameField),
                createLabeledField("Email du patient (optionnel)", patientEmailField),
                createLabeledField("Spécialité médicale *", specialtyCombo),
                createLabeledField("Durée de consultation (minutes) *", durationCombo),
                createLabeledField("Niveau d'urgence *", urgencyCombo),
                createLabeledField("Équipement requis", equipmentCombo),
                createLabeledField("Jour de disponibilité *", dayCombo),
                createLabeledField("Heure de début (De) *", startTimeCombo),
                createLabeledField("Heure de fin (À) *", endTimeCombo)
        );

        saveFormBtn.getStyleClass().add("btn-success");
        saveFormBtn.setMinWidth(Region.USE_PREF_SIZE);
        saveFormBtn.setOnAction(e -> handleSaveForm());

        Button loadEditBtn = new Button("Modifier Sélection");
        loadEditBtn.getStyleClass().add("btn-amber");
        loadEditBtn.setMinWidth(Region.USE_PREF_SIZE);
        loadEditBtn.setOnAction(e -> handleStartEdit());

        cancelEditBtn.getStyleClass().add("btn-soft");
        cancelEditBtn.setMinWidth(Region.USE_PREF_SIZE);
        cancelEditBtn.setVisible(false);
        cancelEditBtn.setManaged(false);
        cancelEditBtn.setOnAction(e -> exitEditMode());

        Button deleteBtn = new Button("Supprimer Sélection");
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
                d.getValue().code() + (d.getValue().id() > 0 ? " (#" + d.getValue().id() + ")" : " (nouveau)")));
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

        TableColumn<Request, String> specCol = new TableColumn<>("Spécialité");
        specCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().specialtyCode()));
        specCol.setPrefWidth(125);

        TableColumn<Request, String> durCol = new TableColumn<>("Durée");
        durCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().durationMinutes() + " min"));
        durCol.setPrefWidth(70);

        TableColumn<Request, String> urgCol = new TableColumn<>("Urgence");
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

        TableColumn<Request, String> statusCol = new TableColumn<>("Statut");
        statusCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().status().name()));
        statusCol.setPrefWidth(75);

        TableColumn<Request, String> eqCol = new TableColumn<>("Équipement requis");
        eqCol.setCellValueFactory(d -> new SimpleStringProperty(
                d.getValue().equipment().isEmpty() ? "Aucun" : formatEquipment(d.getValue().equipment(), false)));
        eqCol.setPrefWidth(130);

        TableColumn<Request, String> winCol = new TableColumn<>("Fenêtres patient");
        winCol.setCellValueFactory(d -> new SimpleStringProperty(formatWindows(d.getValue().availability())));
        winCol.setPrefWidth(210);

        requestTable.getColumns().addAll(codeCol, patCol, specCol, durCol, urgCol, statusCol, eqCol, winCol);
    }

    @SuppressWarnings("unchecked")
    private void setupDoctorTable() {
        TableColumn<Doctor, String> codeCol = new TableColumn<>("Code (ID)");
        codeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().code() + " (#" + d.getValue().id() + ")"));
        codeCol.setPrefWidth(110);

        TableColumn<Doctor, String> nameCol = new TableColumn<>("Médecin");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().displayName()));
        nameCol.setPrefWidth(160);

        TableColumn<Doctor, String> specCol = new TableColumn<>("Spécialités");
        specCol.setCellValueFactory(d -> new SimpleStringProperty(String.join(", ", d.getValue().specialtyCodes())));
        specCol.setPrefWidth(150);

        TableColumn<Doctor, String> deptCol = new TableColumn<>("Département");
        deptCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().departmentCode()));
        deptCol.setPrefWidth(110);

        TableColumn<Doctor, String> availCol = new TableColumn<>("Horaires travail");
        availCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().availability().size() + " plages"));
        availCol.setPrefWidth(110);

        TableColumn<Doctor, String> unavailCol = new TableColumn<>("Pauses / Absences");
        unavailCol.setCellValueFactory(d -> new SimpleStringProperty(
                d.getValue().breaks().size() + " pauses, " + d.getValue().absences().size() + " absences"));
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

        TableColumn<Room, String> nameCol = new TableColumn<>("Nom Salle");
        nameCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().name()));
        nameCol.setPrefWidth(210);

        TableColumn<Room, String> deptCol = new TableColumn<>("Département");
        deptCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().departmentCode()));
        deptCol.setPrefWidth(120);

        TableColumn<Room, String> typeCol = new TableColumn<>("Type");
        typeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().roomTypeCode()));
        typeCol.setPrefWidth(100);

        TableColumn<Room, String> eqCol = new TableColumn<>("Équipements disponibles");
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

        TableColumn<Patient, String> winCol = new TableColumn<>("Disponibilités semaine");
        winCol.setCellValueFactory(d -> new SimpleStringProperty(formatWindows(d.getValue().availability())));
        winCol.setPrefWidth(240);

        TableColumn<Patient, String> prefCol = new TableColumn<>("Préférences");
        prefCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().preferences().size() + " préf."));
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
        if (windows == null || windows.isEmpty()) return "Aucune (manquante)";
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
        doctorTable.getItems().setAll(dataService.getDoctors());
        roomTable.getItems().setAll(dataService.getRooms());
        patientTable.getItems().setAll(dataService.getPatients());

        // Traçabilité visible du dataset / générateur (J2-YO)
        HospitalWeekJsonCodec.DatasetMetadata meta = dataService.getLastDatasetMetadata();
        String seedStr = meta.seed() == null ? "N/A" : String.valueOf(meta.seed());
        String witnessStr = (dataService.getLastWitnessSchedule() != null && !dataService.getLastWitnessSchedule().getAppointments().isEmpty())
                ? " | Témoin contrôle=" + dataService.getLastWitnessSchedule().getAppointments().size() + " rdv"
                : "";
        generatorTraceLabel.setText(String.format(
                "Traçabilité dataset actif : source=%s | demandes=%d | graine=%s | profil=%s%s",
                meta.source(), week.requests().size(), seedStr, meta.profile(), witnessStr));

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
        equipmentCombo.getItems().add("(Aucun)");
        for (Equipment eq : week.equipment()) {
            equipmentCombo.getItems().add(eq.code());
        }
        equipmentCombo.setValue(prevEq != null && equipmentCombo.getItems().contains(prevEq) ? prevEq : "(Aucun)");
    }

    // [NOTE] Pré-remplit le formulaire avec la demande sélectionnée dans le tableau pour passer en mode Édition.
    private void handleStartEdit() {
        Request sel = requestTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            setFormMessage("Sélectionnez d'abord une demande dans le tableau pour la modifier.", true);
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
        equipmentCombo.setValue(sel.equipment().isEmpty() ? "(Aucun)" : sel.equipment().get(0).equipmentCode());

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

        formTitleLabel.setText("Modification de la demande " + sel.code() + " (patient " + sel.patientCode() + ") :");
        saveFormBtn.setText("Enregistrer Modification");
        saveFormBtn.getStyleClass().removeAll("btn-success", "btn-primary");
        saveFormBtn.getStyleClass().add("btn-primary");
        cancelEditBtn.setVisible(true);
        cancelEditBtn.setManaged(true);
        setFormMessage("Mode édition actif pour " + sel.code() + ".", false);
    }

    private void exitEditMode() {
        editingRequestCode = null;
        patientNameField.clear();
        patientEmailField.clear();
        formTitleLabel.setText("Ajouter une Demande de Consultation :");
        saveFormBtn.setText("+ Ajouter Demande");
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
            setFormMessage("Erreur fenêtre : l'heure de début (" + startTime + ") doit précéder l'heure de fin (" + endTime + ").", true);
            return;
        }

        HospitalWeek week = dataService.getCurrentWeek();
        Window win = DemoInstanceFactory.windowOf(
                week.startsOn(), dayIndex,
                startTime.getHour(), startTime.getMinute(),
                endTime.getHour(), endTime.getMinute(),
                week.hospital().timeZone());
        String eq = "(Aucun)".equals(equipmentCombo.getValue()) ? null : equipmentCombo.getValue();

        try {
            if (editingRequestCode == null) {
                dataService.addRequestWithPatient(
                        name, patientEmailField.getText().trim(), spec, null,
                        dur, urgencyCombo.getValue(), win, eq);
                exitEditMode();
                setFormMessage("Demande ajoutée avec succès.", false);
            } else {
                String code = editingRequestCode;
                dataService.updateRequestAndPatient(
                        code, name, patientEmailField.getText().trim(), spec,
                        dur, urgencyCombo.getValue(), win, eq);
                exitEditMode();
                setFormMessage("Demande " + code + " modifiée avec succès.", false);
            }
        } catch (RuntimeException ex) {
            setFormMessage("Erreur de validation : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Lance InstanceGenerator avec la taille, la graine et le profil saisis dans l'interface.
    private void handleGenerate() {
        int size = genSizeSpinner.getValue();
        long seed;
        try {
            seed = Long.parseLong(genSeedField.getText().trim());
        } catch (NumberFormatException e) {
            setFormMessage("Erreur : la graine (seed) doit être un entier valide (long).", true);
            return;
        }
        exitEditMode();
        dataService.generateInstance(size, seed, genProfileCombo.getValue());
        setFormMessage("Instance générée (taille=" + size + ", seed=" + seed + ", profil=" + genProfileCombo.getValue() + ").", false);
    }

    // [NOTE] Ouvre un FileChooser pour sauvegarder la semaine courante en JSON v1 sur le PC.
    private void handleExportJson() {
        FileChooser chooser = createJsonFileChooser("Exporter la semaine au format JSON v1");
        chooser.setInitialFileName("hospital-week-" + dataService.getCurrentWeek().startsOn() + ".json");
        File file = chooser.showSaveDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            dataService.exportCurrentWeekToJson(file.toPath());
            setFormMessage("Export JSON v1 réussi : " + file.getName(), false);
        } catch (Exception ex) {
            setFormMessage("Erreur export JSON : " + ex.getMessage(), true);
        }
    }

    // [NOTE] Ouvre un FileChooser pour importer un fichier JSON v1 (ex: datasets/demo-6.json) dans l'application.
    private void handleImportJson() {
        FileChooser chooser = createJsonFileChooser("Importer un jeu de données JSON v1");
        File file = chooser.showOpenDialog(rootNode.getScene().getWindow());
        if (file == null) return;
        try {
            exitEditMode();
            HospitalWeekJsonCodec.VersionedDataset loaded = dataService.importWeekFromJson(file.toPath());
            setFormMessage("Import JSON v" + loaded.schemaVersion() + " réussi (" + loaded.week().requests().size() + " demandes).", false);
        } catch (Exception ex) {
            setFormMessage("Erreur import JSON : " + ex.getMessage(), true);
        }
    }

    private FileChooser createJsonFileChooser(String title) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fichiers JSON (*.json)", "*.json"));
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
}
