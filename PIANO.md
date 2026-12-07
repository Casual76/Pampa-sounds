# Piano di Migrazione e Rinnovamento — Pampa Sounds → Fluid Engine 4.0 (R35)

**Ramo di lavoro:** `t3/fluid-engine-r35-migration`  
**Target engine:** Fluid Engine `4.0.0-dev` — R35, commit `5616b73c29e1872aaee6a30436ce9ab4d1bf52db` (`origin/t3/liquid-glass-engine`)  
**Stato:** ✅ **Approvato da Alessio (2026-12-07)** — Esecuzione avviata dalla Fase 0.

### Ambito Confermato da Alessio (`D-01`…`D-07`)
- **`D-01` = Opzione C (Solo Fonometro puro e snello):** nessun `engine-audio`, `engine-playback`, `engine-transcript`. Sì **`engine-share-in`** (`F8.154`/`F8.156`) per ricevere file audio/CSV da altre app e analizzarli col motore `:dsp`.
- **`D-02` = Escluso:** niente `engine-health` / Health Connect.
- **`D-03` = Incluso:** **`engine-account` + `engine-account-ui` + `engine-sync` + `engine-revisions`** (Account Pampa, sync cifrata E2E sessioni, risoluzione conflitti, aspetto condiviso Pampa Store `F8.78`).
- **`D-04` = Escluso:** niente integrazione PampAI / Aria (`engine-ai-bridge` / `engine-ai-ui`) per ora.
- **`D-05` = Incluso:** **`engine-widget` + `engine-notify`** (Widget Home Glance + Vetrina + Quick Settings Tile + Live Updates Android 16 + pillola `FluidActivityHost`).
- **`D-06` = Incluso:** **Localizzazione completa IT/EN** + **Export Report PDF (`FluidPdf`) e Card Immagine (`FluidShareImageRenderer`)** dentro `FluidShareSheet`.
- **`D-07` = Escluso:** niente `engine-search` (ricerca in `HistoryScreen` gestita in-app su `FluidExpandableSearch`) e niente `engine-feedback`.

---

## 1. Audit del Repository Attuale

### 1.1 Identità reale dell'app (v1.1.2, `dev.pampa.pampasounds`)
Pampa Sounds **non è attualmente un registratore vocale né un'app di note audio**: è un **fonometro e analizzatore acustico** costruito con architettura pulita in due moduli app (~5.270 righe Kotlin complessive):

- **`:dsp` (10 file sorgenti, 5 suite di test JVM — puro Kotlin, zero dipendenze Android):**
  - `Fft.kt`: FFT radix-2 in-place zero-alloc (8192 punti) + finestra Hann periodica.
  - `Weighting.kt`: pesature A, C e Z conformi IEC 61672-1 (biquad in doppia precisione nel tempo + curve analitiche per lo spettro).
  - `LevelProcessor.kt`: integratori esponenziali Fast (125 ms) e Slow (1 s), 8 tick/s, 1 `LevelSecond`/s, warmup 1 s, picco Z non pesato.
  - `LevelHistogram.kt`: istogramma a passi di 0,1 dB in memoria costante per L10/L50/L90 e dose su sessioni lunghe (anche 8+ ore).
  - `NoiseDose.kt`: criteri NIOSH (85 dB / 3 dB) e OSHA (90 dB / 5 dB), TWA su 8 ore e proiezione.
  - `OctaveBands.kt` + `SpectrumAnalyzer.kt` + `Pitch.kt`: 30 bande a terzi d'ottava IEC 61260 (25 Hz–20 kHz), spettro scorrevole (~23 fps a 48 kHz), frequenza dominante con interpolazione parabolica e nota temperata (La4 = 440 Hz).
  - `Calibration.kt`: taratura di base da Android CDD (`UNPROCESSED` = 130 dB, `VOICE_RECOGNITION`/`MIC` = 112,35 dB) + ritocco utente `trimDb` (±30 dB).
- **`:app` (35 file sorgenti, 3 suite di test JVM):**
  - `audio/`: `AudioCapture` (`AudioRecord` `PCM_FLOAT` mono 48/44,1 kHz, disattivazione AGC/NS/AEC, watch `isClientSilenced`), `MeterEngine` (pipeline live + `LiveTrace` + `SpectrogramHistory` 512×160 + coda serializzata Room), `MeterService` (foreground service `microphone` + WakeLock 24h + notifica live 1/s).
  - `data/`: `SoundsDatabase` (Room v1, tabelle `sessions`, `session_stats`, `samples`, schema JSON versionato), `SessionRepository` (incluso `recoverUnfinished()`), `CsvExporter` (`FileProvider` su `cacheDir/exports`).
  - `ui/`: 4 schede (`Misura`, `Spettro`, `Storico`, `Impostazioni`) + dettaglio `SessionScreen`, 4 grafici Canvas custom (`LevelGauge`, `LevelLineChart`, `SpectrumCharts`, `SpectrogramView`).
  - `engine/` attualmente su tag `engine-3.0.5` con 5 moduli: `engine-foundation`, `engine-ui`, `engine-storage`, `engine-net`, `engine-update`.
  - Licenza già GPL-3.0 con `LICENSE` alla radice e `fluidLicensesSection()` nelle impostazioni.

### 1.2 Toolchain & Ambiente Build
- AGP `8.13.2`, Kotlin `2.2.20`, KSP `2.2.20-2.0.4`, Room `2.8.4`, `compileSdk 36`, `minSdk 26`, Java 17 — già perfettamente allineato a `engine/versions.gradle` di R35.
- `.gitattributes` contiene solo `* text=auto`: manca la regola esplicita `gradlew text eol=lf` (e `*.sh text eol=lf`).
- `engine.properties` è ancora su `engine.version=3.0.5` / `engine.channel=stable`: va aggiornato a `engine.version=4.0.0-dev` + `engine.commit=5616b73` (regola `ADOZIONE.md` F8.40).
- `local.properties` nella VM contiene solo `sdk.dir=/opt/android-sdk` (nessun segreto).

### 1.3 Violazioni / Gap rispetto a Fluid Engine 4.0 (R35)
1. **Velo barra di navigazione 3 tasti (`MainActivity.kt:21`):** chiama `enableEdgeToEdge()` ma **non** imposta `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false` subito dopo (obbligatorio in 4.0: `enableEdgeToEdge()` sovrascrive a runtime l'attributo XML di `themes.xml`). Mancano inoltre `fluidFirstFrame()` e `EngineSettingsStore.lastKnown()` (`F8.72`).
2. **Schede non tenute vive (`AppRoot.kt:130-163`, `Navigation.kt:29-35`):** `nav.selectTab` svuota la pila con `popUpTo(graph.id) { inclusive = true }`. Viola la regola 4.0 («le pagine delle schede restano vive»): ad ogni cambio scheda la pagina si ricompone da zero, la pillola può fermarsi a metà corsa, si perde lo scroll e `SpectrumScreen` azzera `linePeak`/`bandPeak`/`top`. Va migrato a **`FluidTabPages`** + `LocalFluidRouteFront`.
3. **Icone Material 400 invece di `FluidIcons` peso 500:** tutte le icone in `AppRoot.kt`, `LiveScreen.kt`, `HistoryScreen.kt` e `SessionScreen.kt` usano `Icons.Rounded.*`. Tutte hanno già l'equivalente esatto in `FluidIcons` / `FluidIcons.Filled` (`Speed`, `GraphicEq`, `History`, `Settings`, `Mic`, `Stop`, `Delete`, `Edit`, `IosShare`, `MoreHoriz`).
4. **`UpdateController` duplicato (`update/UpdateController.kt`, 88 righe):** l'engine fornisce `FluidUpdateController` / `rememberFluidUpdateController` (citando esplicitamente Pampa Sounds in `impostazioni.md`).
5. **Sezione «Aspetto» scritta a mano (`SettingsScreen.kt:209-231`):** offre solo tema a 3 voci e interruttore vibrazioni; mancano Nero assoluto (AMOLED), `FluidAccentPicker`, colori dinamici, **cursore trasparenza vetro R35 (`F8.134`)**, luce in movimento e supporto aspetto condiviso Pampa Store (`F8.78`). Da sostituire con `fluidAppearanceSection(...)`.
6. **Barra legacy `actions = { FluidBarAction(...) }` (`SessionScreen.kt:125-142`):** non usa la barra dichiarata 4.0 (`toolbar = { ... }`) su piano flottante.
7. **Condivisione con `Intent.createChooser` grezzo (`SessionScreen.kt:105-110`):** da migrare a **`FluidShareSheet`** (anteprima, app Pampa fidate, Salva in File, Stampa, opzioni di copia, PDF/Immagine).
8. **Budget `FluidSegmentedControl` a 360 dp / 130%–200% (`regole.md` R5):**
   - `HistoryScreen.kt:97-103`: 5 voci (`1 min`, `5 min`, `15 min`, `1 h`, `Tutto`) dentro `FluidCard` (sfora il budget di 5 lettere per 5 segmenti → ellissi su 360 dp).
   - `SpectrumScreen.kt:141`: `"Bande 1/3 d'ottava"` (18 caratteri dentro card → oltre il budget di 16).
   - `LiveScreen.kt:123` e `SessionScreen.kt:156`: `"Pesatura A/C/Z"` (10 caratteri dentro card → al limite al 130%/200%).
   - Soluzione nativa R35: **`FluidGlassTabs`** (`F8.135`), che si stringe sulle parole e scorre al 200%!
9. **Permessi manuali (`MeterController.kt`):** usa un flag globale `askedNotifications` e banner inline invece di `rememberFluidPermission` + `EngineFirstUseStore` (`F8.11`), perdendo il morph dal tasto e la persistenza di `DeniedForever`.
10. **`SessionScreen.kt` priva di vetro ambientale:** nessuna proprietà `ambient`, card/gruppi/metriche opachi (`glass = false`), transizione senza `FluidTransitionSource` dalla riga dello storico.
11. **`TabBarMotion.kt` manuale:** duplicazione della logica ora coperta da `FluidPageHostState.fractionToward`.

### 1.4 Bug, Performance e Debito Tecnico Rilevati
1. **BUG — Range slider calibrazione incoerente (`SettingsScreen.kt:106` vs `Calibration.kt:36`):** lo slider è limitato a `-20f..20f`, mentre `Calibration.TRIM_RANGE_DB` è `30.0` dB. Un ritocco oltre ±20 dB (da calibrazione con fonometro o tasti `±1`) viene troncato visualmente dallo slider.
2. **BUG Contrasto — `LevelPalette.caution` (`LevelPalette.kt:52`):** in tema chiaro usa `#E65100`, mentre l'engine 4.0 (`F8.40`) ha portato `FluidTone.Warning` a `#B64000` per rispettare il contrasto su superfici chiare.
3. **Performance & Accessibilità — Ricomposizioni a 8 Hz e 23 Hz + mancato isolamento layer:**
   - `LiveScreen.kt:84` raccoglie `meterEngine.state` (8 Hz) al livello radice, ricomponendo l'intera `FluidScreen` 8 volte/s. `LevelGauge` usa `semantics` standard senza `fluidSettledSemantics` e senza `Modifier.graphicsLayer()` proprio → su dispositivi con servizi di accessibilità (come Tab S9) e vetri vicini provoca ricatture e `checkForSemanticsChanges` continui (`F7.24`). L'engine 4.0 ha già **`FluidGauge(value = { ... })`** pensato per Pampa Sounds (`FluidGauge.kt:11`).
   - `SpectrumScreen.kt:94-102` ricompone l'intera schermata ~23 volte/s tramite `frames++` e alloca `FloatArray(4097)` a ogni frame; `SpectrumChart` alloca `FloatArray` e `Path` nel draw loop; `SpectrogramView` non ha `Modifier.graphicsLayer()` proprio.
4. **Localizzazione bilingue rotta:** `app/build.gradle:96` dichiara `localeFilters += ['it', 'en']`, ma `res/values/strings.xml` ha solo 4 stringhe e tutto il testo UI è hardcoded in italiano nei `.kt`. Su telefoni in inglese l'engine parla inglese (`F8.53`) e l'app italiano.
5. **Ricalibrazione sessioni salvate incompleta:** `Entities.kt:17` dichiara la separazione `dBFS` / `offsetDb` per consentire la ricalibrazione post-misura, ma manca l'azione UI (e il ricalcolo coerente di `doseNiosh`/`doseOsha`).
6. **Zero layout Tablet/Landscape (Tab S9):** nessuna pagina usa `FluidListDetailScaffold` (Storico + Dettaglio affiancati) né `fluidColumns` su schermi larghi.
7. **Grafici storici non interattivi:** `LevelLineChart` non supporta lo scrubbing (1 dito valore puntuale, 2 dita delta come `FluidLineChart` 4.0).
8. **Errori DB silenziosi:** `MeterEngine.kt:119` esegue `runCatching { write() }` scartando eventuali eccezioni SQLite senza log né notifica.
9. **Copertura test app insufficiente:** solo 3 piccoli test unitari in `:app` (nessun test su Room/Migration, `SessionRepository.recoverUnfinished`, `CsvExporter`, `MeterEngine`, UI Robolectric, accessibilità 200%, RTL, chiaro/scuro).
10. **Vincolo ponte Aria (`AiAssistPolicy.kt:142-156`):** `dev.pampa.pampasounds` **non è ancora presente** in `AiAssistPolicy.DEFAULT` lato PampAI in R35. Per attivare «Chiedi ad Aria» (`AiAssistClient`) occorrerà coordinarsi con il thread `Fluid engine v4`.

---

## 2. Scoperte chiave in Fluid Engine 4.0 R35 per Pampa Sounds

Fluid Engine 4.0 ha già diversi componenti e moduli progettati citando espressamente **Pampa Sounds**:
- **`FluidGauge`** (`F8.6`, `F8p6Scenes.kt:357`): quadrante dB live 8 Hz con soglie 70/85 dB e zero ricomposizioni.
- **`FluidRulerDial`** (`F8.2`, `F8p2Scenes.kt:363`): scena `Calibrazione (Pampa Sounds)` a passi di 0,1 dB con doppio tap sullo 0.
- **`FluidDurationWheel` + `FluidCountdownBadge`** (`F8.1`, `F8.2`): timer della notte / misura programmata.
- **`engine-widget` (`FluidQuickTileCard`, `F8.25b`, `widget.md:376`)**: esempio ufficiale di Pampa Sounds per il riquadro delle Impostazioni rapide + widget Home Glance (`EngineWidgetGauge` + `FluidWidgetShowcase`).
- **`engine-health` (`F8.26`, `health.md:19`)**: Pampa Sounds è citato come *primo cliente* per scrivere le sessioni di sonno (`WRITE_SLEEP`) quando si usa il timer della notte.
- **`engine-audio` / `engine-playback` (`F8.13`, `audio.md:15`, `playback.md:14`)**: citano Pampa Sounds per registrazione/riproduzione di suoni propri.

> **Nota architetturale importante su `engine-audio`:** per il fonometro calibrato **non** si deve sostituire `AudioCapture` (`PCM_FLOAT` + `UNPROCESSED`/`VOICE_RECOGNITION` calibrato CDD) con `FluidAudioRecorder` (`PCM_16BIT` + `MIC`). Se si registra audio durante una misura, `FluidAudioRecorder` può ricevere un `FluidPcmSource` alimentato dagli stessi campioni di `AudioCapture` (un solo `AudioRecord`, zero conflitti hardware).

---

## 3. Decisioni di Prodotto e Ambito da Confermare (Prima dell'Implementazione)

| ID | Tema | Opzioni | Raccomandazione |
|---|---|---|---|
| **D-01** | **Ruolo di `engine-audio`, `engine-playback`, `engine-transcript`, `engine-share-in`** | **A)** *Fonometro Pro + Clip audio & Analisi file:* mantiene l'identità di fonometro; registrazione audio **opt-in** associata alla sessione (via `engine-audio` + `FluidPcmSource`), riascolto con waveform `FluidAudioWaveform`/`FluidAudioTimeline` (`F8.151`) + `engine-playback` (Media3), analisi DSP di file audio/CSV ricevuti via `engine-share-in` (`F8.154`/`F8.156`). Niente `engine-transcript`.<br>**B)** *Suite Audio completa (Fonometro + Registratore Vocale & Trascrizioni):* tutto quanto in A + sezione/modalità «Registrazioni / Memo» (`FluidVoiceRecorder`), `engine-transcript` (`FluidTranscriptView`) e trascrizione tramite Aria (`AiAssistClient.dictate`).<br>**C)** *Solo Fonometro puro:* niente `engine-audio`/`engine-playback`/`engine-transcript`; `engine-share-in` solo per import/analisi file audio/CSV. | **A** se Pampa Sounds resta il fonometro/analizzatore acustico; **B** solo se vuoi che diventi anche l'app Registratore Vocale dell'ecosistema (attenzione a non sovrapporsi alle registrazioni lezioni di Pampa Notes). |
| **D-02** | **Modalità / Timer Notte + `engine-health`** | Includere timer di misura programmata (`FluidDurationWheel` + `FluidCountdownBadge`) con profilo notturno (soglia OMS 30 dB) e scrittura opt-in del sonno su Health Connect (`engine-health`, `WRITE_SLEEP`)? | **Sì** (è già il caso d'uso disegnato in `engine-health` per Sounds; permesso opzionale e opt-in). |
| **D-03** | **Account Pampa & Sync (`engine-account`, `engine-account-ui`, `engine-sync`, `engine-revisions`)** | Sincronizzazione cifrata E2E delle sessioni tra telefono e Tab S9 (metadati, statistiche A/C/Z, spettro medio, nome/note, calibrazione; serie al secondo opzionale/compressa; file audio solo locali) + `PampaAccountRow` + aspetto condiviso Pampa Store (`F8.78`). | **Sì**, con dati acustici compatti sul relay e audio sempre solo locale. |
| **D-04** | **Integrazione PampAI / Aria (`engine-ai-bridge` + `engine-ai-ui`)** | 1) **Tool host (`AiToolHostProvider`)**: esporre a PampAI misure live, sessioni, dose NIOSH/OSHA, spettro e confronti.<br>2) **«Chiedi ad Aria» (`AiAssistClient`)**: analisi acustica su una sessione (e sulle trascrizioni se D-01=B). Richiede aggiunta di `dev.pampa.pampasounds` in `AiAssistPolicy.DEFAULT` tramite thread `Fluid engine v4`. | **Sì entrambi**, aprendo subito la richiesta al thread `Fluid engine v4` per `AiAssistPolicy`. |
| **D-05** | **Widget Glance, Quick Settings Tile & Live Updates (`engine-widget`, `engine-notify`)** | Widget Home (`EngineWidgetGauge` + ultima sessione + vetrina `FluidWidgetShowcase`), Quick Settings Tile avvio misura/timer (`FluidQuickTileCard`), migrazione notifica `MeterService` a `engine-notify` (Live Update Android 16) + pillola `FluidActivityHost` in-app. | **Sì**. |
| **D-06** | **Localizzazione IT/EN & Export Report PDF / Immagine** | Estrarre tutte le stringhe in risorse `values/` (EN fallback standard Android/Fluid) + `values-it/` (IT), più export **Report PDF** (`FluidPdf`) e **Card Immagine** (`FluidShareImageRenderer`) accanto al CSV dentro `FluidShareSheet`. | **Sì**. |
| **D-07** | **Feedback & Ricerca FTS4 (`engine-feedback`, `engine-search`)** | «Segnala un problema» in Informazioni (`engine-feedback` senza `engine-ink` per risparmiare ~1,3 MB/ABI, o con Markup) + indice FTS4 locale e «Cerca in Pampa» (`engine-search`) collegato a `FluidExpandableSearch`. | **Sì** (`engine-feedback` leggero senza `engine-ink`, oppure con `engine-ink` se preferisci la segnatura screenshot). |

---

## 4. Piano Dettagliato a Fasi

Ogni fase segue strettamente: **TDD (rosso → verde)**, build/test **esclusivamente via `gradle-slots` MCP** (`--max-workers=2`, `-Pkotlin.daemon.jvmargs=-Xmx4096m`, `JAVA_TOOL_OPTIONS="-Duser.language=it -Duser.country=IT"`), verifica `SECRET_HITS=0`, e **review indipendente obbligatoria da un modello diverso dall'autore** (accessibilità 200%, RTL, chiaro/scuro, conformità `regole.md`).

### Fase 0 — Fondamenta Engine 4.0 R35 & Igiene Build
- **Obiettivo:** agganciare stabilmente il progetto a Fluid Engine R35 (`5616b73c`) e portare build e test esistenti in verde senza ancora alterare le funzionalità.
- **Attività:**
  - Aggiungere `gradlew text eol=lf` e `*.sh text eol=lf` in `.gitattributes`, assicurare LF e bit eseguibile su `gradlew`.
  - Aggiornare `engine.properties` (`engine.version=4.0.0-dev`, `engine.commit=5616b73`, `engine.channel=dev`, moduli allineati).
  - Fix obbligatorio 4.0 in `MainActivity.kt`: `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false` subito dopo `enableEdgeToEdge()`, `fluidFirstFrame()`, `EngineSettingsStore.lastKnown()` (`F8.72`).
  - Rimuovere `update/UpdateController.kt` e migrare a `rememberFluidUpdateController` / `FluidUpdateController` dell'engine.
  - Verificare compilazione e test (`:dsp:test`, `:app:testDebugUnitTest`, `:app:assembleDebug`) tramite `gradle-slots`.
- **Verifica & Review:** build verde, `engine-doctor` concettualmente coerente (commit + moduli), review indipendente modello incrociato.

### Fase 1 — Architettura 4.0, Icone 500, Aspetto, Permessi, Performance & i18n
- **Obiettivo:** risanare tutti i debiti tecnici e allineare l'intera ossatura UI alle regole non negoziabili di Fluid Engine 4.0.
- **Attività:**
  - **Navigazione:** sostituire il tab switching distruttivo con **`FluidTabPages`** dentro la radice dell'host (`FluidNavHost` / `FluidPageHost` per il dettaglio `SessionScreen` + `fractionToward`), tenendo vive le 4 schede e sospendendo il lavoro live con `LocalFluidRouteFront`.
  - **Icone peso 500:** migrare al 100% da `Icons.Rounded.*` a `FluidIcons` (al tratto su barre/righe, `FluidIcons.Filled` su tab bar e controlli play/stop).
  - **Aspetto completo:** sostituire la sezione manuale in `SettingsScreen` con **`fluidAppearanceSection`** (Sistema/Chiaro/Scuro, Nero assoluto AMOLED, `FluidAccentPicker` + colori dinamici, **cursore trasparenza vetro R35 `F8.134`**, luce in movimento, aptica).
  - **Permessi & Prima volta:** migrare `MeterController` su `rememberFluidPermission(FluidPermission.Microphone)` + `EngineFirstUseStore` (`LocalFluidFirstUseMemory`) + `FluidWelcomeSheet` per le novità 2.0.
  - **Fix bug & prestazioni:**
    - Fix range calibrazione `±30 dB` coerente con `Calibration.TRIM_RANGE_DB`.
    - Fix contrasto `LevelPalette.caution` (`#B64000` in chiaro).
    - Isolare lettura live 8 Hz / 23 Hz in `graphicsLayer()` dedicati + `fluidSettledSemantics`, eliminando ricomposizioni dell'intera schermata e allocazioni nel draw loop di `SpectrumChart`.
    - Logging pulito / gestione errori coda Room in `MeterEngine`.
  - **Localizzazione (se D-06):** estrarre tutte le stringhe UI in `res/values/strings.xml` (EN) + `res/values-it/strings.xml` (IT), formati numerici/date dipendenti da `LocalFluidChartLocale` / locale corrente invece di `Locale.ITALY` hardcoded.
- **Verifica & Review:** test unitari + primi test Robolectric di navigazione, permessi, calibrazione, locale IT/EN; review indipendente.

### Fase 2 — Salto Estetico R35 Completo & Esperienza Tablet (Tab S9)
- **Obiettivo:** rinnovare integralmente le 5 schermate adottando il linguaggio visivo R35 in modo organico e ottimizzato per telefono (360 dp) e tablet (Tab S9).
- **Attività per schermata:**
  - **`LiveScreen`:**
    - Quadrante dB basato su **`FluidGauge(value = { ... })`** (soglie 70/85 dB, `DigitMinIntervalMillis = 300 ms`, zero ricomposizioni) con indicatore picco/massimo integrato.
    - **`FluidGlassTabs`** (`F8.135`) per pesatura `dB(A) · dB(C) · dB(Z)` e costante `Fast · Slow` (zero ellissi a 360 dp / 200%).
    - **`FluidGlassButtonGroup`** (`F8.137`) per controlli rapidi (es. segna evento/marker acustico, azzera picco, timer rapido) + **`FluidGlassBadge`** (`F8.145`) per stato LIVE / dose.
    - Popover `MORPH` (`F8.140`) per spiegazione rapida pesature/soglie NIOSH-OSHA.
    - **`FluidActivityHost`** pillola di attività visibile in alto sulle altre schede mentre la misura è attiva.
    - Layout 2 colonne (`fluidColumns`) su tablet.
  - **`SpectrumScreen`:**
    - **`FluidGlassTabs`** (`Curva · Bande 1/3`), **`FluidGlassButtonGroup`** (picchi, freeze fotogramma), nota musicale e dominante in `FluidGlassBadge`, spettro + spettrogramma affiancati su tablet.
  - **`HistoryScreen`:**
    - Barra dichiarata **`toolbar { }`** con **selezione multipla (`selection { }`)** dove la tab bar si trasforma nella capsula azioni (elimina in blocco, esporta, confronta).
    - **`FluidExpandableSearch`** (`F8.142`) con chip filtro (`Oggi`, `> 70 dB`, `> 85 dB`, `Notturne`, `Con audio`).
    - **`FluidSelect` GOOEY** (`F8.145`) per ordinamento (Data, Leq più alto, Durata).
    - **`FluidGlassTabs`** per finestra temporale traccia live (`1 min · 5 min · 15 min · 1 h · Tutto`).
    - Swipe actions (`F8.152`) e context menu sulle righe + **`FluidListDetailScaffold`** su tablet (Storico + Dettaglio affiancati!).
  - **`SessionScreen`:**
    - Barra dichiarata **`toolbar { }`** + `ambient` + superfici in vetro + zoom dalla riga (`FluidTransitionSource`).
    - Grafico storico interattivo con scrubbing 1 dito (valore/ora) e 2 dita (delta dB) su stile `FluidLineChart`.
    - **`FluidShareSheet`** + **`FluidCheckbox`** (`F8.135`) per comporre l'export (CSV / **Report PDF `FluidPdf`** / **Card Immagine `FluidShareImageRenderer`**) + **`FluidDropletActionButton`** (`F8.143`) per azioni asincrone con esito sul posto.
    - Rinomina, note e **ricalibrazione sessione salvata** (ricalcolando dose NIOSH/OSHA) con **`FluidTextField` goccia `×`** (`F8.142`) + `FluidInputErrorPill` e **`FluidAlert` concentrico** (`F8.136`).
  - **`SettingsScreen`:**
    - **`FluidRulerDial`** (`Calibrazione (Pampa Sounds)`) ±30 dB a passi di 0,1 dB con doppio tocco su 0 + **`FluidGlassButtonGroup`** (`−1 / −0,1 / +0,1 / +1`).
    - Dialogo calibrazione con fonometro con **`FluidTextField` + `FluidInputErrorPill`** e **`FluidSweep` + `FluidFullScreenConfirmation`** (`F8.146`) alla conferma della taratura.
    - **`FluidSelect` GOOEY** per criterio dosimetria predefinito (NIOSH / OSHA) e sorgente microfono preferita (`Auto CDD` / `Unprocessed` / `Voice Recognition` / `Mic`).
- **Verifica & Review:** test Robolectric per tutti i componenti R35 a 360 dp, tablet, 200%, RTL, chiaro/scuro, `reducedMotion`; review indipendente.

### Fase 3 — Widget Home, Quick Settings Tile, Notifiche Live & Timer Notturno (D-02, D-05)
- **Moduli aggiunti:** `engine-widget`, `engine-notify` (+ `engine-health` se D-02 confermato).
- **Attività:**
  - `SoundsGlanceWidget` (`SizeMode.Exact`, `EngineWidgetGauge` + stato misura / ultima sessione + collegamento `updateAll` sui 5 campi di `EngineSettings` in `PampaSoundsApp` + `previewLayout` XML testato).
  - Vetrina widget `FluidWidgetShowcase` nelle impostazioni + `MeterTileService` (`TileService`) proposto con `FluidQuickTileCard`.
  - Migrazione di `MeterService` su `engine-notify` (`FluidNotify.install`, canale dedicato, Live Update Android 16 + avviso soglia rumore opzionale).
  - *(Se D-02 confermato)* Timer notturno (`FluidDurationWheel` + `FluidCountdownBadge`), profilo camera da letto (OMS 30 dB) e scrittura opt-in sessione sonno in Health Connect (`engine-health`, `WRITE_SLEEP`, pagina privacy e righe permessi `FluidHealthPermissionRows`, licenze `FluidHealthLicenses`).
- **Verifica & Review:** test budget widget (`130–354 dp`, 1×/1,3×/2×), test `RemoteViews` preview, test canali/Live Update, test Health Connect con `FluidMemoryHealthGateway`; review indipendente.

### Fase 4 — Audio, Riproduzione, Import File & Trascrizioni (condizionata a D-01)
- **Moduli aggiunti (secondo D-01):**
  - *Opzione A:* `engine-audio`, `engine-playback` (+ `media3-session`/`media3-exoplayer` 1.11.1 + `FluidPlaybackLicenses`), `engine-share-in`.
  - *Opzione B:* tutto quanto in A + `engine-transcript`.
  - *Opzione C:* solo `engine-share-in` (se desiderato per analisi DSP di file audio/CSV).
- **Attività:**
  - Room Migration v1 → v2 (schema esportato + `Migration` testata) per note sessione, tag, percorso audio associato, trascrizione (se B), dati timer.
  - Registrazione audio opt-in per sessione tramite `engine-audio` alimentato da `FluidPcmSource` collegato a `AudioCapture` (un solo `AudioRecord`!) + `FluidRecordingQualityRow` nelle impostazioni; riascolto in `SessionScreen` con `FluidAudioWaveform` / `FluidAudioTimeline` (incluso fix `F8.151`) + `FluidPlaybackController` (Media3, notifica, ±15 s, velocità, salta silenzi).
  - `ShareInActivity` con `engine-share-in` (`F8.154`/`F8.156`, verifica `ComponentCaller` e copie sicure) per analizzare con `:dsp` un file audio (WAV/M4A/MP3) o CSV condiviso da altre app.
  - *(Solo se Opzione B)* Modalità/sezione Registrazioni con `FluidVoiceRecorder` + vista trascrizione interattiva `FluidTranscriptView` (`engine-transcript`) + trascrizione tramite Aria (`AiAssistClient.dictate`).
- **Verifica & Review:** test `FluidPcmSource` / `FluidAudioRecorder` con sorgente finta, test `FluidPlaybackController.forTesting`, test `FluidShareIn` sicurezza URI, test migrazione Room 1→2; review indipendente.

### Fase 5 — Ecosistema Pampa: Account, Sync, Ricerca FTS4, Aria & Feedback (D-03, D-04, D-07)
- **Moduli aggiunti:** `engine-account`, `engine-account-ui`, `engine-sync`, `engine-revisions`, `engine-ai-bridge` (+ `engine-ai-ui`), `engine-search`, `engine-feedback`.
- **Attività:**
  - **Account & Aspetto condiviso:** `PampaAccountRow` in Impostazioni, avatar in toolbar (`rememberPampaAccountMenuAction`), aspetto condiviso con Pampa Store (`EngineSettingsStore.appearanceOrigin` / `F8.78`).
  - **Sync E2E (`engine-sync` + `engine-revisions`):** `FluidSyncHost` in `PampaSoundsApp`, spazio `sounds.sessions` per sincronizzare sessioni (metadati, statistiche A/C/Z, spettro medio, note, calibrazione) e risoluzione conflitti con `engine-revisions`.
  - **Ponte Aria / PampAI (`engine-ai-bridge` + `engine-ai-ui`):**
    - `SoundsToolHostProvider` (`AiToolHostProvider`, senza `android:permission`, controllo firma nativo) con tool sola lettura: `ultima_misura`, `elenco_sessioni`, `dettaglio_sessione`, `dose_giornaliera`, `confronta_sessioni`.
    - Tasto **«Chiedi ad Aria»** (`AiAssistClient`, testi rigorosamente conformi a F9.11: Aria = assistente, PampAI = app) su `SessionScreen` / `HistoryScreen` (previo coordinamento con `Fluid engine v4` per registrare `dev.pampa.pampasounds` in `AiAssistPolicy.DEFAULT`).
  - **Ricerca (`engine-search`):** indice FTS4 delle sessioni (nome, note, data, fascia dB) agganciato a `FluidExpandableSearch` + «Cerca in Pampa».
  - **Feedback (`engine-feedback`):** riga «Segnala un problema» in Informazioni + sezione diagnostica acustica pulita (`FluidReportSections`, senza audio né dati personali).
- **Verifica & Review:** test `SyncSpace` con `MemorySyncRelay` / `FakeSyncRelay`, test `SoundsToolHostProvider` con `BridgeCalls` finto, test `AiAssist` stati (`not_installed`, `consent_required`, `not_ready`, `done`), test FTS4 italiano; review indipendente.

### Fase 6 — QA Globale, Accessibilità 200%, RTL, Licenze & Sicurezza
- **Obiettivo:** certificare qualità da rilascio su tutta l'app prima del collaudo hardware.
- **Attività:**
  - Copertura test completa: `:dsp:test`, `:app:testDebugUnitTest` (unitari + Robolectric UI su tutte le schermate: Chiaro/Scuro, 100%/130%/200%, 360 dp & Tablet, RTL, `reducedMotion`, TalkBack).
  - Audit statico regole `regole.md`: zero `RoundedCornerShape`, zero colori/fontSize/tween scritti a mano, zero `Icons.Rounded.*` residui, `FluidIcons` 100%, tutte le licenze di terze parti in `fluidLicensesSection()`, `SECRET_HITS=0`.
  - Review finale indipendente (modello diverso dall'ultimo autore).

### Fase 7 — Collaudo su Dispositivo Reale (Tab S9 `R52X50DKRBW`) & Video README
- **Obiettivo:** giudicare in mano vetro, animazioni, microfono reale, widget e layout tablet, e registrare i video per il README.
- **Attività:**
  - Prenotare la finestra del Tab S9 (`R52X50DKRBW`) coordinandosi con `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)`.
  - Delegare l'agente sul **PC locale** (`environmentId: "0c1f503b-15df-4bc4-b7b1-2a6da10718fe"`, **GPT-6.2 Sol `xhigh`**): pre/post-check sola lettura (mai toccare `OctarineActivity`), installazione build, verifica reale di tutte le schermate (chiaro/scuro, 200%, orientamento portrait/landscape, widget, microfono, calibrazione, `FluidSweep`, `FluidSelect`, `FluidExpandableSearch`, `FluidGlassTabs`, `FluidDropletActionButton`, `FluidShareSheet`).
  - Registrazione video (`screenrecord` + estrazione `-fps_mode passthrough`) e ispezione fotogrammi tramite `google/gemini-4-neon` su OpenRouter.
  - Aggiornamento `README.md` (con licenze, architettura 4.0 e media) e preparazione `manifest.json` (solo su conferma di rilascio).
