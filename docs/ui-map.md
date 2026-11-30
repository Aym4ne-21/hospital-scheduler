# Cartographie de l'Interface Utilisateur (`docs/ui-map.md`)

**Auteur :** Youness (`J1-YO`)  
**Module :** `scheduler-app` (`com.hospitalscheduler.ui` & `com.hospitalscheduler.service`)  
**Relecteur :** Aymane  

---

## 1. Architecture des Écrans et Navigation

L'application JavaFX sépare strictement les **contrôleurs UI (`com.hospitalscheduler.ui`)**, la **couche service Java pur sans JavaFX (`com.hospitalscheduler.service`)** et les **repositories/DAO (`scheduler-core` & `scheduler-persistence`)**.

```mermaid
flowchart LR
    App["HospitalSchedulerApp\n(Dashboard.fxml)"] --> Dash["DashboardController\n(Topbar DB + Sidebar + 5 Vues)"]
    Dash --> V1["[1] Vue d'ensemble\n(KPIs + Graphiques + Demandes & Équipe)"]
    Dash --> V2["[2] Données & Demandes\n(DataManagementController)\n4 Tables + Formulaire + Générateur"]
    Dash --> V3["[3] Optimisation\n(Vue squelette J1-YO — J3-YO)"]
    Dash --> V4["[4] Planning & Calendrier\n(Vue squelette J1-YO — J3-YO)"]
    Dash --> V5["[5] Expériences (Labo)\n(Parcours séparé — J8-YO)"]
```

### Règles d'isolation respectées
- **Zéro SQL dans les contrôleurs JavaFX** : toute opération passe par `HospitalDataService`.
- **Zéro JavaFX dans `service/`, `scheduler-core` et `scheduler-persistence`** : les tests unitaires et d'intégration tournent en mode headless (`.\mvnw.cmd test`).
- **Zones d'erreurs dédiées sur chaque écran** : `formErrorLabel` (Données), `feedbackBanner` + boîtes `Alert` (Dashboard / DB).

---

## 2. Jeu Synthétique & Format JSON Versionné (`schemaVersion: 1`)

- **Fabrique :** `DemoInstanceFactory.createDemoWeek(LocalDate.of(2026, 11, 23))`
  - Hôpital : `CHU-DEMO` (`Africa/Casablanca`), 4 départements, 4 spécialités, 4 médecins (08h–18h, pauses déjeuner 12h–13h + 1 absence), 3 salles équipées, 6 patients, **6 demandes** (`URGENT`, `PRIORITY`, `ROUTINE`).
- **Dataset versionné :** `datasets/demo-6.json` sérialisé/désérialisé sans perte par `HospitalWeekJsonCodec` :
  - Champ obligatoire `"schemaVersion": 1` (toute version inconnue est rejetée explicitement).
  - Bloc `"metadata"` (`source`, `requestCount`, `seed`, `profile`) pour la traçabilité du générateur.
  - Horodatages ISO-8601 (`Instant` en UTC à précision microseconde) + `timeZone` IANA explicite.

---

## 3. Vérification du Lancement JavaFX (2 PC)

| PC | Système / JDK | Commande exécutée | Statut |
| :--- | :--- | :--- | :--- |
| **PC 1 — Youness** | Windows, JDK 17.0.20, JavaFX 17.0.14 via Maven | `.\mvnw.cmd clean test` puis `.\mvnw.cmd -pl scheduler-app javafx:run` | **Validé** |
| **PC 2 — Collègue (Aymane / Ilyass / Amine)** | À renseigner lors de la revue PR `feat/ui` | `./mvnw -pl scheduler-app javafx:run` (Linux) ou `.\mvnw.cmd -pl scheduler-app javafx:run` (Windows) | **À vérifier en revue** |

---

## 4. Accès et Prérequis Nécessaires pour Impression & Packaging (Décision D12)

### A. Impression de fiches patients (`javafx.print`, prévu en J8-YO / J9-YO)
- **API :** `javafx.print.PrinterJob` (inclus dans `javafx-graphics`, aucune dépendance tierce).
- **Windows :** imprimante virtuelle **Microsoft Print to PDF** activée par défaut pour valider l'export PDF sans imprimante physique.
- **Linux :** service CUPS + imprimante virtuelle `printer-driver-cups-pdf` pour tester la pagination et l'annulation propre.

### B. Packaging natif (`jpackage`, prévu en J3/J9/J10)
- **Windows (`.msi`) :**
  - JDK 17/21 complet incluant l'outil `jpackage`.
  - **WiX Toolset** installé dans le `PATH` (WiX 3.11+ pour JDK 17, ou WiX 3/4 selon la version finale retenue en D02).
  - Accès à un exécuteur **Windows** dans CircleCI (à vérifier dans le plan CircleCI avec Aymane).
- **Linux (`.deb`) :**
  - JDK 17/21 avec `jpackage` + outils système `fakeroot` et `dpkg-deb` (`binutils`).
- **Ressources à vérifier tôt (smoke packaging J3) :**
  - Inclusion des fichiers `.fxml` (`com/hospitalscheduler/ui/*.fxml`), modules natifs JavaFX de l'OS cible et pilote JDBC PostgreSQL dans l'image `app-image`.
