# Pampa Sounds

Un fonometro Android preciso e snello per misurare il rumore ambientale, costruito su
[Fluid Engine 4.0](https://github.com/Casual76/fluid-engine) (R39.2, Liquid Glass 4.0) con supporto
completo a telefono, tablet landscape/portrait e localizzazione Italiano / Inglese.

## Schermate (Galaxy Tab S9 — Fluid Engine 4.0)

| Misura dal vivo (Scuro) | Spettro 1/3 d'ottava e cascata (Scuro) |
|---|---|
| ![Misura dal vivo in tema scuro](docs/screenshots/live-dark.png) | ![Spettro e spettrogramma dal vivo](docs/screenshots/spectrum-dark.png) |

| Storico a due pannelli (Chiaro) | Esportazione PDF · Card · CSV | Widget Glance 2×2 |
|---|---|---|
| ![Storico a due pannelli su tablet](docs/screenshots/history-2pane-light.png) | ![Foglio esportazione Liquid Glass](docs/screenshots/export-sheet-light.png) | ![Anteprima widget Home Glance](docs/screenshots/settings-widget-light.png) |

## Cosa fa

- **Misura**: indicatore ad arco `FluidGauge` con soglie 70/85 dB, pesature IEC 61672 **dB(A)**,
  **dB(C)** e **dB(Z)**, costanti **Fast (125 ms)** e **Slow (1 s)**, Leq, minimo, massimo, picco,
  L10/L50/L90, dose NIOSH/OSHA e livelli di riferimento.
- **In background, Live Updates e Quick Tile**: la misura continua a schermo spento (`microphone`
  foreground service) con Android 16 Live Updates, pillola live `FluidActivityHost` in-app,
  riquadro rapido Quick Settings (`ACTIVE_TILE`) e widget Home Glance (`2×2`, `4×2`, `4×4`).
- **Spettro**: curva FFT a 8192 punti su asse logaritmico o bande a terzi d'ottava (IEC 61260),
  picco trattenuto, pausa/congela, frequenza dominante con nota musicale e spettrogramma a cascata
  da 20 secondi.
- **Storico, tablet 2-pane ed esportazione**: archivio Room con ricerca e ordinamento, vista
  affiancata lista+dettaglio su tablet (`FluidListDetailScaffold`), scrubbing interattivo al secondo,
  note, ricalibrazione post-misura, import/analisi DSP da file audio WAV/MP3/M4A/FLAC/OGG o CSV
  (`engine-share-in`), ed esportazione multi-formato in **Report PDF**, **Card Immagine** (4:5,
  9:16, 1:1) e **CSV**.
- **Account Pampa e Sync cifrata E2E** (non ancora aperti al pubblico): integrazione opzionale offline-first con Account Pampa,
  aspetto condiviso da Pampa Store, sincronizzazione cifrata AEAD AES-256-GCM delle sessioni e
  risoluzione conflitti (`FluidVersionChoiceSheet`).
- **Calibrazione**: taratura di base dalla CDD Android (UNPROCESSED: 94 dB SPL = −36 dBFS;
  VOICE_RECOGNITION: 90 dB SPL = RMS 2500/32768) più ritocco di precisione con righello aptico
  `FluidRulerDial` (±30 dB) o confronto diretto contro un fonometro di riferimento.

## Struttura

```
dsp/      Kotlin/JVM puro: FFT, pesature A/C (IEC 61672), Fast/Slow, statistiche, dose,
          bande 1/3 d'ottava (IEC 61260), calibrazione. Interamente testato su JVM.
app/      dev.pampa.pampasounds: cattura AudioRecord float, servizio/Live Updates/Quick Tile,
          Room v2, analisi Share-In, widget Glance, sync E2E Account Pampa, UI Fluid 4.0 R39.2.
engine/   submodule fluid-engine, agganciato al commit in engine.properties.
```

I livelli viaggiano e si salvano in **dBFS**; la calibrazione è una somma applicata in lettura
(`SessionEntity.offsetDb`), così ricalibrare non altera mai i dati grezzi.

## Compilare

Serve `local.properties` con `sdk.dir` (e le chiavi `pampa.*` per una release firmata).
Le cartelle di build su Windows stanno in `%LOCALAPPDATA%\PampaSounds\build`, fuori dalla cartella
sincronizzata da Google Drive.

```powershell
powershell -ExecutionPolicy Bypass -File engine\tools\engine-doctor.ps1 -AppRoot .
.\gradlew.bat --no-daemon :dsp:test :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease
```

## Pubblicare

`manifest.json` alla radice è quello che leggono il Pampa Store e l'aggiornamento in-app
(`BuildConfig.MANIFEST_URL` → `Casual76/Pampa-sounds`). La prima release la scrive il publisher
(skill `pampa-store-publish-direct`); il repository GitHub va creato prima.

## Licenza

Pampa Sounds è software libero: si distribuisce sotto la **GNU General Public License, versione 3**
(testo completo in [`LICENSE`](LICENSE)). Chi riceve l'APK ha diritto ai sorgenti, che sono questo
repository: <https://github.com/Casual76/Pampa-sounds>. Si possono leggere, modificare e ridistribuire
alle condizioni della GPL-3.0, con la stessa licenza.

**Perché GPL-3.0.** Dalla 3.0 il Fluid Engine contiene codice di
[LibrePods](https://github.com/librepods-org/librepods) (GPL-3.0): il comportamento dei pulsanti e delle
pagine non è più riscritto, è portato. Un'app che distribuisce l'engine è un'opera derivata, e va
distribuita con la stessa licenza. È la regola di tutte le app Pampa che usano l'engine.

Le opere di altri che l'APK porta con sé (il vetro di Kyant, Apache-2.0; i caratteri Inter, SIL OFL 1.1;
LibrePods) sono elencate nella pagina **Impostazioni › Informazioni** dell'app, con gli avvisi che le
loro licenze chiedono; i testi sono in [`engine/LICENSES/`](engine/LICENSES).
