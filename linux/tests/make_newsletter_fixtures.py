"""Writes shared/newsletter/beispiel-<vorlage>.html (and .txt): every template's example, rendered by the Ubuntu app with a
fixed context. Newsletter.kt must produce exactly the same bytes (NewsletterTest).   python3 linux/tests/make_newsletter_fixtures.py"""

import os
import sys
from pathlib import Path

os.environ["LIMAIL_LANGUAGE"] = "de"   # the shared examples are the German source
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from limail import newsletter as n  # noqa: E402


def context(doc):
    return n.Context(vorname="Erika", absender_name="Erna Beispiel", absender_adresse="erna@beispiel.de", gruppe="Freundeskreis",
                     abmelden=n.unsubscribe_link("erna@beispiel.de", doc.titel), bilder={"bild-1": "cid:bild-1@limail"})


def main():
    for t in n.templates():
        doc = n.Newsletter.new(t["id"])
        doc.id = "beispiel"
        doc.bausteine.append(n.Block("bild", text="Ein Bild & seine <Bildunterschrift>", bild="bild-1", alt="Beispielbild"))
        html, text = n.render(doc, context(doc))
        (n.SHARED / f"beispiel-{t['id']}.html").write_text(html, encoding="utf-8")
        (n.SHARED / f"beispiel-{t['id']}.txt").write_text(text, encoding="utf-8")
    print("geschrieben:", len(n.templates()), "Vorlagen")


if __name__ == "__main__":
    main()
