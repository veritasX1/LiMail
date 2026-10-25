"""Draws LiMail's own toolbar symbols (no Apple artwork) as filled shapes – GTK recolours symbolic icons by filling every
shape, so strokes are turned into outlines here. Run: python3 tools/icons.py  → linux/limail/icons/hicolor/scalable/actions"""

import math
from pathlib import Path

OUT = Path(__file__).resolve().parents[1] / "linux" / "limail" / "icons" / "hicolor" / "scalable" / "actions"
W = 1.35   # line width


def f(x):
    return f"{x:.2f}".rstrip("0").rstrip(".")


def circle(cx, cy, r):
    return f'<circle cx="{f(cx)}" cy="{f(cy)}" r="{f(r)}"/>'


def seg(x1, y1, x2, y2, w=W):
    dx, dy = x2 - x1, y2 - y1
    length = math.hypot(dx, dy) or 1
    nx, ny = -dy / length * w / 2, dx / length * w / 2
    pts = [(x1 + nx, y1 + ny), (x2 + nx, y2 + ny), (x2 - nx, y2 - ny), (x1 - nx, y1 - ny)]
    return (f'<path d="M{" L".join(f"{f(a)},{f(b)}" for a, b in pts)} Z"/>' + circle(x1, y1, w / 2) + circle(x2, y2, w / 2))


def poly(points, w=W, closed=False):
    pts = list(points) + ([points[0]] if closed else [])
    return "".join(seg(*pts[i], *pts[i + 1], w) for i in range(len(pts) - 1))


def arc_points(cx, cy, r, a0, a1, steps=14):
    return [(cx + r * math.cos(math.radians(a0 + (a1 - a0) * i / steps)), cy + r * math.sin(math.radians(a0 + (a1 - a0) * i / steps)))
            for i in range(steps + 1)]


def rounded(x, y, w, h, r):
    return (f"M{f(x + r)},{f(y)} H{f(x + w - r)} A{f(r)},{f(r)} 0 0 1 {f(x + w)},{f(y + r)} V{f(y + h - r)} "
            f"A{f(r)},{f(r)} 0 0 1 {f(x + w - r)},{f(y + h)} H{f(x + r)} A{f(r)},{f(r)} 0 0 1 {f(x)},{f(y + h - r)} V{f(y + r)} "
            f"A{f(r)},{f(r)} 0 0 1 {f(x + r)},{f(y)} Z")


def ring_rect(x, y, w, h, r, s=W):
    """The outline of a rounded rectangle, as a ring (even-odd)."""
    o, i = s / 2, s / 2
    inner_r = max(r - i, 0.01)
    return (f'<path fill-rule="evenodd" d="{rounded(x - o, y - o, w + s, h + s, r + o)} '
            f'{rounded(x + i, y + i, w - s, h - s, inner_r)}"/>')


def ring(cx, cy, r, s=W):
    a, b = r + s / 2, r - s / 2
    return (f'<path fill-rule="evenodd" d="M{f(cx - a)},{f(cy)} A{f(a)},{f(a)} 0 1 0 {f(cx + a)},{f(cy)} A{f(a)},{f(a)} 0 1 0 {f(cx - a)},{f(cy)} Z '
            f'M{f(cx - b)},{f(cy)} A{f(b)},{f(b)} 0 1 0 {f(cx + b)},{f(cy)} A{f(b)},{f(b)} 0 1 0 {f(cx - b)},{f(cy)} Z"/>')


def solid(points):
    return f'<path d="M{" L".join(f"{f(a)},{f(b)}" for a, b in points)} Z"/>'


def reply_curve(x_start, x_turn, mirror=False):
    """The tail of a reply arrow: straight, then a quarter circle down."""
    if not mirror:
        return poly([(x_start, 7.8), (x_turn, 7.8)] + arc_points(x_turn, 11.8, 4, -90, 0) + [(x_turn + 4, 12.8)])
    return poly([(x_start, 7.8), (x_turn, 7.8)] + arc_points(x_turn, 11.8, 4, -90, -180) + [(x_turn - 4, 12.8)])


def g(*points):
    """Points from the phone's 24-unit glyphs (Glyphs.kt), so both platforms draw the same picture."""
    return [(x * 2 / 3, y * 2 / 3) for x, y in points]


ICONS = {
    # Like Android's Glyph.Inbox/Inboxes/Drafts (Michelle 07.10., card 269e71be): a tray, two trays, a page.
    "inbox": poly(g((3.5, 13), (6, 5), (18, 5), (20.5, 13), (20.5, 19), (3.5, 19)), closed=True)
             + poly(g((3.5, 13), (8.5, 13), (9.5, 15.5), (14.5, 15.5), (15.5, 13), (20.5, 13))),
    "inboxes": poly(g((5.5, 8), (7, 3.5), (17, 3.5), (18.5, 8)))
               + poly(g((3.5, 14), (6, 8), (18, 8), (20.5, 14), (20.5, 20), (3.5, 20)), closed=True)
               + poly(g((3.5, 14), (8.5, 14), (9.5, 16.5), (14.5, 16.5), (15.5, 14), (20.5, 14))),
    # Apple's share (card 48c46926): an open box, an arrow out of it – like Glyph.Share on the phone.
    # „Benachrichtige mich“ (card 8224053e): the bell of „mute“ without the stroke.
    "bell": poly(arc_points(8, 7, 4, 180, 360) + [(12, 11.4), (13.3, 12.7), (2.7, 12.7), (4, 11.4), (4, 7)]) + seg(6.6, 14.4, 9.4, 14.4),
    "share": poly(g((8.5, 9.5), (6, 9.5), (6, 21), (18, 21), (18, 9.5), (15.5, 9.5))) + poly(g((12, 14), (12, 2.5)))
             + poly(g((8, 6.5), (12, 2.5), (16, 6.5))),
    "drafts": poly(g((14, 3), (6, 3), (6, 21), (18.5, 21), (18.5, 7.5)), closed=True) + poly(g((14, 3), (14, 7.5), (18.5, 7.5)))
              + poly(g((9, 12), (15.5, 12))) + poly(g((9, 15.5), (15.5, 15.5))),
    "archive": ring_rect(1.5, 2.5, 13, 3, 0.8) + poly([(2.6, 5.6), (2.6, 13.5), (13.4, 13.5), (13.4, 5.6)]) + seg(6.2, 8.4, 9.8, 8.4),
    "filter": ring(8, 8, 6.6) + seg(4.7, 6, 11.3, 6) + seg(5.9, 8.2, 10.1, 8.2) + seg(7.1, 10.4, 8.9, 10.4),
    "flag": seg(3.5, 2, 3.5, 14.5) + solid([(3.5, 1.9), (12.6, 1.9), (10.4, 5.3), (12.6, 8.7), (3.5, 8.7)]),
    "move": poly([(1.5, 3), (6.6, 3), (8, 4.8), (14.5, 4.8), (14.5, 13), (1.5, 13)], closed=True) + seg(6, 9, 10.2, 9)
            + poly([(8.6, 7.3), (10.3, 9), (8.6, 10.7)]),
    "compose": poly([(13, 8.6), (13, 14), (2, 14), (2, 3), (7.4, 3)]) + poly([(12.2, 1.8), (14.2, 3.8), (8.3, 9.7), (5.6, 10.4), (6.3, 7.7)],
                                                                         closed=True),
    "reply": poly([(6.5, 3.5), (2, 7.8), (6.5, 12)]) + reply_curve(2.3, 10),
    "reply-all": poly([(7.5, 3.5), (3, 7.8), (7.5, 12)]) + poly([(4.3, 3.5), (0.9, 7.8), (4.3, 12)]) + reply_curve(3.3, 10.5),
    "forward": poly([(9.5, 3.5), (14, 7.8), (9.5, 12)]) + reply_curve(13.7, 6, mirror=True),
    # Werbung (Olaf 07.10., card 269e71be): an open envelope, the letter showing a „prohibited“ sign – same on Android.
    "junk": poly([(3.6, 7.4), (3.6, 1.6), (12.4, 1.6), (12.4, 7.4)]) + poly([(1.5, 6.6), (1.5, 14.4), (14.5, 14.4), (14.5, 6.6)])
            + poly([(1.6, 7.2), (8, 11.2), (14.4, 7.2)]) + ring(8, 4.9, 2.35, s=1.15) + seg(6.45, 6.45, 9.55, 3.35, w=1.15),
    "trash": seg(2.5, 4, 13.5, 4) + poly([(6, 4), (6, 2.4), (10, 2.4), (10, 4)]) + poly([(3.7, 4), (4.4, 14.2), (11.6, 14.2), (12.3, 4)]),
    "send": poly([(14.5, 1.5), (10, 14.5), (7, 9), (1.5, 6)], closed=True) + seg(14.5, 1.5, 7, 9),
    "sidebar": ring_rect(1.5, 2.5, 13, 11, 1.6) + seg(5.8, 2.5, 5.8, 13.5),
    "mute": poly(arc_points(8, 7, 4, 180, 360) + [(12, 11.4), (13.3, 12.7), (2.7, 12.7), (4, 11.4), (4, 7)]) + seg(6.6, 14.4, 9.4, 14.4)
            + seg(2, 2, 14, 14),
    "remind": ring(8, 8.8, 5.5) + poly([(8, 6), (8, 9), (10, 10.4)]) + seg(2, 3.3, 4, 1.6) + seg(14, 3.3, 12, 1.6),
    "print": poly([(4, 6), (4, 1.8), (12, 1.8), (12, 6)]) + ring_rect(1.5, 6, 13, 6, 1) + ring_rect(4.5, 10, 7, 4.2, 0.5),
    "attach": poly([(13.4, 7.6), (8.2, 12.8)] + arc_points(5.95, 10.55, 3.18, 45, 225) + [(9.15, 3.1)]
                   + arc_points(10.6, 4.55, 2.05, 225, 405) + [(6.6, 11.6)] + arc_points(5.95, 10.95, 0.92, 45, 225) + [(10.4, 4.7)]),
    "lock": ring_rect(3, 7, 10, 7.5, 1.4) + poly(arc_points(8, 6.2, 3, 180, 360) + [(11, 7)]) + seg(5, 6.2, 5, 7)
            + solid([(7.3, 9.6), (8.7, 9.6), (8.7, 12), (7.3, 12)]),
    "seal": ring(8, 7, 5.2) + poly([(5.6, 7.1), (7.3, 8.8), (10.5, 5.5)]) + poly([(5.4, 11.4), (4.5, 15), (8, 13.6), (11.5, 15), (10.6, 11.4)]),
    # Blockiert (card f9219d89): Apples „Verboten“-Zeichen, neben dem Absender in der Liste.
    "blocked": ring(8, 8, 5.8) + seg(3.9, 12.1, 12.1, 3.9),
    "format": poly([(1.5, 13.2), (5.3, 2.8), (9.1, 13.2)]) + seg(2.9, 9.6, 7.7, 9.6) + ring(12, 11, 2.2) + seg(14.3, 8.4, 14.3, 13.2),
}


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, body in ICONS.items():
        (OUT / f"limail-{name}-symbolic.svg").write_text(
            f'<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 16 16"><g fill="#2e3436">{body}</g></svg>\n')
    print(f"{len(ICONS)} Symbole → {OUT}")


if __name__ == "__main__":
    main()
