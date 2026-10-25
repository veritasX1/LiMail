#!/usr/bin/env python3
# Copyright 2026, LiSoftware – GPLv3+
"""„E-Mail gesendet“ (Karte 59d926f2, Olaf: „eine Art Woosh“): ein kurzes, weiches Wusch, selbst erzeugt und frei.

Rauschen durch zwei Bandpässe hintereinander und einen Tiefpass, die Mitte fällt schnell von hell nach dunkel; kurzer
Anstieg, weiches Ausklingen, keine Melodie. Michelle 24.10. (0.1u): mit einem Bandpass 3,2 kHz → 380 Hz klang es zu hoch,
eher zischend – jetzt weicher und dunkler. Nur Python-Standardbibliothek, fester Startwert – jeder Lauf gibt dieselbe Datei.

    python3 shared/klang/gesendet.py shared/klang/gesendet.wav
"""

import math
import random
import struct
import sys
import wave

RATE = 44100
DAUER = 0.5          # s
ANSTIEG = 0.06       # s bis zur vollen Lautstärke
HOCH, TIEF = 1800.0, 250.0   # Mitte der Bandpässe (Hz), fällt exponentiell
GUETE = 1.4
TIEFPASS = 2500.0   # Hz, nimmt das Zischen oben weg
SPITZE = 0.45        # ≈ −7 dBFS, leiser als ein Systemklang


def erzeugen() -> list[float]:
    zufall = random.Random(59)
    n = int(RATE * DAUER)
    stufen = [[0.0, 0.0], [0.0, 0.0]]   # je Bandpass: tief, band
    glatt = 0.0
    a = 1.0 - math.exp(-2.0 * math.pi * TIEFPASS / RATE)
    roh = []
    for i in range(n):
        t = i / RATE
        anteil = t / DAUER
        mitte = HOCH * (TIEF / HOCH) ** (anteil ** 0.7)
        # Zustandsvariablen-Filter (Chamberlin), Bandpass-Ausgang, zweimal hintereinander
        f = 2.0 * math.sin(math.pi * mitte / RATE)
        x = zufall.uniform(-1.0, 1.0)
        for stufe in stufen:
            stufe[0] += f * stufe[1]
            hoch = x - stufe[0] - stufe[1] / GUETE
            stufe[1] += f * hoch
            x = stufe[1]
        glatt += a * (x - glatt)
        band = glatt
        huelle = min(1.0, t / ANSTIEG) ** 2 * math.exp(-4.2 * max(0.0, t - ANSTIEG) / (DAUER - ANSTIEG))
        # sanft ausblenden, damit das Ende nicht klickt
        ende = min(1.0, (DAUER - t) / 0.03)
        roh.append(band * huelle * ende)
    spitze = max(abs(x) for x in roh) or 1.0
    return [x / spitze * SPITZE for x in roh]


def main() -> None:
    ziel = sys.argv[1] if len(sys.argv) > 1 else "gesendet.wav"
    with wave.open(ziel, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(b"".join(struct.pack("<h", int(x * 32767)) for x in erzeugen()))


if __name__ == "__main__":
    main()
