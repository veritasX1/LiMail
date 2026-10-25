"""Anhang-Vorschau (card 48c46926) on Ubuntu: picture, PDF, text and a file without preview, each in the dialog – own test
files only. Pictures with --shots DIR."""

import os
import sys
import tempfile
from pathlib import Path

SCRATCH = tempfile.mkdtemp(prefix="limail-look-")
os.environ["XDG_DATA_HOME"] = os.environ["XDG_CONFIG_HOME"] = os.environ["XDG_CACHE_HOME"] = SCRATCH
os.environ.setdefault("LIMAIL_LANGUAGE", "de")
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import test_gui  # noqa: E402  (settle, wait_for, shot, walk)
from test_gui import Adw, GLib, Gtk, settle, walk  # noqa: E402

from limail import app as app_module  # noqa: E402
from limail.quicklook import QuickLook, kind_of  # noqa: E402

SHOTS = Path(sys.argv[sys.argv.index("--shots") + 1]) if "--shots" in sys.argv else None
test_gui.SHOTS = SHOTS


def files(folder):
    import zipfile
    from gi.repository import Gdk
    picture = folder / "Testbild.png"
    surface = Gdk.MemoryTexture.new(4, 4, Gdk.MemoryFormat.R8G8B8A8, GLib.Bytes.new(bytes([0, 122, 255, 255]) * 16), 16)
    surface.save_to_png(str(picture))
    text = folder / "Einkaufsliste.txt"
    text.write_text("Einkaufsliste (erfunden)\n- Brot\n- Äpfel\n- Käse\n", encoding="utf-8")
    pdf = folder / "plan.pdf"
    pdf.write_bytes(b"%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj 2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj "
                    b"3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 120]/Contents 4 0 R/Resources<<>>>>endobj "
                    b"4 0 obj<</Length 44>>stream\n0 0.48 1 rg 20 20 160 80 re f\nendstream endobj\n"
                    b"trailer<</Root 1 0 R>>\n%%EOF\n")
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
    import testmaterial
    docx = folder / "Einladung.docx"
    docx.write_bytes(testmaterial.docx())
    other = folder / "fotos.zip"
    with zipfile.ZipFile(other, "w") as z:
        z.writestr("liesmich.txt", "Erfundenes Testarchiv.")
    return picture, text, pdf, docx, other


class Look(app_module.Application):
    def do_command_line(self, command_line):
        result = app_module.Application.do_command_line(self, command_line)
        GLib.idle_add(self.checks_once, priority=GLib.PRIORITY_LOW)
        return result

    def checks_once(self):
        if getattr(self, "_ran", False):
            return False
        self._ran = True
        code = 0
        try:
            self.run_checks()
            print("ok – Anhang-Vorschau (Ubuntu)")
        except Exception:
            import traceback
            traceback.print_exc()
            code = 1
        sys.stdout.flush()
        os._exit(code)

    def run_checks(self):
        w = self.window
        w.set_default_size(1320, 840)
        settle(1.0)
        picture, text, pdf, docx, other = files(Path(tempfile.mkdtemp(dir=SCRATCH)))
        assert kind_of(picture, "image/png") == "image" and kind_of(pdf, None) == "pdf" and kind_of(text, "text/plain") == "text"
        assert kind_of(docx, "application/vnd.openxmlformats-officedocument.wordprocessingml.document") == "docx"
        assert kind_of(other, "application/zip") == "other"
        for number, (path, mime, expect) in enumerate(((picture, "image/png", Gtk.Picture), (pdf, "application/pdf", None),
                                                         (text, "text/plain", Gtk.TextView), (docx, "application/octet-stream", None),
                                                         (other, "application/zip", None))):
            look = QuickLook(w, path, path.name, mime)
            look.present(w)
            settle(2.5)
            kinds = {type(x) for x in walk(look)}
            if expect is not None:
                assert expect in kinds, (path.name, kinds)
            labels = [x.get_label() for x in walk(look) if isinstance(x, Gtk.Label)]
            if path is other:
                assert any("keine Vorschau" in (t or "") for t in labels) or any(
                    "keine Vorschau" in (x.get_description() or "") for x in walk(look) if isinstance(x, Adw.StatusPage)), labels
            test_gui.shot(w, f"5{number}-vorschau-{path.suffix[1:]}.png")
            look.force_close()
            settle(0.3)


if __name__ == "__main__":
    store, backend, vault = app_module.demo()
    Look(store, backend, vault, application_id="io.github.veritasx1.LiMail.Look").run(sys.argv[:1])
