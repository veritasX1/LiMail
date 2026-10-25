"""Spam und Blockiert wie Mail auf dem Mac (card f9219d89, Apple-Handbuch macOS 27, Einstellungen › Spam).

Eine Regel für alle Stellen (Abgleich, Liste, Lesebereich): was der Nutzer mit „Spam“/„Kein Spam“ gesagt hat, gewinnt;
dann ein $NotJunk von einem anderen Gerät; dann Apples Ausnahmen (bekannte Absender, schon einmal geschrieben); dann
$Junk und – wenn „Mail-Header für Spam vertrauen“ an ist – die Kopfzeilen des Servers. Kein Lernen aus Inhalten, keine
Daten an Dritte. Die Schlüssel teilen Android und Ubuntu.
"""

from .mail.client import KEIN_SPAM_WORT, MEIN_NAME, SPAM_KOPF, SPAM_WORT

# Einstellungen (Schlüssel wie Android) und Apples Vorgaben
FILTER = "spam_filter"                 # „Filter für Spam aktivieren“, an
AKTION = "spam_aktion"                 # „markieren“ (im Eingang belassen, Apples Vorgabe) oder „bewegen“ (ins Postfach Spam)
KOPF_VERTRAUEN = "spam_kopf_vertrauen"  # „Mail-Header für Spam in E-Mails vertrauen“, an
VOR_REGELN = "spam_vor_regeln"         # „Spam vor dem Anwenden meiner Regeln herausfiltern“, an
BLOCKIERT_FILTER = "blockiert_filter"  # „Filter für blockierte E-Mail aktivieren“, an
BLOCKIERT_AKTION = "blockiert_aktion"  # „papierkorb“ (bisheriges Verhalten) oder „markieren“ (im Eingang, mit Banner)

MARKIEREN, BEWEGEN, PAPIERKORB = "markieren", "bewegen", "papierkorb"


def an(store, key, vorgabe=True):
    wert = store.setting(key)
    return vorgabe if wert is None else wert == "1"


def aktion(store):
    return BEWEGEN if store.setting(AKTION) == BEWEGEN else MARKIEREN


def blockiert_aktion(store):
    return MARKIEREN if store.setting(BLOCKIERT_AKTION) == MARKIEREN else PAPIERKORB


def ausnahme(store, address):
    """Apple: kein Spam-Filter für Absender aus den Kontakten oder an die man schon geschrieben hat. LiMail hat keine
    Kontakte-App – bekannt sind VIPs und alle, an die man von hier aus geschrieben hat."""
    key = (address or "").strip().lower()
    return bool(key) and (key in store.vips() or store.geschrieben_an(key))


def ist_spam(store, header):
    """Hält LiMail diese Mail für Spam? (Ohne Rücksicht darauf, wo sie liegt.)"""
    if not an(store, FILTER):
        return False
    gelernt = store.spam_urteil(header.sender_address)
    if gelernt is not None:
        return gelernt
    if header.spam & KEIN_SPAM_WORT:
        return False
    if ausnahme(store, header.sender_address) or header.spam & MEIN_NAME:
        return False
    if header.spam & SPAM_WORT:
        return True
    return bool(header.spam & SPAM_KOPF) and an(store, KOPF_VERTRAUEN)


def ist_blockiert(store, address):
    return an(store, BLOCKIERT_FILTER) and (address or "").strip().lower() in store.blocked()
