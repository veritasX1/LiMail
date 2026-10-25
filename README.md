# LiMail

E-Mail für Android und Ubuntu nach dem Vorbild von Apple Mail – mit jedem normalen E-Mail-Konto (IMAP/SMTP).
Keine KI, keine Telemetrie, kein eigener Dienst: LiMail spricht nur mit den Mailservern des Nutzers.

Stand: Version 0.2c (25.10.2026), Android und Ubuntu.

## Was LiMail kann (Auswahl)

- Mehrere Accounts, „Alle Eingänge“, VIP, Markierungen in Farben, Konversationen, Kategorien (Wichtiges, Transaktionen,
  Neuigkeiten, Werbung) – nach festen Regeln auf dem Gerät, ohne KI
- Push über IMAP IDLE, offline lesen und schreiben (Postausgang), Senden widerrufen, Später senden, Erinnern, Nachfassen
- Suche mit UND/ODER/NICHT, „von:“, „an:“, „betreff:“ und Datumsbereichen; Sortieren nach Spalten
- Spam- und Blockiert-Einstellungen, Postfach-Verhalten je Account, Papierkorb endgültig leeren, Regeln, intelligente Postfächer
- S/MIME und OpenPGP (signieren, verschlüsseln, Autocrypt), entfernte Inhalte ab Werk blockiert, Zählpixel entfernt
- Gespeicherte E-Mails verschlüsselt auf dem Gerät, der Schlüssel im System-Schlüsselbund
- Deutsch, Englisch, Französisch

## Aufbau

- `android/` – Android-App (Kotlin, Jetpack Compose, Jakarta Mail)
- `linux/` – Ubuntu-App (Python, GTK 4, Libadwaita) und der gemeinsame Sprachkatalog `linux/limail/locale`
- `LiMaterial/` – gemeinsame Bausteine der Li-Apps (Bewegungen, Glas), als Quellordner eingebunden
- `shared/` – Hilfe, Klänge, Lizenzliste und erfundene Testdaten (Testkonten erika/bernd@limail.test)
- `docs/` – Beschreibungen und der Transparenzbericht je Veröffentlichung

## Bauen

Android: `cd android && ./gradlew assembleRelease` (JDK 17). Ohne eigenen `keystore.properties` wird mit dem Debug-Schlüssel signiert.

Ubuntu: `python3 linux/main.py` (GTK 4, Libadwaita, WebKitGTK 6). Tests: `python3 linux/tests/test_core.py`.

Anmeldung mit Google oder Microsoft (OAuth) braucht eigene Registrierungen: `linux/limail/oauth_clients.beispiel.json`
als `oauth_clients.json` daneben ablegen und ausfüllen. Ohne sie nutzt LiMail App-Passwörter.

## Lizenz

GPL-3.0 – siehe `LICENSE`. LiMaterial ebenfalls GPL-3.0 (`LiMaterial/LICENSE`).
