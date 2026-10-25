# LiMail 0.2c – Transparenzbericht

> **Entwurf** von Michelle (Testerin), 25.10.2026. Olaf sieht ihn an, bevor er veröffentlicht wird.

Diesen Bericht gibt es zu jeder Veröffentlichung von LiMail. Er zeigt, was die App mit dem Netz macht, welche Rechte sie hat, woraus sie besteht und wie sie den **Wertekompass von LiSoftware** einhält. Für jede Aussage gibt es einen Nachweis. Geprüft hat die Testerin des Projekts, nicht der Entwickler, und alle Nachweise sind am 25.10.2026 neu erhoben.

**Geprüfte Fassungen**
- Android: `LiMail_0.2c-release.apk`, versionCode 28, Paket `io.github.veritasx1.limail`, targetSdk 35. SHA-256 `1f05242d3fa8069b6db30e1c19bbd89778d170024d110a274e9192f14fdcd7cc`.
- Ubuntu: Quelltextstand vom 25.10.2026 (Python, GTK 4, libadwaita).

## 1. Kurz gesagt

- Keine Werbung, keine Käufe, keine Abos, kein Konto bei LiSoftware.
- Keine Tracker, keine Analyse, keine Absturzberichte, weder an uns noch an Dritte.
- Keine KI. Die App enthält kein Modell und lädt auch keins nach.
- LiMail spricht nur mit **deinem** Mailserver und mit Diensten, die **du** auswählst.
- Mails liegen verschlüsselt auf dem Gerät. Es gibt kein Cloud-Backup.

## 2. Netzverbindungen

| Wann | Wohin | Wozu | Abschaltbar |
|---|---|---|---|
| Abrufen und Senden | dein IMAP- und SMTP-Server, immer verschlüsselt (TLS oder STARTTLS als Pflicht) | Mails abrufen und senden | Abruf „Manuell“, Account vorübergehend ausschalten |
| Account einrichten | bei bekannten Anbietern (eingebaute Liste) **nichts**. Sonst nur die **eigene** Domain: Autoconfig über https (`autoconfig.<domain>`), MX- und SRV-Einträge über das DNS des Geräts, zuletzt Versuche mit `imap.`/`smtp.`/`mail.<domain>`. Kein fremder Verzeichnisdienst | Servereinstellungen finden | nur beim Einrichten; bei „Manuell“ wird nichts abgefragt |
| Nur wenn du es wählst | Google (`accounts.google.com`, `oauth2.googleapis.com`) bzw. Microsoft (`login.microsoftonline.com`) | Anmelden ohne Passwort (OAuth). Die Rückkehr läuft über `127.0.0.1` auf dem eigenen Gerät | ein Angebot, nie Pflicht; App-Passwort und eigener Server gehen immer |
| Nur auf Tipp | entfernte Bilder einer Mail | Anzeige | ab Werk gesperrt; Zählpixel bleiben immer gesperrt; unverschlüsselte http-Bilder werden nie geladen |
| Nur auf Tipp | Abmelde-Adresse einer Mailingliste | Abmelden | die Rückfrage nennt das Ziel |

**Gemessen am Android-Gerät (25.10.):** Während eines Abgleichs habe ich die Verbindungen der App 70-mal ausgelesen (`/proc/net/tcp`, `tcp6`, `udp`, `udp6`, gefiltert auf die Benutzerkennung der App). In allen 197 Treffern gab es genau **ein** Ziel, den Mailserver auf Port 993 (IMAPS). Andere Ziele kamen nicht vor. DNS-Abfragen laufen auf Android über einen Systemdienst und lassen sich keiner App zuordnen. *(Gemessen an der Abnahme-Fassung 0.2c mit dem Testkonto. Sie ist wie das Release gebaut, nur unter eigenem Paketnamen, damit keine echten Mails berührt werden.)*

**Gemessen unter Ubuntu (25.10.):** Ich habe fünf Testreihen (Kern, echtes Fenster, Verschlüsselung, OAuth, Newsletter) unter `strace -f` laufen lassen und dabei jedes `connect` und `sendto` aller Prozesse mitgeschnitten. Es gab **227 Netzverbindungen, alle zum eingebauten Testserver auf 127.0.0.1**, keine einzige DNS-Abfrage und kein IPv6. Lokale Verbindungen gingen nur an D-Bus, die Bedienungshilfen, WebKits Hilfsprozesse und gpg-agent.

**Alle Netzadressen in der Android-App.** Ich habe die Zeichenketten beider dex-Dateien der Release-APK ausgelesen. Gefunden habe ich die oben genannten Dienste (Autoconfig, Google- und Microsoft-Anmeldung samt ihrer Berechtigungsangaben `mail.google.com` und `outlook.office.com`, `127.0.0.1` für die Rückkehr der Anmeldung). Der Rest sind Adressen aus Bibliotheken, die nie aufgerufen werden: Namensräume (`w3.org`, `xmlpull.org`), Lizenz- und Hilfeverweise in Fehlermeldungen (`slf4j.org`, `bouncycastle.org`, `apache.org`, `developer.android.com`, `issuetracker.google.com`, `youtrack.jetbrains.com`, `goo.gle`). Die Hilfe und die Newsletter-Vorlagen enthalten nur Beispieladressen (`beispiel.de`).

**Zertifikate:** LiMail prüft das Zertifikat des Servers wie das System. Für einen eigenen Server mit selbst erstelltem Zertifikat kannst du dieses **eine** Zertifikat ausdrücklich annehmen. LiMail merkt es sich dann und meldet sofort, falls es sich ändert. Einen Modus „allen Zertifikaten vertrauen“ gibt es nicht, und eine ungeschützte Verbindung gibt es nur in den Tests.

**Web-Ansicht (Android):** Safe Browsing ist aus. Sonst würde jeder angetippte Link an Google gemeldet. Die Nutzungsstatistik des System-WebView ist abgeschaltet (`android.webkit.WebView.MetricsOptOut` im Manifest des Releases).

## 3. Berechtigungen (Android)

Aus dem Manifest der Release-APK (`aapt2 dump permissions`):

| Berechtigung | Wozu | Wann gefragt |
|---|---|---|
| INTERNET, ACCESS_NETWORK_STATE | Mailserver erreichen, Rückkehr ins Netz erkennen | – (Systemrecht) |
| POST_NOTIFICATIONS | Mitteilungen über neue Mails | beim ersten Start, abschaltbar |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_REMOTE_MESSAGING | „Push“: Verbindung zum Server offen halten (stille Daueranzeige) | nur bei Abruf „Push“ |
| RECEIVE_BOOT_COMPLETED, WAKE_LOCK | Abruf, „Erinnern“ und „Später senden“ nach einem Neustart wieder einplanen | – |
| READ_CONTACTS | Absenderfotos aus **deinen eigenen** Kontakten | erst beim Einschalten von „Kontaktfotos“, ab Werk aus |

Dazu kommt eine App-eigene Berechtigung von AndroidX (`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`), die nur die App selbst hat.

**Nicht** angefordert werden Standort, Kamera, Mikrofon, Speicher und Fotos (Anhänge gehen über die Systemauswahl), Telefon und Konten.

**Backup:** aus (`allowBackup=false`, dazu Regeln für die Datenübertragung). **Unverschlüsseltes http:** nicht erlaubt.

**Von außen erreichbar** sind sieben Bausteine. Das sind das Teilen- und `mailto:`-Ziel (damit andere Apps eine Mail an dich übergeben können), das Widget mit seiner Einrichtung, zwei Systemdienste, die nur Android selbst binden darf (`BIND_REMOTEVIEWS`, `BIND_JOB_SERVICE`), und zwei Diagnose-Empfänger von AndroidX, die nur mit der Systemberechtigung `DUMP` erreichbar sind (die haben nur das System und die Shell).

## 4. Bibliotheken

Diese Liste zeigt die App auch selbst unter **Einstellungen › Lizenzen** an, samt vollständigem Lizenztext. LiMail selbst steht unter **GPL-3.0-or-later**.

**Android**

| Bibliothek | Version | Lizenz | Wozu |
|---|---|---|---|
| SQLCipher for Android | 4.6.1 | BSD (Zetetic LLC) | verschlüsselte Datenbank auf dem Gerät |
| Angus Mail / Jakarta Mail | 2.0.3 / 2.1.3 | EDL-1.0 / EPL-2.0 / GPL-2.0 WITH Classpath-exception-2.0 | IMAP und SMTP |
| Angus Activation / Jakarta Activation | 2.0.2 / 2.1.3 | EDL-1.0 | MIME-Typen |
| Bouncy Castle (bcprov, bcpkix, bcpg, bcutil) | 1.82 | MIT (Bouncy Castle) | S/MIME und OpenPGP |
| PGPainless | 1.7.7 | Apache-2.0 | OpenPGP |
| dnsjava | 3.6.3 | BSD-3-Clause | Server finden (MX/SRV) über das DNS des Geräts |
| jsoup | 1.18.3 | MIT | E-Mails sicher aufbereiten |
| Compose Rich Editor | 1.0.0-rc13 | Apache-2.0 | Formatieren beim Verfassen |
| Ksoup | 0.5.0 | Apache-2.0 | HTML im Editor |
| JetBrains Markdown | 0.7.3 | Apache-2.0 | vom Editor genutzt |
| Kotlin, kotlinx.coroutines, JetBrains Compose | 2.1.21 / 1.8.0 / 1.8.2 | Apache-2.0 | Programmiersprache und Oberfläche |
| Android Jetpack (androidx.*, Compose, Glance, WorkManager …) | BOM 2025.06.00 | Apache-2.0 | Oberfläche, Widget, Hintergrundarbeit |
| Protocol Buffers (in Glance) | 1.1.1 | BSD-3-Clause | Widget |
| JSpecify, JSR-305, JetBrains Annotations, Guava ListenableFuture | 1.0.0 / 3.0.2 / 23.0.0 / 1.0 | Apache-2.0 | nur Anmerkungen im Code |
| SLF4J API | 1.7.36 | MIT | von PGPainless genutzt |

**Ubuntu.** LiMail bringt hier keine eigenen Bibliotheken mit, sondern nutzt nur Pakete aus Ubuntu:

| Paket | Lizenz | Wozu |
|---|---|---|
| GTK 4, libadwaita, GLib, Pango, GdkPixbuf | LGPL-2.1-or-later | Oberfläche |
| WebKitGTK | LGPL-2.0 / BSD | E-Mails anzeigen |
| libsecret | LGPL-2.1-or-later | Passwörter und Schlüssel im GNOME-Schlüsselbund |
| PyGObject | LGPL-2.1-or-later | Python-Anbindung |
| python3-cryptography | Apache-2.0 / BSD | verschlüsselte Datenbank |
| Graphene | MIT | Grafik der Oberfläche |
| Python 3 | PSF-2.0 | Programmiersprache |
| GnuPG, OpenSSL, poppler-utils | GPL-3.0 / Apache-2.0 / GPL-2.0 | OpenPGP, S/MIME, PDF-Vorschau (als Programme aufgerufen) |

## 5. Tracker

**Keine.** Ich habe alle 11 970 Klassen der Release-APK mit `dexdump` ausgelesen und nach 46 bekannten Paketen gesucht: Tracker, Analyse, Absturzmelder, Werbung, Bezahlung und KI. Darunter waren Firebase, Google Play Services, Crashlytics, Facebook, Sentry, AppsFlyer, Adjust, Mixpanel, ACRA, Amplitude, Segment, Bugsnag, OneSignal, Huawei HMS, AppLovin, Unity Ads, Google Ads, Play Billing, RevenueCat, PostHog, ML Kit, TensorFlow Lite, ONNX Runtime, MediaPipe und PyTorch. Ergebnis: **0 Treffer.** Auch keine der zugehörigen Netzadressen kommt vor (Abschnitt 2).

*Grenze dieser Prüfung:* Das Release ist verkleinert (R8). Eigener Code und Teile von AndroidX tragen dadurch Kurznamen. Bekannte Tracker-Bibliotheken behalten ihre Paketnamen in aller Regel, und keine davon steht in der Abhängigkeitsliste.

**KI:** Die APK enthält keine Modelldateien (gesucht nach `.tflite`, `.onnx`, `.pt`, `.gguf`, `.mlmodel`, `.pb`, `.bin`). Die einzige `.bin`-Datei, `DebugProbesKt.bin`, ist ein Hilfsbaustein von kotlinx.coroutines. Kategorien, Spam-Filter und Nachfassen arbeiten mit festen Regeln und mit dem, was du der App selbst beibringst. Es gibt keine statistische Textanalyse und keinen Dienst im Netz.

## 6. Abgleich mit dem Wertekompass

Der Kompass gilt für alle Projekte von LiSoftware. Widersprechen sich zwei Werte, gewinnt der obere.

| Wert | Erfüllt? | Nachweis |
|---|---|---|
| **1. Privatsphäre:** keine Datensammlung, keine Telemetrie, keine Tracker; Daten verschlüsselt auf dem Gerät, kein Cloud-Backup | ✔ | Abschnitte 2, 3 und 5. SQLCipher bzw. AES-GCM auf dem Gerät, Schlüssel im Android-Keystore bzw. GNOME-Schlüsselbund. Backup aus. Blindkopien verlassen nie das Gerät, auch nicht beim Umleiten (seit 25.10.). |
| **2. Kontrolle:** alles abschaltbar, nichts ohne Zustimmung, Netz nur, wenn die Aufgabe es braucht | ✔ | Abruf „Manuell“, Account vorübergehend aus, Bilder erst auf Tipp, Kontaktfotos erst auf Wunsch. Blockieren, Löschfristen und unter Ubuntu der Spam-Filter sind abschaltbar; eine Löschfrist zählt erst ab dem Löschen, nicht ab dem Eintreffen der Mail. |
| **3. Einfachheit:** Apples Bedienkonzept (HIG), Bedienungshilfen | ⏳ teilweise | Bedienung nach Apple Mail (iOS 27 / macOS 27), am iPhone verglichen. Noch offen: der Umbau auf Liquid Glass (Abschnitt 7). |
| **4. Kostenlos für immer:** keine Käufe, keine Abos, keine Werbung | ✔ | keine Bezahl- oder Werbebibliothek (Abschnitt 5), GPL-3.0-or-later |
| **KI** ab Werk aus, kein Modell, keine KI-Dienste im Netz | ✔ | Abschnitt 5 |
| **Dienste Dritter** nur als Angebot | ✔ | Google- und Microsoft-Anmeldung freiwillig. App-Passwort und eigener Server gehen immer. |
| **Transparenz:** offener Quelltext, dieser Bericht | ✔ mit dieser Veröffentlichung | öffentliches Repository, Bericht im Repository |

## 7. Bekannte Grenzen

- **Gestaltung:** Vorbild sind iOS 27 und macOS 27 mit Liquid Glass. Einige Bildschirme haben noch Bauteile im Stil von iOS 18, zum Beispiel der Auswahlmodus in einem Postfach. Der Umbau läuft.
- **System-WebView:** Die Komponente, die HTML-Mails anzeigt, gehört zu Android und wird von Google aktualisiert. LiMail schaltet darin ab, was sich abschalten lässt: Netz ohne Zustimmung, Safe Browsing und die Nutzungsstatistik.
- **DNS bei der Kontoeinrichtung (Android):** Die MX- und SRV-Abfragen gehen an den DNS-Server deines Netzes. Ein in Android eingestelltes „Privates DNS“ wird dafür nicht benutzt.
- **Google- und Microsoft-Anmeldung:** Damit die Anmeldung funktioniert, trägt die App die Kennung „LiMail“ bei Google bzw. Microsoft in sich. Bei Desktop- und Handy-Apps ist sie nach Googles Regeln kein Geheimnis. LiMail schickt sie nur mit, wenn du dich dort anmeldest.
- **Verschlüsselte Mails in der Suche:** Verschlüsselte und signierte Mails öffnet LiMail mit deinen eigenen Schlüsseln, damit du sie durchsuchen kannst. Der Suchindex liegt verschlüsselt auf dem Gerät. Apple schließt solche Mails ab Werk von der Suche aus. Wir haben uns bewusst anders entschieden, weil das Gerät sie ohnehin entschlüsseln kann (Olaf, 25.10.2026).
- **Umleiten (Ubuntu):** Beim Umleiten bleibt der ursprüngliche Absender stehen, wie bei Apple. Manche Mailserver lehnen das ab. LiMail sagt dann, dass du die Mail stattdessen weiterleiten kannst.

---
Erstellt von Michelle 🔵 (Testerin). Die Rohdaten liegen beim Bericht: Rechte und Manifest (`aapt2`), Klassen- und Adressliste der APK, Tracker-Suche, Netzmitschnitt Android, Zusammenfassung des `strace`-Mitschnitts unter Ubuntu und die Prüfsumme der APK.
