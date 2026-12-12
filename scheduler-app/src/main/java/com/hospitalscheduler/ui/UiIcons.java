package com.hospitalscheduler.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;

/**
 * Icônes vectorielles SVG légères (zéro dépendance externe, rendu net sous Windows/Linux/macOS)
 * et badges circulaires / arrondis inspirés des maquettes Hospital Dashboard.
 */
public final class UiIcons {

    public static final String DASHBOARD = "M3 3h8v8H3V3zm10 0h8v8h-8V3zM3 13h8v8H3v-8zm10 0h8v8h-8v-8z";
    public static final String CLIPBOARD = "M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2V2h8v2zm-6 0h4V3h-4v1zm-2 6h8v2H8v-2zm0 4h8v2H8v-2zm0 4h5v2H8v-2z";
    public static final String DOCTOR = "M12 12a4.5 4.5 0 1 0 0-9 4.5 4.5 0 0 0 0 9zm0 2c-4.4 0-8 2.2-8 5v2h16v-2c0-2.8-3.6-5-8-5z";
    public static final String SLIDERS = "M4 6h16v2H4V6zm0 5h16v2H4v-2zm0 5h16v2H4v-2zm3-11h3v4H7V5zm7 5h3v4h-3v-4zm-5 5h3v4H9v-4z";
    public static final String CALENDAR = "M19 4h-1V2h-2v2H8V2H6v2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2zm0 16H5V10h14v10zm0-12H5V6h14v2z";
    public static final String LAB = "M9 3v6.5L4.2 18A2 2 0 0 0 6 21h12a2 2 0 0 0 1.8-3L15 9.5V3h1V1H8v2h1zm2 0h2v7l3.6 6.5H7.4L11 10V3z";
    public static final String CHECK_CIRCLE = "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm-1.2 14.2L6.5 12l1.4-1.4 2.9 2.9 5.3-5.3 1.4 1.4-6.7 6.6z";
    public static final String PULSE = "M3 13h4l2.5-6 3.5 11 2.5-5H21v-2h-4.8l-1.7 3.5L11 4 7.7 11H3v2z";
    public static final String PLUS_CROSS = "M10 3h4v7h7v4h-7v7h-4v-7H3v-4h7V3z";
    public static final String LOGOUT = "M16 17l5-5-5-5v3H9v4h7v3zM4 4h8V2H4a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h8v-2H4V4z";
    public static final String DATABASE = "M12 3C7.58 3 4 4.57 4 6.5v11C4 19.43 7.58 21 12 21s8-1.57 8-3.5v-11C20 4.57 16.42 3 12 3zm0 2c3.59 0 6 1.07 6 1.5S15.59 8 12 8 6 6.93 6 6.5 8.41 5 12 5zm0 14c-3.59 0-6-1.07-6-1.5v-2.78c1.54.8 3.69 1.28 6 1.28s4.46-.48 6-1.28v2.78c0 .43-2.41 1.5-6 1.5zm0-5c-3.59 0-6-1.07-6-1.5V9.72C7.54 10.52 9.69 11 12 11s4.46-.48 6-1.28v2.78c0 .43-2.41 1.5-6 1.5z";
    public static final String ALERT = "M12 2L1 21h22L12 2zm1 15h-2v-2h2v2zm0-4h-2V9h2v4z";

    private UiIcons() {}

    // [NOTE] Dessine une icône vectorielle SVG redimensionnée et colorée (sans image externe).
    public static Node icon(String svgData, double size, String hexColor) {
        SVGPath path = new SVGPath();
        path.setContent(svgData);
        path.setFill(Color.web(hexColor));
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);

        StackPane holder = new StackPane(path);
        holder.setMinSize(size + 2, size + 2);
        holder.setPrefSize(size + 2, size + 2);
        holder.setMaxSize(size + 2, size + 2);
        holder.setAlignment(Pos.CENTER);
        return holder;
    }

    /**
     * Badge carré arrondi (style Image 1 : carré bleu/couleur avec icône blanche au centre).
     */
    // [NOTE] Crée un badge carré arrondi coloré avec une icône au centre (utilisé dans les cartes KPI).
    public static StackPane kpiBadge(String svgData, String bgHex, String iconHex, double boxSize) {
        StackPane badge = new StackPane(icon(svgData, boxSize * 0.48, iconHex));
        badge.setMinSize(boxSize, boxSize);
        badge.setPrefSize(boxSize, boxSize);
        badge.setMaxSize(boxSize, boxSize);
        badge.setStyle("-fx-background-color: " + bgHex + "; -fx-background-radius: 12px;");
        return badge;
    }

    /**
     * Avatar circulaire aux initiales (ex: "SB", "AD", "YK").
     */
    // [NOTE] Crée un avatar circulaire contenant les initiales d'une personne (patient, médecin ou utilisateur).
    public static StackPane initialsAvatar(String fullName, String bgHex, String textHex, double size) {
        String initials = extractInitials(fullName);
        Label lbl = new Label(initials);
        lbl.setStyle("-fx-text-fill: " + textHex + "; -fx-font-weight: bold; -fx-font-size: " + Math.round(size * 0.36) + "px;");
        StackPane circle = new StackPane(lbl);
        circle.setMinSize(size, size);
        circle.setPrefSize(size, size);
        circle.setMaxSize(size, size);
        circle.setStyle("-fx-background-color: " + bgHex + "; -fx-background-radius: " + (size / 2.0) + "px;");
        return circle;
    }

    // [NOTE] Extrait 2 initiales propres à partir d'un nom complet (ignore le préfixe "Dr.").
    public static String extractInitials(String name) {
        if (name == null || name.isBlank()) return "HS";
        String cleaned = name.replaceAll("(?i)^dr\\.?\\s+", "").trim();
        String[] parts = cleaned.split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        }
        return ("" + parts[0].charAt(0) + parts[parts.length - 1].charAt(0)).toUpperCase();
    }

    // [NOTE] Charge et applique la feuille de style hospital-theme.css à une fenêtre JavaFX (Scene).
    public static void applyTheme(javafx.scene.Scene scene) {
        if (scene == null) return;
        java.net.URL css = UiIcons.class.getResource("hospital-theme.css");
        if (css != null) {
            String url = css.toExternalForm();
            if (!scene.getStylesheets().contains(url)) {
                scene.getStylesheets().add(url);
            }
        }
    }
}
