"""Posteingang mit Kategorien (card 961b209e) – like Apple Mail, but without AI and without sending anything anywhere:
fixed rules over the header lines every mailing program sets (List-Unsubscribe, List-Id, Precedence, Auto-Submitted),
the sender and words in the subject. Twin of Category.kt – same words, same order."""

import re
from dataclasses import dataclass

PRIMARY, TRANSACTIONS, UPDATES, PROMOTIONS = "PRIMARY", "TRANSACTIONS", "UPDATES", "PROMOTIONS"
ALL = (PRIMARY, TRANSACTIONS, UPDATES, PROMOTIONS)


@dataclass(frozen=True)
class Signs:
    list_unsubscribe: bool = False
    list_id: bool = False
    precedence: str | None = None
    auto_submitted: str | None = None

    @property
    def bulk(self):
        return self.list_unsubscribe or self.list_id or (self.precedence or "").strip().lower() in ("bulk", "list", "junk")

    @property
    def automatic(self):
        return self.auto_submitted is not None and self.auto_submitted.strip().lower() != "no"


_NO_REPLY = re.compile(r"^(no-?reply|do-?not-?reply|donotreply|noreply-.*|notifications?|news(letter)?|info|marketing|mailer|bounce.*|"
                       r"automated|alerts?)$")
_PERCENT = re.compile(r"\d+\s?%")

CODES = ("sicherheitscode", "bestätigungscode", "verifizierungscode", "einmalcode", "anmeldecode", "passwort zurück", "kennwort zurück",
         "verification code", "security code", "one-time", "login code", "password reset", "reset your password", "2fa",
         "code de vérification", "réinitialis")

RECEIPT_WORDS = ("rechnung", "quittung", "kassenbon", "bestellbestätigung", "auftragsbestätigung", "versandbestätigung", "ihre bestellung",
                 "deine bestellung", "sendungsverfolgung", "zahlungseingang", "kontoauszug", "buchungsbestätigung",
                 # A parcel on its way, said so that no friend would (Michelle 07.10., card 961b209e).
                 "ihre sendung", "deine sendung", "sendungsnummer", "ihr paket", "dein paket", "paketankündigung",
                 "your package", "your parcel", "votre colis",
                 "invoice", "receipt", "your order", "order confirmation", "facture", "votre commande")

SHOP_WORDS = ("beleg", "bestellung", "versendet", "verschickt", "unterwegs", "zugestellt", "sendungsverfolgung", "sendung ", "paket", "lieferung",
              "zahlung", "zahlungseingang", "überweisung", "lastschrift", "abbuchung", "gutschrift", "erstattung", "kontoauszug",
              "buchungsbestätigung", "reservierung", "ihre buchung", "deine buchung", "ticket", "boarding", "check-in",
              "invoice", "receipt", "your order", "order confirmation", "order #", "has shipped", "shipped", "delivered", "delivery",
              "tracking", "payment", "refund", "booking", "reservation", "statement",
              "facture", "commande", "livraison", "paiement", "remboursement")

PROMO_WORDS = ("angebot", "rabatt", "gutschein", "sale", "sonderangebot", "nur heute", "nur noch", "spare", "sparen", "gratis",
               "kostenlos", "exklusiv", "aktion", "black friday", "cyber monday", "schnäppchen", "jetzt kaufen", "jetzt sichern",
               "reduziert", "neu eingetroffen", "versandkostenfrei",
               "offer", "discount", "coupon", "deal", "save ", "free shipping", "limited time", "% off", "shop now", "new arrivals",
               "promo", "soldes", "réduction", "offre")


def of(from_address, subject, signs=Signs()):
    s = " " + (subject or "").lower() + " "
    # Codes and password mails are wanted now – they stay with the people, never hidden in Updates.
    if any(w in s for w in CODES):
        return PRIMARY
    # Unmistakable words count from anyone; softer ones only from machines – a friend writing "bin unterwegs" stays Primär.
    if any(w in s for w in RECEIPT_WORDS):
        return TRANSACTIONS
    machine = signs.bulk or signs.automatic or bool(_NO_REPLY.search((from_address or "").split("@")[0].lower()))
    if not machine:
        return PRIMARY
    if any(w in s for w in SHOP_WORDS):
        return TRANSACTIONS
    return PROMOTIONS if any(w in s for w in PROMO_WORDS) or _PERCENT.search(s) else UPDATES
