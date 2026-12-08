# Stato Migrazione — Pampa Sounds → Fluid Engine 4.0 (R35)

**Ultimo aggiornamento:** 2026-12-08  
**Ramo:** `t3/fluid-engine-r35-migration`  
**Submodule `engine/`:** `5616b73c29e1872aaee6a30436ce9ab4d1bf52db` (`4.0.0-dev`, R35)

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
| **Fase 6** | Collaudo Reale Tab S9 (`R52X50DKRBW`) & Video README | 🔄 In corso | Gemini 4 Neon + Codex GPT-6.2 Sol (`xhigh`) | — | Prenotazione Tab S9 #1 in coda su `Fluid engine v4`; staging APK debug su PC locale (`614a3767...`) in preparazione del via libera |
