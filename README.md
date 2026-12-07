# Atlante Cattura

App Android (Galaxy Tab S9 FE+, Android 11 o superiore) per raccogliere immagini da un atlante:

- **✂ Lazo con S Pen** – screenshot "congelato", cerchi l'immagine, la metti in coda; puoi cerchiarne più di una per schermata. **💾** salva tutta la coda insieme in `Immagini/Atlante/Lazo_data-ora/` (img_001.png, img_002.png…).
- **▶ Sfoglia automatico** – con un PDF aperto (Chrome, Drive, qualsiasi app): disegni il riquadro della pagina, l'app salva, scorre, aspetta e ripete fino alla fine. Cartella `Immagini/Atlante/Pagine_data-ora/`.
- **Importa PDF** – se il PDF è un file sul tablet, converte le pagine scelte in immagini nitide (`Immagini/Atlante/PDF_nome_data-ora/`).

Tutto resta sul tablet: niente internet, niente account.

## 1. Ottenere l'APK (senza Android Studio)

1. Su GitHub crea un nuovo repository (es. `atlante-cattura`, anche privato).
2. Dal PC: **Add file → Upload files** e trascina **tutto il contenuto** di questa cartella, compresa la cartella `.github` (se Windows la nasconde: Esplora file → Visualizza → Elementi nascosti). Conferma con *Commit changes*.
   Se la cartella `.github` non si carica: nel repository apri **Actions → set up a workflow yourself**, chiama il file `build.yml`, incolla il contenuto di `.github/workflows/build.yml` e conferma.
3. Vai nella scheda **Actions**: parte "Crea APK" (3–5 minuti). Quando è verde, in **Releases** trovi `AtlanteCattura.apk`.
4. Ogni modifica che carichi produce una nuova release; la chiave di firma è fissa, quindi gli aggiornamenti si installano sopra senza disinstallare.

## 2. Installare sul tablet

1. Apri la pagina Releases dal tablet e scarica `AtlanteCattura.apk`; aprilo e consenti l'installazione da browser se richiesto.
2. Apri l'app → **Apri impostazioni Accessibilità** → App installate → Atlante Cattura → attiva.
3. Se l'interruttore è grigio ("impostazione con limitazioni", normale per app non dal Play Store): nell'app tocca **Info app** → ⋮ in alto a destra → **Consenti impostazioni con limitazioni** → torna e attiva.

Compare un pannello sul bordo: ⋮⋮ per spostarlo (un tocco lo rimpicciolisce), ✕ per nasconderlo (riaprendo l'app ricompare), ✂ lazo, 💾 salva la coda (mostra quante immagini ci sono), ▶ sfoglia automatico (diventa ■ per fermare).

## 3. Consigli

- **Fuori dal lazo**: "Bianco" è il più comodo per il Notebook (niente sfondi neri in tema scuro). "Nessuna maschera" tiene l'intero riquadro, utile se il lazo rischia di tagliare le didascalie.
- **Sfoglia automatico**: prova prima con *Pagine massime = 3*. Se le pagine si sovrappongono o ne salta una, regola l'**ampiezza del trascinamento**; se il lettore sfoglia a pagine orizzontali scegli "verso sinistra". Si ferma da solo quando lo schermo non cambia più.
- Alcune app bloccano gli screenshot (contenuti protetti): in quel caso la cattura esce nera o fallisce.
- Nel Notebook importa le immagini scegliendo la cartella in Galleria: i nomi numerati mantengono l'ordine.

## Se qualcosa non funziona

Nell'app, sezione **5 · Diagnostica**: "Prova la coda" verifica il salvataggio, e il registro mostra gli errori. "Copia la diagnostica" la copia per incollarla in chat.

## Struttura

- `CaptureService.kt` – pannello flottante, screenshot, lazo, sfoglia automatico (servizio di accessibilità)
- `LassoCanvas.kt` – disegno del lazo (con passaggio automatico alla S Pen se appoggi il palmo)
- `Imaging.kt` – ritaglio e confronto pagine
- `Store.kt` – coda e salvataggio in Galleria
- `MainActivity.kt` – impostazioni, importazione PDF, diagnostica
- `Diag.kt` – registro errori
