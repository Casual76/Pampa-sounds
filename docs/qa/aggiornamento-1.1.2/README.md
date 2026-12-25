# Prova: aggiornamento dalla 1.1.2 pubblica alla 1.2.0 firmata (5 minuti)

**Domanda:** chi ha la `1.1.2` e aggiorna, ritrova sessioni e impostazioni?
**Dove:** solo un emulatore. Mai il Tab S9, mai un telefono: ogni comando porta `-s $E`.

| APK | Codice | SHA-256 |
|---|---|---|
| [`pampa-sounds-1.1.2.apk`](https://github.com/Casual76/Pampa-sounds/releases/download/stable-pampa-sounds-v1.1.2/pampa-sounds-1.1.2.apk) | 6 | `0f5c5d33125ff19a0902f74666432b6b2070419694bb53bdb6eb84749af8fef4` |
| `D:\pampa-sounds-qa\pampa-sounds-1.2.0-r39.4-fluidglass-release-signed.apk` | 8 | `9321987f3453bbac68da3a98e9b5e3ef3fea4d2b4ebda4d34b52ce525f33460c` |

L'APK della 1.2.0 si legge e basta: non si sposta, non si rinomina, non si ricostruisce.

## 0 · Preparazione (PowerShell)

```powershell
$E = "emulator-5554"            # controllare con: adb devices
$P = "dev.pampa.pampasounds"
$Q = "D:\pampa-sounds-qa\aggiornamento-1.1.2"
$NEW = "D:\pampa-sounds-qa\pampa-sounds-1.2.0-r39.4-fluidglass-release-signed.apk"
New-Item -ItemType Directory -Force "$Q\prima","$Q\dopo" | Out-Null
Invoke-WebRequest "https://github.com/Casual76/Pampa-sounds/releases/download/stable-pampa-sounds-v1.1.2/pampa-sounds-1.1.2.apk" -OutFile "$Q\pampa-sounds-1.1.2.apk"
Invoke-WebRequest "https://raw.githubusercontent.com/Casual76/Pampa-sounds/t3/fluid-engine-r35-migration/docs/qa/aggiornamento-1.1.2/confronta.py" -OutFile "$Q\confronta.py"
Get-FileHash "$Q\pampa-sounds-1.1.2.apk", $NEW    # devono essere le due impronte qui sopra
adb -s $E shell getprop ro.kernel.qemu            # deve dire 1: e' un emulatore
adb -s $E shell pm path $P                        # non deve dire niente: app non installata
adb -s $E root                                    # serve per copiare i dati; vedi la nota in fondo
```

Emulatore in italiano. Se il sistema è scuro si vede meglio che il tema «Chiaro» resta:
`adb -s $E shell cmd uimode night yes`.

## 1 · Riempire la 1.1.2

```powershell
adb -s $E install "$Q\pampa-sounds-1.1.2.apk"
adb -s $E shell pm grant $P android.permission.RECORD_AUDIO
adb -s $E shell monkey -p $P -c android.intent.category.LAUNCHER 1
```

1. **Misura:** «Avvia la misura», 15 secondi, «Ferma e salva». Poi un'altra di circa 8 secondi. Sotto i 3 secondi la sessione non si salva.
2. **Storico:** aprire la prima, «Altro» → «Rinomina» → `Prova aggiornamento`.
3. **Spettro:** «Bande 1/3 d'ottava».
4. **Impostazioni:** «+1,0» due volte (ritocco +2,0 dB), pesatura **C**, costante **Slow**, «Schermo acceso durante la misura» **spento**, tema **Chiaro**, «Vibrazioni» **spente**.
5. Schermate di Storico, della sessione rinominata e di Impostazioni, poi copiare i dati ad app ferma:

```powershell
adb -s $E shell am force-stop $P
adb -s $E pull /data/data/$P/databases "$Q\prima\"
adb -s $E pull /data/data/$P/files/datastore "$Q\prima\"
adb -s $E shell dumpsys package $P | Select-String "versionCode","firstInstallTime","userId=","RECORD_AUDIO: granted"
```

## 2 · Aggiornare

```powershell
adb -s $E logcat -c
adb -s $E install -r $NEW                         # atteso: Success. Mai disinstallare, mai -d
adb -s $E shell dumpsys package $P | Select-String "versionCode","firstInstallTime","userId=","RECORD_AUDIO: granted"
adb -s $E shell monkey -p $P -c android.intent.category.LAUNCHER 1
```

Atteso: `versionCode` da 6 a 8; `firstInstallTime`, `userId` e il permesso del microfono come prima.

## 3 · Guardare la 1.2.0

| Dove | Atteso |
|---|---|
| Prima apertura | Nessun blocco. Compare **una volta** il foglio «Novità di Pampa Sounds»: chiuderlo |
| Storico | Due sessioni, una si chiama `Prova aggiornamento`; stessa durata, Leq e massimo di prima |
| Sessione rinominata | Si apre, con grafico nel tempo, livelli, esposizione e dettagli; «Calibrazione» con lo stesso valore di prima |
| Impostazioni | Ritocco **+2,0 dB**, **dB(C)**, **Slow**, schermo acceso **spento**, tema **Chiaro**, vibrazioni **spente** (ora la voce è «Aptica») |
| Spettro | «Bande 1/3» scelte: si vede dopo aver avviato una misura, quindi al passo 4 |

Stesse tre schermate di prima. **Prima di toccare altro**, copiare i dati e confrontare:

```powershell
adb -s $E shell am force-stop $P
adb -s $E pull /data/data/$P/databases "$Q\dopo\"
adb -s $E pull /data/data/$P/files/datastore "$Q\dopo\"
python "$Q\confronta.py" "$Q\prima" "$Q\dopo"     # atteso: ESITO: niente perso
```

## 4 · L'app funziona ancora

Riaprire (il foglio delle novità **non** torna), misurare 5 secondi, guardare Spettro, «Ferma e salva»: in Storico le sessioni sono tre. Poi:

```powershell
adb -s $E logcat -b crash -d                      # atteso: niente su dev.pampa.pampasounds
adb -s $E uninstall $P                            # solo sull'emulatore
adb -s $E shell cmd uimode night no               # se era stato cambiato
```

## 5 · Prima installazione (1 minuto)

Con DataStore 1.1.1 l'app poteva chiudersi alla primissima apertura; il file firmato ha la 1.1.7.

```powershell
adb -s $E logcat -b crash -c
adb -s $E install $NEW
1..5 | ForEach-Object { adb -s $E shell pm clear $P; adb -s $E shell monkey -p $P -c android.intent.category.LAUNCHER 1; Start-Sleep 6 }
adb -s $E logcat -b crash -d                      # atteso: niente su dev.pampa.pampasounds
adb -s $E uninstall $P
```

Atteso: ogni volta si apre col foglio di benvenuto.

## Esito

**Passa** se il confronto dice «niente perso», la tabella torna tutta e non ci sono crash. Altrimenti fermarsi, lasciare l'emulatore com'è e mandare schermate, cartelle `prima` e `dopo` e `logcat -b crash`.

**Non sono errori:**
- «Nessun segnale dal microfono» e livelli bassissimi: nell'emulatore il microfono dà silenzio. Non serve accendere quello del PC, contano i valori uguali prima e dopo.
- «Account Pampa · L'Account Pampa si usa con Pampa Store» e il tasto account in Misura: compaiono dove Pampa Store non è installato.
- `adb root` rifiutato: è un'immagine con Play Store. Usarne una «Google APIs»; se non c'è, saltare le copie e il confronto e scriverlo nell'esito, valgono le schermate.

**Non coperto:** il tasto «Aggiorna» dentro la `1.1.2`, che legge il manifest pubblico e quindi si può provare solo dopo la pubblicazione.
