# LiMaterial

Materialstufen für Unschärfe und Transparenz wie iOS 18 (ultraThin, thin, regular, thick, chrome), gemeinsam für die Li-Apps. Board-Karte: LiLaunch 54abdfce. Lizenz: GPLv3+.

Ein Element nennt nur seine Stufe. Alle Werte (Radius, Sättigung, Tönung hell und dunkel, Ersatzfläche) und die Regel für „keine Unschärfe“ stehen hier, an einer Stelle.

## Aufbau

- `kern/src`: nur Android-SDK und `androidx.annotation`, ohne Compose und ohne App-Teile.
  - `LiMaterial`: Stufen, `aufloesen(context)` → `Aussehen`, dazu `LiMaterial.Hintergrund` für die Vollbild-Unschärfe hinter Ordner und Menü.
  - `LiMaterialRegel`: Unschärfe möglich ja oder nein (`isCrossWindowBlurEnabled`: Energiesparen, Bedienungshilfe, Systemschalter), Beobachter, Messschalter `erzwingeErsatz`.
  - `LiMaterialEffekt`: `renderEffect` (Bewegtes dahinter), `fensterUnschaerfe` (Tastatur), `hinterFensterUnschaerfe` (Dialogfenster).
  - `LiBewegung`: Federn und Maße der Liquid-Glass-Bewegungen (LiLaunch 64408216), `FederWert` und `GelFlex` für View-Apps.
  - `LiLinse`: Glaslinse über einer Auswahlleiste (Tableiste, Moduskapsel) wie UIKit iOS 26.5: Heben, Anschwellen, Dehnen zum Finger, Einrasten mit Schwung, Gel-Flex, Licht.
  - `LiGlasUntergrund`: Hell/Dunkel nach Untergrund mit UIKit-Schwellen, Farbmatrix der Fläche, Ränder, Ruhepille.
  - `LiGlasToenung`: getöntes Glas wie UIKit (Messraster, tetraedrisch interpoliert).
- `compose/src`: `Modifier.liMaterial(stufe, shape, hintergrund)`, `Modifier.liDruecken()` (Anschwellen und Licht unter dem Finger), `Feder.spec()`.

Das vorab unscharfe Hintergrundbild bleibt in LiLaunch (`LiWallpaper`, `BackdropPainter`), weil es den Launcher braucht.

## Einbinden

Als gemeinsamer Quellordner, ohne eigenes Gradle-Modul. LiLaunch nutzt AGP 9 mit eingebautem Kotlin, LiBoard AGP 8 mit dem Kotlin-Plugin, und ein gemeinsames Modul passt nicht zu beidem.

```groovy
android { sourceSets { main { java.srcDirs += ['../LiMaterial/kern/src', '../LiMaterial/compose/src'] } } }
```

LiBoard ohne Compose nimmt nur `kern/src`.

## Werte

Seit 20.10.2026 abends aus Apples Sketch-Vorlage „iOS 18 – Design Templates“ (Richard, geprüft von Michelle, `~/Team/Michelle/werkzeuge/lilaunch/ios18-materialien.md`). Je Erscheinungsbild ein `Rezept`: Sättigung plus Schichten von unten nach oben, hell die untere im Mischmodus „Plus Lighter“ (`BlendMode.PLUS`). Eigene Stufen: `DOCK` (Vorlage: Dock iPhone mit eigenen Werten), `ORDNER` (nicht in der Vorlage belegt, LiLaunch-Werte). Die Ersatzflächen sind ebenfalls nicht belegt und deckend wie iOS bei „Transparenz reduzieren“.

## Fremde Werte und Lizenzen

Werte, Formeln und Messdaten aus Liquidum (MIT, © 2026 Mohammed AL-Samarraie) und liquid-glass-studio (MIT, © 2024 Charles Yin). Wortlaut und Zuordnung in `NOTICE`. Apps, die LiMaterial einbinden, nennen beide in ihren Lizenzangaben.
