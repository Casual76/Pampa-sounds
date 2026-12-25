# Stato — Pampa Sounds 1.2.0 pubblicata, su Fluid Engine 4.0 (R39.4)

**Ultimo aggiornamento:** 2026-12-25 (sera)  
**Ramo:** `t3/fluid-engine-r35-migration`  
**Submodule `engine/`:** `8ba111a768f9d6b7e8a6a01b7e440d30fae4619e` (tag `v4.0.0-r39.4`)

## Decisioni Confermate da Alessio (2026-12-07)
- **D-01:** Opzione C — Fonometro puro e snello; **sì `engine-share-in`** (`F8.154`/`F8.156`) per analisi DSP file audio/CSV; no `engine-audio`/`playback`/`transcript`.
- **D-02:** Escluso (`engine-health`).
- **D-03:** Incluso (`engine-account`, `engine-account-ui`, `engine-sync`, `engine-revisions`, aspetto Store `F8.78`).
- **D-04:** Escluso (`engine-ai-bridge` / `engine-ai-ui`).
- **D-05:** Incluso (`engine-widget`, `engine-notify`, Quick Settings Tile, Live Updates Android 16, pillola `FluidActivityHost`).
- **D-06:** Incluso (localizzazione IT/EN + Report PDF `FluidPdf` + Card Immagine `FluidShareImageRenderer` in `FluidShareSheet`).
- **D-07:** Escluso (`engine-search`, `engine-feedback`; ricerca Storico via `FluidExpandableSearch` in-app).

## Avanzamento Fasi

| Fase | Titolo | Stato | Autore | Revisore indipendente | Note |
|---|---|---|---|---|---|
| **Audit** | Ispezione repo, checkout R35, lettura `SKILL.md`/`CHANGELOG.md`, redazione `PIANO.md` & `STATO.md` | ✅ Completata | Gemini 4 Neon | — | Ambito confermato da Alessio |
| **Fase 0** | Fondamenta Engine 4.0 R35 & Igiene Build | ✅ Completata | Gemini 4 Neon | Codex GPT-6.2 Sol (`xhigh`) | Submodule `5616b73c`, `.gitattributes` LF, `engine.properties`, `MainActivity` 4.0, `FluidUpdateController` |
| **Fase 1** | Architettura 4.0, `FluidIcons` 500, Aspetto, Permessi, Perf & IT/EN | ✅ Completata | Gemini 4 Neon | Codex GPT-6.2 Sol (`xhigh`) | `FluidAdaptiveNavigation` + `FluidTabPages`, `fluidAppearanceSection` (+ `LocalFluidGlassMotionLight`, `F8.78`), `FluidPermission`, `FluidWelcomeSheet`, `graphicsLayer` + semantica ≤1 Hz, IT/EN completo; tutti i 6 rilievi risolti e build verde |
| **Fase 2** | Salto Estetico R35, Report PDF/Immagine & Layout Tablet | ✅ Completata | Gemini 4 Neon | Claude Opus 5.5 (`xhigh`) | `FluidGauge` (8 Hz isolato, soglie 70/85), `FluidGlassTabs`, `FluidRulerDial`, `FluidGlassButtonGroup`, `FluidExpandableSearch`, `FluidSelect`, `FluidDropletActionButton`, `FluidSelectionMark`, `FluidShareSheet` (CSV + PDF luce + Card 4:5/9:16/1:1), `FluidListDetailScaffold`, `fluidColumns`, Room v1→v2 (UUID `syncId` unico + soft-delete + `SoundsDatabaseMigrationTest` verde); tutti i rilievi risolti |
| **Fase 3** | Widget Glance, Quick Tile, Live Updates & `engine-share-in` | ✅ Completata | Gemini 4 Neon | Codex GPT-6.2 Sol (`xhigh`) | `engine-widget` (Glance reattivo + budget altezza 200% + `FluidWidgetShowcase` + `initialLayout` neutro + `previewImage`), Quick Tile `ACTIVE_TILE` 1 Hz, Live Updates Android 16 (chip ≤6 char + rollback FGS sicuro), pillola `FluidActivityHost` lifecycle-scoped, `engine-share-in` analisi DSP WAV/MediaCodec/CSV con ID atomici non collidenti, `LevelProcessor.finish`, validazione rigorosa e dBFS grezzi onesti; tutti i 20 rilievi risolti (50/50 test verdi) |
| **Fase 4** | Account Pampa, Aspetto Store & Sync Cifrata E2E | ✅ Completata | Gemini 4 Neon | Claude Opus 5.5 (`xhigh`) | `engine-account`, `engine-account-ui`, `engine-sync`, `engine-revisions`, aspetto Store `F8.78`, `PampaAccountSyncSealer` AEAD AES-256-GCM (K4 AAD, TOCTOU guard, anti-rollback, TTL 10s), `PampaAccountSyncRelay` (`/v1/sync/{collection}`, cap 64 KB/2 MB), `SoundsSyncCoordinator` (store SQLite isolato per account, `transitionMutex`, tracking `journaledUpdatedAt` immune a clock skew, wipe selettivo sicuro, repair M2, full-resync M6), `FluidVersionChoiceSheet`, segnalazione `PS-02` confermata in R36; tutti i 37 rilievi (7H/9M/13L/8N) risolti (87/87 test verdi) |
| **Fase 5** | QA Globale, Suite Robolectric (200%/RTL/Chiaro-Scuro) & Review Finale | ✅ Completata | Gemini 4 Neon | Codex GPT-6.2 Sol (`xhigh`) | Suite UI Compose Robolectric (`PampaSoundsUiMatrixTest` + `PampaSoundsTabletUiTest`: 200%, RTL speculare, Chiaro/Scuro/AMOLED, `reducedMotion`, `StateRestorationTester`+`recreate`, 2-pane `FluidListDetailScaffold` affiancato), `FluidAdaptiveNavigation` esterna a `FluidNavHost` (+ `FluidAdaptiveNavigationFullScreen` su `Routes.SESSION`: risolto bug reale overlap `FluidAnchoredBar` sopra top tab bar su tablet landscape), licenze terze parti IT/EN, `versionCode 7` / `1.2.0`, regole backup/extract `noBackupFilesDir`, hardening sync post-review (deadlock AB-BA, isolamento cross-account/store drain, wipe selettivo persistito, revisioni atomiche Room, cap 64 KiB); tutti gli 11 rilievi Codex risolti, 100/100 test verdi (20 suite), 0 warning Kotlin, APK Release R8 `6.66 MiB` + `lintVitalRelease` verde, `ENGINE_DIRTY=0`, `SECRET_HITS=0` |
| **Fase 6** | Collaudo Reale Tab S9 (`R52X50DKRBW`) & Video README | ✅ Completata | Gemini 4 Neon + Codex GPT-6.2 Sol (`xhigh`) | Gemini 4 Neon (audit visivo diretto su tutti gli screenshot e frame) | Collaudo reale completato in 2 giri su Galaxy Tab S9 (`R52X50DKRBW`, **0 crash / 0 ANR**, post-check 100% pulito `ROT=1`/`UROT=0`/`ZEN=1`/`IME=PixelBoard`/`font=1.0`/`night=no`/`/sdcard 87/88`/`REC=NO_REC`/`.debug` disinstallato); 4 rifiniture visive applicate (`674b038`, 101/101 test verdi, 0 warning, R8 `6.66 MiB`) e confermate su hardware reale nel Giro 2b (pulsanti Misura sopra la piega su `1280×800 dp`, pillola «In misura» nitida senza blur-morph, titolo Spettro/Impostazioni visibili con `toolbar = { title() }`, titolo widget 2×2 `Sounds`); 5 screenshot reali integrati in `README.md` (`docs/screenshots/`) + video showcase 24 s `2560×1600` (`47,29 fps`) pronto su `PC_fisso` (`D:\pampa-sounds-qa\media_g2\pampa_sounds_readme_g2.mp4`); submodule aggiornato a **R36 (`9ef28de4`)** con `PS-01`, `PS-02`, `PS-03` + verifica `FW-12` `accountId` in sealer/relay, APK release `1.2.0` (`versionCode 7`) firmato su `PC_fisso` (`pampa.jks`) pronto per la grande pubblicazione |
| **Fase 6 · R36** | Controllo visivo della build R36 sul Tab S9 (`PS-03`) | ✅ Completata (2026-12-09) | Claude Sonnet 5.5 (account terziario, `PC_fisso`) | Claude Opus 5.5 (orchestratore: revisione diretta dei 20 screenshot) | APK di debug R36 (`32b2c6d`, SHA-256 `97453b15…08f2f1927`) installato e poi disinstallato; finestra 14:23–14:45 CET concessa dal thread Fluid engine v4, con deroghe temporanee per l'orizzontale e per il testo al 200% (circa 25 s). Screenshot in verticale e in orizzontale, chiaro e scuro, testo al 100% e al 200%. **0 crash / 0 ANR**; `device_close` alle 14:28; post-check uguale al pre-check (`ROT=1`/`UROT=0`/`font=1.0` riletti anche dopo `device_close`, `navigation_mode=2`, `zen=0`, `night=no`, IME PixelBoard, `/sdcard` 88/89, nessun `screenrecord`). Esito: in orizzontale la barra della pagina (account, «Seleziona», indietro/condividi/«…», pillola «In misura», titolo agganciato) sta sotto la capsula delle schede senza sovrapporsi; il titolo grande resta visibile con la pillola di attività su Spettro, Storico, Impostazioni e nel dettaglio della sessione; il titolo agganciato sta nella sua riga al 100% (Storico a due colonne) e al 200% (sulle pagine a una colonna, a misura accesa, al suo posto c'è la pillola, come previsto da `PS-03`); al 200% le scritte delle schede sono intere o finiscono con «…» (`FT-02a`/`PN-02c`); le 4 rifiniture del Giro 2b reggono. `PN-02b` non verificabile: in app non c'è un tasto di vetro tondo disattivato. Nessuna modifica al codice: l'APK release firmato da `32b2c6d` resta valido |
| **R39** | Adozione R39, pulizia remota più sicura, una sessione per un solo account | ✅ Superata da R39.1 (2026-12-20) | Claude Opus 5.5 (orchestratore) | GPT-6.3 Astra, sette revisioni; i limiti rimasti sono elencati sotto | `initialFocus` per Note e Calibrazione (`E-168`). **Sincronizzazione:** un account nuovo si attiva solo quando lo Store conferma che non restano pulizie in sospeso; la pulizia annulla le sincronizzazioni in volo; contano come confermati solo gli id accettati dal server. Ogni sessione appartiene a un solo account, quello connesso quando la registrazione comincia: gli altri non la inviano, non la modificano e non la cancellano. Il proprietario è salvato su disco prima che la sessione entri in Room. Build completa `pampa-sounds-r39-final7`: 125/125 test su 21 suite, release R8 e lint verdi, APK release 7.117.550 byte (non firmato per la pubblicazione). I test nuovi falliscono sul codice precedente |
| **R39.1** | Adozione Fluid Engine R39.1 (`PS-04`, `E-209`) | ✅ Superata da R39.2; APK firmato il 21/12 (SHA-256 `ea6bb7b4…50a4d15`, codice 7), da non pubblicare | Gemini 4 Neon (orchestratore) | Tab S9 già verificato dal thread Fluid engine v4 (`sounds-ps04-v3.apk`, 16/16 letture verdi su 4 giri completi) | Sottomodulo aggiornato a `034738700f238d0ca5ce8a461f2d7fd9118a73e8` (`v4.0.0-r39.1`): risolve `PS-04` (vetro delle schede ferme dopo scorrimento pesante) ed `E-209` (rimosso il modello del telefono dalle richieste Account; allineato anche `UrlConnectionSyncHttp` in `PampaAccountSyncRelay.kt` a `User-Agent: FluidEngine-Account/1` con test loopback). Build completa Cloud VM `pampa-sounds-r391-e209`: **126/126 test verdi** (21 suite), 0 warning Kotlin, release R8 (`7.117.550` B, non firmato) e `lintVitalRelease` verdi, `ENGINE_DIRTY=0`. Nessuna trappola test (`ProfileVerifier` / `Message.Assistant.toString()`) presente nell'app |
| **R39.2** | Adozione R39.2 in vista della grande uscita | ✅ Superata da R39.4 (2026-12-25) | Claude Opus 5.6 (orchestratore) | — (nessuna modifica al codice dell'app) | Solo cambio di versione dell'engine; `versionCode` da 7 a **8**, `versionName` resta `1.2.0`. Build completa `pampa-sounds-r392-full`: 126/126 test su 21 suite, release R8 e `lintVitalRelease` verdi, APK release 7.133.934 byte (non firmato per la pubblicazione), `ENGINE_DIRTY=0` |
| **R39.4** | Engine della grande uscita, account chiuso, foglio di esportazione | ✅ Verificata su Cloud VM (2026-12-25) | Claude Opus 5.6 (orchestratore) | — (piccole correzioni, ognuna con un test che fallisce sul codice precedente) | **Account chiuso:** in Impostazioni titolo e riquadro, e in Misura il tasto, stanno sotto `PampaAccount.accountVisible`; tornano senza riavviare l'app. **Foglio «Esporta sessione»:** a 360 dp col testo al 200% il tasto copriva l'ultima voce e restava tagliato; ora il contenuto scorre. **Copia di prova:** si chiama «Pampa Sounds prova». **Moduli:** `engine-account-sync` ed `engine-account-testing` sono solo in `settings.gradle` e in `engine.modules`, perché le prove di `engine-account-ui` li nominano; non entrano nell'APK. Controllate a 360 dp, al 100, 130 e 200%, calibrazione, ricalibrazione, eliminazione, esportazione, Misura, Impostazioni e dettaglio della sessione: nessuna parola spezzata. Build completa `pampa-sounds-r394-full`: 128/128 test su 21 suite, release R8 e `lintVitalRelease` verdi, APK release 7.133.910 byte (non firmato per la pubblicazione), `ENGINE_DIRTY=0` |

## Limiti noti della sincronizzazione (R39)
Nessuna versione pubblica (fino alla `1.1.2`) contiene la sincronizzazione: i casi segnati «solo prove» riguardano solo chi ha installato la `1.2.0` su R36.

- Un account nuovo che entra, non viene mai confermato dallo Store e poi è scollegato da remoto può far sparire dal dispositivo le sessioni confermate dell'account precedente. Restano sul server.
- Una sessione registrata senza nessuno connesso passa al primo account che entra.
- Se l'account cambia fra l'avvio della misura e il suo primo salvataggio nel database, la sessione va al secondo.
- Se il disco non è scrivibile mentre si sceglie «Mantieni entrambe», la copia può essere inviata prima che il suo proprietario sia salvato.
- Solo prove: una sessione che la `1.2.0` su R36 ha registrato sotto due account può arrivare a quello sbagliato, se una copia era ancora da inviare al momento dell'aggiornamento o se una modifica non era stata registrata. Riprodotto il 24/12: vedi sotto.
- Solo prove: gli id segnati per errore dalla `1.2.0` su R36 non vengono ricontrollati (oltre 400 sessioni in un passaggio).
- Engine, `P-118` (in lista per R40): un'uscita da remoto rimasta a metà prima di R37 si perde se intanto è entrato un altro account.

## Aggiornamento dalla `1.2.0` su R36 (24/12/2026)
Provato eseguendo il vero coordinatore della `1.2.0` su R36 (`32b2c6d`) e poi quello attuale sugli stessi dati, in una copia di prova fuori dal repo. Risulta installata solo sul telefono di Alessio.

| Caso | Esito |
|---|---|
| Un solo account: sessioni sincronizzate, modificate senza rete, cancellate senza rete, mai inviate | ✅ Tutto conservato e inviato |
| Due account, cambio con la rete | ✅ Le modifiche fatte dopo l'aggiornamento restano al proprietario. Le copie che la vecchia versione aveva già passato all'altro account restano sul suo server |
| Cambio di account senza rete: la copia per il secondo account è ancora da inviare | ❌ Parte dopo l'aggiornamento, al primo rientro del secondo account |
| Nota scritta con la chiave bloccata, poi entra l'altro account | ❌ La nota arriva all'altro account, anche senza pulizia da remoto |

Nessuna correzione nel codice, perché i casi ❌ non possono nascere con la versione nuova. **Sul telefono:**
- L'aggiornamento integrato confronta solo il nome della versione: a chi ha già una `1.2.0` non propone la nuova. Va installata a mano.
- Alessio ha sempre usato un solo account (24/12): si aggiorna sopra la vecchia, senza perdere dati.
- Il caso dei due account resta un limite noto: nessun altro lavoro ora, si riguarda prima di aprire l'account al pubblico.
- Il codice 8 impedisce ad Android di tornare per sbaglio a un vecchio APK con codice 7.

## Controllo R39 sul Tab S9 (20/12/2026, 13:43–13:49)
APK debug da `ac95bf0`. Nessun crash o ANR, valori del tablet invariati; tastiera e fuoco in Note e Calibrazione a posto.

**Risolto in R39.1 (`PS-04`, commit `034738700f238d0ca5ce8a461f2d7fd9118a73e8`):** in 2 schermate su 16 su R39 i pannelli di vetro delle schede mancavano dopo scorrimento pesante in Impostazioni. Il thread Fluid engine v4 ha riprodotto il difetto 3/3 sul Tab S9, lo ha corretto in R39.1 (`PS-04`) e ha verificato la correzione direttamente con Pampa Sounds sul Tab S9 (`sounds-ps04-v3.apk`, SHA-256 `0E4FE575…`, **16/16 letture verdi su 4 giri completi**, schermate verificate a vista): nessun ulteriore giro sul tablet necessario.

Non verificati sul tablet con la R39: orizzontale e testo al 200% (coperti da Robolectric e già verificati su R36), «Annulla» in Calibrazione.

## Pubblicata: 1.2.0 (25/12/2026, 20:22)
Sì di Alessio: «Sì, pubblica tutto». L'ha pubblicata il thread Fluid engine v4 insieme alle altre app.

- **APK:** codice 8, commit e tag `35a0b7b` (`stable-pampa-sounds-v1.2.0`), 7.193.437 byte, SHA-256 `9321987f3453bbac68da3a98e9b5e3ef3fea4d2b4ebda4d34b52ce525f33460c`, riletto da GitHub uguale. Firmato da una build `clean` su `PC_fisso`, stesso certificato della `1.1.2`.
- **Copia:** `D:\pampa-sounds-qa\pampa-sounds-1.2.0-r39.4-fluidglass-release-signed.apk`. Gli altri APK 1.2.0 in quella cartella (codice 7, `1782cc95…`, `a8a9f7dc…`) sono superati.
- **`mapping.txt`** (per leggere i crash): `D:\pampa-uscita\apk\mapping\pampa-sounds.txt`, `pg_map_id` `bf182a98…2029`, lo stesso scritto dentro l'APK. A ogni firma va copiato subito da `%LOCALAPPDATA%\PampaSounds\build\app\outputs\mapping\release\`: il `clean` successivo lo cancella.
- **Prove sull'emulatore, fatte dal thread engine:** 20 installazioni da zero su 20, [aggiornamento dalla `1.1.2`](docs/qa/aggiornamento-1.1.2/README.md) senza perdite, 0 crash. Dopo la pubblicazione, dalla `1.1.2` col catalogo vero: installa, si apre, il ritocco di +1,0 dB resta.
- `main` è avanti del commit del publisher (`865138b`): sempre `git fetch` prima di spingere, mai forzare.

**Telefono di Alessio:** ha la vecchia `1.2.0` di prova (codice 7). Il nome della versione è lo stesso, quindi l'aggiornamento non viene proposto: va installata a mano, sopra.

## Prossimo giro
Niente è ancora iniziato. Nessuna versione decisa.

1. **Aggiornamento dentro l'app: due intoppi, presenti anche nella 1.2.0** (visti sulla `1.1.2`, controllati nel codice il 25/12). Stanno nell'engine e valgono per tutte le app che lo usano:
   - *Dopo l'aggiornamento l'app non si riapre.* Android chiude il processo e nessuno ascolta `MY_PACKAGE_REPLACED` per questo. Da Android 10 un'app in background non può aprirsi da sola: la strada è una notifica «aggiornata, tocca per aprire». Funzionerebbe già nel passaggio dalla 1.2.0 alla successiva, perché il ricevitore gira nella versione nuova.
   - *Dopo il primo consenso resta «Apri impostazioni».* `FluidUpdateController` resta su `NeedsPermission` e al ritorno nessuno ricontrolla `canRequestPackageInstalls()`. Un secondo tocco scarica e installa. Chi ha la 1.2.0 lo vedrà ancora una volta: la correzione vale dalla versione dopo.
2. **Icona nuova:** richiesta dal thread engine per il primo aggiornamento, ma non risulta un disegno per Pampa Sounds. In attesa del file.
3. **DataStore 1.1.7** è fissata in `versions-app.gradle`: quando l'engine passa a una versione uguale o più nuova, quella riga si toglie.
4. **`FluidGauge`** a 360 dp col testo al 200%: la legenda perde il valore della seconda soglia. In lista per la R40.
5. **Prima di aprire l'account al pubblico:** rivedere i limiti della sincronizzazione qui sopra, e rimettere le frasi tenute da parte in [`store/note-1.2.0.md`](store/note-1.2.0.md).
