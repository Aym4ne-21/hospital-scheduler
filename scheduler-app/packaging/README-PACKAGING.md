# Packaging & Installers (`jpackage` — Windows & Linux)

Ce dossier contient les scripts d'empaquetage natif pour **Hospital Scheduler** (`scheduler-app`), utilisant le profil Maven `-Pjpackage-input` défini dans `scheduler-app/pom.xml` et le point d'entrée `com.hospitalscheduler.Main`.

## 1. Windows (`.msi` ou `app-image`)

Sur un runner Windows natif (avec JDK 17+ et WiX Toolset 3.x pour `.msi`) :

```powershell
.\scheduler-app\packaging\build-windows-installer.ps1 -Type msi -AppVersion 1.0.0
```

Sur un poste Windows sans WiX Toolset (application autonome exécutable sans IDE ni JDK) :

```powershell
.\scheduler-app\packaging\build-windows-installer.ps1 -Type auto -AppVersion 1.0.0
```

- Sortie : `scheduler-app/target/dist/windows/` (contient l'installeur `.msi` ou le dossier autonome `HospitalScheduler/` + `demo-6.json`).

## 2. Linux (`.deb` ou `app-image`)

Sur un runner Linux natif (Ubuntu/Debian avec JDK 17+, `fakeroot` et `dpkg-deb`) :

```bash
bash ./scheduler-app/packaging/build-linux-installer.sh deb 1.0.0
```

- Sortie : `scheduler-app/target/dist/linux/` (contient le paquet `hospitalscheduler_1.0.0-1_amd64.deb` + `demo-6.json`).

## 3. Handoff CI / Release (Aymane)

Les scripts ci-dessus sont prêts à être appelés directement depuis les jobs natifs Windows et Linux de `.circleci/config.yml` pour archiver les deux installeurs et `datasets/demo-6.json` dans la pre-release / release GitHub.

### Vérification d'acceptation sur machine sans IDE
1. Installer le `.msi` (Windows) ou `.deb` (Linux) — ou lancer `HospitalScheduler.exe`.
2. Ouvrir **Données & Demandes** → **Importer JSON** → charger `demo-6.json`.
3. Ouvrir **Optimisation** → lancer **Recuit Simulé** ou **Glouton** → vérifier le planning sur **Planning & Calendrier**.
