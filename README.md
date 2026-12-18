<p align="center">
  <img src="docs/bilder/symbol.svg" width="112" alt="">
</p>

<h1 align="center">LiMail</h1>

<p align="center">
  <b>E-Mail wie Apple Mail – mit jedem Konto, ohne Zählpixel, verschlüsselt auf dem Gerät.</b><br>
  Android und Ubuntu · IMAP/SMTP · ohne KI · ohne Telemetrie · GPL-3.0<br>
  <a href="https://lisoftware.de/limail/">lisoftware.de/limail</a>
</p>

<p align="center">
  <a href="https://github.com/veritasX1/LiMail/releases/download/v0.2f/LiMail-0.2f.apk"><b>⬇ APK herunterladen</b></a> · Android · Version 0.2f<br>
  <sub>SHA-256 f48a0c51700a5c00f32b20136f0d8e9618224fba8cb968eab2ecd7e9b200837d</sub><br>
  <a href="https://github.com/veritasX1/LiMail/releases/download/v0.2f/LiMail-0.2f-ubuntu.tar.gz"><b>⬇ Für Ubuntu herunterladen</b></a> · LiMail-0.2f-ubuntu.tar.gz<br>
  <sub>SHA-256 4d434dd88cb2df69500a5f6193cc5c811ee72afcb4650c7711e827b96fc28387</sub><br>
  <sub><a href="https://github.com/veritasX1/LiMail/releases">alle Versionen</a> · auch auf <a href="https://lisoftware.de/limail/">lisoftware.de/limail</a></sub>
</p>

<p align="center">
  <img src="docs/bilder/01-hero.jpg" width="820" alt="LiMail unter Ubuntu: drei Spalten mit Postfächern, Mailliste und einem geöffneten Rundbrief des Gartenvereins">
</p>

<p align="center">
  <img src="docs/bilder/02-dunkel.jpg" width="405" alt="Dunkel: Rundbrief im dunklen Erscheinungsbild, Zählpixel entfernt">
  <img src="docs/bilder/03-suche.jpg" width="405" alt="Suche: Treffer gelb markiert, in allen Postfächern oder auf dem Server">
</p>

<p align="center">
  <img src="docs/bilder/04-konversation.jpg" width="405" alt="Konversationen: Antworten stehen beieinander">
  <img src="docs/bilder/05-signiert.jpg" width="405" alt="Signiert: S/MIME-Signatur geprüft und angezeigt">
</p>

<p align="center">
  <img src="docs/bilder/06-widerrufen.jpg" width="405" alt="Nach dem Löschen erscheint unten „Widerrufen“">
</p>

## Was LiMail kann

LiMail bedient sich wie Apple Mail: auf Android wie auf dem iPhone, unter Ubuntu wie auf dem Mac mit drei Spalten.
Es spricht nur mit deinem eigenen Mailserver.

- **Was man jeden Tag braucht:** Postfächer, Entwürfe, Konversationen, Adressvorschläge und Signatur. Ohne Netz landet eine Mail im Postausgang und geht später raus.
- **Senden widerrufen** innerhalb von 10 Sekunden, **später senden** und **erinnern** an eine Mail.
- **Wischgesten** zum Archivieren, Markieren und Löschen.
- **Suche**, die schon beim Tippen findet – in allen Postfächern oder auf dem Server.
- **Kategorien** wie Werbung und Updates nach festen Regeln, nicht per KI. Ab Werk aus.
- **Zählpixel blockiert:** Entfernte Inhalte lädt LiMail erst, wenn du es für einen Absender erlaubst.
- **Verschlüsselt:** Mails liegen verschlüsselt auf dem Gerät. S/MIME und OpenPGP mit Autocrypt sind eingebaut.
- **Newsletter-Werkstatt** mit Vorlagen und Empfängergruppen.
- **Zusammenspiel:** aus einer Mail einen Termin in [LiCal](https://github.com/veritasX1/LiCal) oder eine Notiz in [LiNotes](https://github.com/veritasX1/LiNotes) machen – nur auf Tipp.
- **Widget** mit neuen Mails auf dem Android-Startbildschirm.

## Datenschutz

LiMail verbindet sich nur mit den Servern deines Mailkontos. Es gibt keinen LiMail-Dienst dazwischen,
keine KI und keine Statistik.

## Grundsätze

Alle Li-Apps folgen demselben Kompass:

- **Privatsphäre:** Deine Daten bleiben auf deinem Gerät oder deinem eigenen Server.
- **Kontrolle:** Jede Funktion lässt sich abschalten, nichts geschieht ungefragt.
- **Einfachheit:** Bedienung nach Apples Human Interface Guidelines.
- **Kostenlos für immer:** keine Käufe, keine Abos, keine Werbung, keine Telemetrie.

## Laden

- **Android:** APK unter [Releases](https://github.com/veritasX1/LiMail/releases) oder auf [lisoftware.de/limail](https://lisoftware.de/limail/).
- **Ubuntu:** Paket entpacken und `install.sh` ausführen. Die App erscheint im Anwendungsmenü.

## Aufbau

| Ordner | Inhalt |
|---|---|
| `android/` | Android-App (Kotlin, Jetpack Compose, Jakarta Mail) |
| `linux/` | Ubuntu-App (Python, GTK 4, libadwaita) und der gemeinsame Sprachkatalog `linux/limail/locale` |
| `LiMaterial/` | gemeinsame Bausteine der Li-Apps ([eigenes Repo](https://github.com/veritasX1/LiMaterial)) |
| `docs/` | Beschreibungen, u. a. das Zusammenspiel mit LiCal und LiNotes |

## Bauen

```sh
cd android && ./gradlew assembleRelease
```

## Lizenz

GNU General Public License, Version 3 ([LICENSE](LICENSE)).
Die öffentlichen Stände sind bereinigte Schnappschüsse, um private Daten zu schützen.

---

LiMail ist ein privates, nichtkommerzielles Projekt von LiSoftware und steht in keiner Verbindung zu Apple Inc. oder Google.
Genannte Namen gehören ihren Inhabern. Es werden keine Grafiken oder Schriften von Apple mitgeliefert.
Alle Bilder zeigen erfundene Beispieldaten.
