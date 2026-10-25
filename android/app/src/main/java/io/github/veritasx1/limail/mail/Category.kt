package io.github.veritasx1.limail.mail

/**
 * Posteingang mit Kategorien (card 961b209e) – like Apple Mail, but without AI and without sending anything anywhere:
 * fixed rules over the header lines every mailing program sets (List-Unsubscribe, List-Id, Precedence, Auto-Submitted),
 * the sender and words in the subject. The user can move a sender to another category; VIPs are always Primär.
 */
enum class Category {
    PRIMARY, TRANSACTIONS, UPDATES, PROMOTIONS;

    companion object {
        /** What the header lines say about a mail – fetched with the envelope, no body needed. */
        data class Signs(
            val listUnsubscribe: Boolean = false,
            val listId: Boolean = false,
            val precedence: String? = null,
            val autoSubmitted: String? = null,
        ) {
            val bulk get() = listUnsubscribe || listId || precedence?.trim()?.lowercase() in setOf("bulk", "list", "junk")
            val automatic get() = autoSubmitted != null && autoSubmitted.trim().lowercase() != "no"
        }

        fun of(fromAddress: String, subject: String, signs: Signs): Category {
            val s = " " + subject.lowercase() + " "
            // Codes and password mails are wanted now – they stay with the people, never hidden in Updates.
            if (CODES.any { it in s }) return PRIMARY
            // Unmistakable words count from anyone; softer ones ("Paket", "Ticket", "unterwegs") only from machines –
            // a friend writing "bin unterwegs" stays Primär.
            if (RECEIPT_WORDS.any { it in s }) return Category.TRANSACTIONS
            val machine = signs.bulk || signs.automatic || NO_REPLY.containsMatchIn(fromAddress.substringBefore('@').lowercase())
            if (!machine) return PRIMARY
            if (SHOP_WORDS.any { it in s }) return Category.TRANSACTIONS
            return if (PROMO_WORDS.any { it in s } || PERCENT.containsMatchIn(s)) Category.PROMOTIONS else Category.UPDATES
        }

        private val NO_REPLY = Regex("^(no-?reply|do-?not-?reply|donotreply|noreply-.*|notifications?|news(letter)?|info|marketing|mailer|bounce.*|automated|alerts?)$")
        private val PERCENT = Regex("\\d+\\s?%")

        private val CODES = listOf(
            "sicherheitscode", "bestätigungscode", "verifizierungscode", "einmalcode", "anmeldecode", "passwort zurück", "kennwort zurück",
            "verification code", "security code", "one-time", "login code", "password reset", "reset your password", "2fa",
            "code de vérification", "réinitialis",
        )

        private val RECEIPT_WORDS = listOf(
            "rechnung", "quittung", "kassenbon", "bestellbestätigung", "auftragsbestätigung", "versandbestätigung", "ihre bestellung",
            "deine bestellung", "sendungsverfolgung", "zahlungseingang", "kontoauszug", "buchungsbestätigung",
            // A parcel on its way, said so that no friend would (Michelle 07.10., card 961b209e).
            "ihre sendung", "deine sendung", "sendungsnummer", "ihr paket", "dein paket", "paketankündigung",
            "your package", "your parcel", "votre colis",
            "invoice", "receipt", "your order", "order confirmation", "facture", "votre commande",
        )

        private val SHOP_WORDS = listOf(
            "beleg", "bestellung", "versendet", "verschickt", "unterwegs", "zugestellt", "sendungsverfolgung", "sendung ", "paket", "lieferung",
            "zahlung", "zahlungseingang", "überweisung", "lastschrift", "abbuchung", "gutschrift", "erstattung", "kontoauszug",
            "buchungsbestätigung", "reservierung", "ihre buchung", "deine buchung", "ticket", "boarding", "check-in",
            "invoice", "receipt", "your order", "order confirmation", "order #", "has shipped", "shipped", "delivered", "delivery",
            "tracking", "payment", "refund", "booking", "reservation", "statement",
            "facture", "commande", "livraison", "paiement", "remboursement",
        )

        private val PROMO_WORDS = listOf(
            "angebot", "rabatt", "gutschein", "sale", "sonderangebot", "nur heute", "nur noch", "spare", "sparen", "gratis",
            "kostenlos", "exklusiv", "aktion", "black friday", "cyber monday", "schnäppchen", "jetzt kaufen", "jetzt sichern",
            "reduziert", "neu eingetroffen", "versandkostenfrei",
            "offer", "discount", "coupon", "deal", "save ", "free shipping", "limited time", "% off", "shop now", "new arrivals",
            "promo", "soldes", "réduction", "offre",
        )
    }
}
