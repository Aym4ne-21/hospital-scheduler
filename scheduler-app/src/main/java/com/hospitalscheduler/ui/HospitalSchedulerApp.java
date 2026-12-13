package com.hospitalscheduler.ui;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Rectangle2D;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Screen;
import javafx.stage.Stage;

/**
 * Point d'entrée principal JavaFX de l'application Hospital Scheduler (J1-YO).
 * Charge directement le Tableau de Bord (Dashboard.fxml) en plein écran.
 */
public final class HospitalSchedulerApp extends Application {

    private DashboardController dashboardController;

    // [NOTE] Charge Dashboard.fxml, applique hospital-theme.css et ouvre l'application en plein écran.
    @Override
    public void start(Stage primaryStage) throws Exception {
        java.util.Locale.setDefault(java.util.Locale.ENGLISH);
        try (var font = getClass().getResourceAsStream("/fonts/Inter.ttf")) {
            if (font != null) javafx.scene.text.Font.loadFont(font, 13);
        }
        FXMLLoader loader = new FXMLLoader(getClass().getResource("Dashboard.fxml"));
        Parent root = loader.load();
        this.dashboardController = loader.getController();
        Rectangle2D screenBounds = Screen.getPrimary().getVisualBounds();
        Scene scene = new Scene(root, screenBounds.getWidth(), screenBounds.getHeight());
        UiIcons.applyTheme(scene);

        primaryStage.setTitle("Hospital Scheduler — Appointment Planning");
        primaryStage.setScene(scene);
        primaryStage.setResizable(true);
        primaryStage.setMinWidth(900);
        primaryStage.setMinHeight(620);
        primaryStage.setX(screenBounds.getMinX());
        primaryStage.setY(screenBounds.getMinY());
        primaryStage.setWidth(screenBounds.getWidth());
        primaryStage.setHeight(screenBounds.getHeight());
        primaryStage.setMaximized(true);
        primaryStage.show();
        dashboardController.connectOnStartup();
    }

    @Override
    public void stop() {
        if (dashboardController != null) {
            dashboardController.shutdown();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
