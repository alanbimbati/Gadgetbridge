# Mantenere Ortix Smartwatch

**Provare:** `JAVA_HOME=$HOME/Android/jdk-21 ./gradlew --max-workers=4 :app:testAstroDebugUnitTest`
(solo i test Ortix: aggiungi `--tests 'it.ortix.smartwatch.*'`).
**APK firmato:** `tools/ortix/rilascia.sh`. Aggiungi `--offline` se le librerie sono già scaricate.

**Versioni:** JDK 21 per Gradle (con 17 non parte), codice Java 17, Gradle 9.9.1 con impronta verificata, compileSdk 37, targetSdk 35, minSdk 24. Le librerie stanno tutte in `gradle/libs.versions.toml`, a versione fissa. Si compila solo la variante `astro`; `versionCode` e `versionName` sono in `app/build.gradle.kts`, blocco `astro`, e il codice deve sempre salire.

**Firma:** `~/.android-keys/astrobridge-release.jks`, password in `astrobridge-release.pass` accanto. Senza questa chiave l'app non si aggiorna più: tienine una copia.

**Partenza:** Gadgetbridge `87c7c32a6a` del 4 dicembre 2026, da codeberg.org/Freeyourgadget/Gadgetbridge.

## Riportare le novità di Gadgetbridge

1. `git fetch https://codeberg.org/Freeyourgadget/Gadgetbridge.git master`, poi `git merge FETCH_HEAD` su un ramo nuovo. Per una sola correzione basta `git cherry-pick`.
2. Le parti Ortix stanno in `it/ortix/smartwatch`, `app/src/astro`, `tools/ortix`; i quadranti in `devices/fitcloud`. I conflitti possibili sono nei pochi file originali toccati: `git diff --stat 87c7c32a6a -- app/src/main`.
3. `python3 tools/ortix/nomi.py` rigenera i testi con il nome nelle altre lingue.
4. Lancia tutti i test, aggiorna qui la partenza e in `docs/componenti.json` le versioni copiate.

## Punti fragili

- **Tabelle nuove del database:** `TabelleTest` fallisce finché qualcuno non decide se possono uscire in chiaro. Non aggirarlo.
- **Formato dei file:** `Formato.VERSIONE` è 1. Se cambia, l'app deve continuare a leggere anche i vecchi. Regole in `docs/ortix/progetto.md`.
- **Database:** la sua versione è di Gadgetbridge. Non si può tornare a un'app con una versione più vecchia.
- **Quadranti FitCloud/Realtek:** protocollo ricostruito, provabile solo con un orologio vero. Quelli analogici sono fuori dall'interfaccia.
- **Syncthing:** lo stato «aggiornata» dipende dalla sua API locale; le regole cambiano dalla versione 2.2.
- **Codice copiato:** gli avvisi di sicurezza non lo vedono tramite Gradle: è elencato in `docs/componenti.json`, e per alcune parti Gadgetbridge non ha annotato la versione.
