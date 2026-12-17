"""Rechtschreibprüfung im Verfassen-Fenster wie Mail auf dem Mac (card f9219d89, Einstellungen › Verfassen: „Rechtschreibung
prüfen: Beim Eingeben / Vor dem Senden / Nie“). Über Enchant – die Rechtschreibbibliothek von GNOME mit den Hunspell-
Wörterbüchern des Systems –, direkt per ctypes; nichts verlässt den Computer. Fehlt Enchant oder das Wörterbuch, prüft LiMail
einfach nicht.
"""

import ctypes
import ctypes.util
import re

from . import i18n

MODES = ("eingeben", "senden", "nie")   # Schlüssel „rechtschreibung“, ab Werk „eingeben“ wie am Mac
_WORD = re.compile(r"[^\W\d_]+(?:['’-][^\W\d_]+)*")
_SKIP = re.compile(r"\S*(?:@|://|www\.)\S*")   # Adressen und Links nicht prüfen
_LANGUAGES = {"de": ("de_DE", "de_AT", "de_CH", "de"), "en": ("en_US", "en_GB", "en"), "fr": ("fr_FR", "fr")}


class Checker:
    """One Enchant dictionary; check() and suggest() – or nothing at all where Enchant is missing."""

    def __init__(self, language=None):
        self._lib = self._broker = self._dict = None
        try:
            name = ctypes.util.find_library("enchant-2") or "libenchant-2.so.2"
            lib = ctypes.CDLL(name)
        except OSError:
            return
        lib.enchant_broker_init.restype = ctypes.c_void_p
        lib.enchant_broker_request_dict.restype = ctypes.c_void_p
        lib.enchant_broker_request_dict.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
        lib.enchant_broker_dict_exists.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
        lib.enchant_dict_check.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_ssize_t]
        lib.enchant_dict_suggest.restype = ctypes.POINTER(ctypes.c_char_p)
        lib.enchant_dict_suggest.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_ssize_t, ctypes.POINTER(ctypes.c_size_t)]
        lib.enchant_dict_free_string_list.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_char_p)]
        lib.enchant_dict_add.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_ssize_t]
        broker = lib.enchant_broker_init()
        lang = (language or i18n.language() or "de").split("_")[0]
        for tag in _LANGUAGES.get(lang, (lang,)):
            if lib.enchant_broker_dict_exists(broker, tag.encode()):
                self._lib, self._broker = lib, broker
                self._dict = lib.enchant_broker_request_dict(broker, tag.encode())
                break

    @property
    def available(self):
        return bool(self._dict)

    def check(self, word):
        if not self._dict:
            return True
        data = word.encode("utf-8")
        return self._lib.enchant_dict_check(self._dict, data, len(data)) == 0

    def suggest(self, word, most=5):
        if not self._dict:
            return []
        data, n = word.encode("utf-8"), ctypes.c_size_t(0)
        found = self._lib.enchant_dict_suggest(self._dict, data, len(data), ctypes.byref(n))
        if not found:
            return []
        out = [found[i].decode("utf-8", "replace") for i in range(min(n.value, most))]
        self._lib.enchant_dict_free_string_list(self._dict, found)
        return out

    def learn(self, word):
        """„Lernen“: into the user's own Enchant word list (~/.config/enchant), for every program that uses it."""
        if self._dict:
            data = word.encode("utf-8")
            self._lib.enchant_dict_add(self._dict, data, len(data))


def mistakes(checker, text):
    """(start, end) in characters of every word the dictionary does not know – addresses and links left out."""
    skip = [m.span() for m in _SKIP.finditer(text)]
    out = []
    for m in _WORD.finditer(text):
        if any(a <= m.start() < b for a, b in skip):
            continue
        word = m.group()
        if len(word) < 2 or word.isupper():
            continue   # Abkürzungen wie „GmbH“ in Großbuchstaben, einzelne Buchstaben
        if not checker.check(word):
            out.append(m.span())
    return out
