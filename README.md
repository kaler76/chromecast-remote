# TV Remote – telecomando per Chromecast con Google TV

App Android (Java, nessuna dipendenza esterna) che usa il protocollo **Android TV Remote v2**:
pairing TLS sulla porta 6467 con codice a 6 caratteri mostrato sul TV, comandi sulla 6466.

## Build
- **Android Studio**: File › Open › questa cartella › Build › Build APK(s).
- **GitHub**: fai push del repo, l'Action "Build APK" produce l'artefatto `TV-Remote-apk`.
- **Riga di comando** (SDK Android installato): `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.

## Uso
1. Telefono e Chromecast sulla stessa rete Wi‑Fi.
2. Avvia l'app → scegli il TV trovato in rete (o inserisci l'IP).
3. Inserisci il codice che compare sul TV.

Funzioni: D‑pad con ripetizione, OK, Indietro, Home, Power, Sorgente, Impostazioni, Assistente,
volume (anche coi tasti fisici del telefono), muto, play/pausa, avanti/indietro veloce,
avvio YouTube/Netflix/Prime/Disney+, tastiera (testo nel campo di ricerca del TV).
"Rifai abbinamento" nel menu TV rigenera il certificato client.
