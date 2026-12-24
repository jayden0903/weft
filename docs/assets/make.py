#!/usr/bin/env python3
"""Draws the logo and the charts of the README, each for the light and the dark theme of GitHub: python3 docs/assets/make.py

No fonts and no libraries are needed. The wordmark is drawn with strokes, so it looks the same everywhere.
"""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = "system-ui, -apple-system, 'Segoe UI', 'Noto Sans', Helvetica, Arial, sans-serif"
THEMES = {
    'light': dict(ink='#1f2328', soft='#59636e', thread='#e5481f', other='#c4cbd3', line='#d1d9e0'),
    'dark': dict(ink='#f0f6fc', soft='#9198a1', thread='#ff6b3d', other='#59636e', line='#3d444d'),
}


def save(name, theme, text):
    with open(os.path.join(HERE, '%s-%s.svg' % (name, theme)), 'w') as f:
        f.write(text)


def mark(c, uid):
    """A W, and the weft: one thread that goes over and under its four strokes. 120 by 120."""
    x, top, low, y = (12, 36, 60, 84, 108), 22, 98, 60  # the corners of the W, its height, the height of the thread
    w = 'M' + ' '.join('%d %d' % (a, low if i % 2 else top) for i, a in enumerate(x))
    over, under = '', ''
    for i in range(4):  # where the thread crosses the stroke, a gap in the one that lies below
        a, b = x[i], x[i + 1]
        if i % 2 == 0:
            over += '<path d="M%d %dh20" stroke-width="22"/>' % ((a + b) // 2 - 10, y)
        else:
            lean = -5
            under += '<path d="M%d %dL%d %d" stroke-width="22"/>' % ((a + b) // 2 - lean, y - 15, (a + b) // 2 + lean, y + 15)
    mask = '<mask id="%s" maskUnits="userSpaceOnUse" x="0" y="0" width="120" height="120"><rect width="120" height="120" fill="#fff"/><g stroke="#000">%s</g></mask>'
    return ('<defs>' + mask % (uid + 'w', over) + mask % (uid + 't', under) + '</defs>\n'
            '<path d="%s" fill="none" stroke="%s" stroke-width="13" stroke-linejoin="round" stroke-linecap="round" mask="url(#%sw)"/>\n'
            '<path d="M7 %dH113" stroke="%s" stroke-width="12" stroke-linecap="round" mask="url(#%st)"/>\n') % (w, c['ink'], uid, y, c['thread'], uid)


def logo(theme, c):
    word = ('<g fill="none" stroke="%s" stroke-width="12" stroke-linejoin="round" stroke-linecap="round">'
            '<path d="M0 0 13 44 27 6 41 44 54 0"/>'                                  # w
            '<path d="M78 23H121A21.5 22.5 0 1 0 114.500 38.500"/>'                      # e
            '<path d="M168 -21C155 -25 146 -19 146 -6V44M134 1H164"/>'                  # f
            '<path d="M191 -16V29C191 41 198 46 210 43M179 1H209"/></g>') % c['ink']   # t
    save('logo', theme, '<svg xmlns="http://www.w3.org/2000/svg" width="400" height="120" viewBox="0 0 400 120" role="img" aria-label="Weft">\n'
         + mark(c, 'l') + '<g transform="translate(158 46)">%s</g>\n</svg>\n' % word)


def bars(name, title, note, unit, rows, top):
    """Two bars per row, Paper above Weft. rows: (label, second line, Paper, Weft)"""
    width, left, right, band, head = 860, 218, 110, 84, 92
    height = head + band * len(rows) + 14
    scale = (width - left - right) / top
    for theme, c in THEMES.items():
        o = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d" role="img" aria-label="%s" font-family="%s">'
             % (width, height, width, height, title, FONT)]
        o.append('<text x="0" y="24" font-size="20" font-weight="600" fill="%s">%s</text>' % (c['ink'], title))
        o.append('<text x="0" y="50" font-size="14" fill="%s">%s</text>' % (c['soft'], note))
        for x, color, text in ((width - 168, c['other'], 'Paper'), (width - 82, c['thread'], 'Weft')):
            o.append('<rect x="%d" y="12" width="12" height="12" rx="3" fill="%s"/><text x="%d" y="23" font-size="14" fill="%s">%s</text>' % (x, color, x + 19, c['ink'], text))
        for i, (label, second, paper, weft) in enumerate(rows):
            y = head + band * i
            o.append('<text x="0" y="%d" font-size="16" font-weight="600" fill="%s">%s</text>' % (y + 20, c['ink'], label))
            o.append('<text x="0" y="%d" font-size="14" fill="%s">%s</text>' % (y + 42, c['soft'], second))
            for k, (value, color, weight) in enumerate(((paper, c['other'], 400), (weft, c['thread'], 600))):
                w, t = value[0] * scale, y + k * 26
                o.append('<path d="M%d %dh%.1fa4 4 0 0 1 4 4v16a4 4 0 0 1 -4 4h-%.1fz" fill="%s"/>' % (left, t, w - 4, w - 4, color))
                o.append('<text x="%.1f" y="%d" font-size="15" font-weight="%d" fill="%s">%s%s</text>' % (left + w + 10, t + 17, weight, c['ink'], value[1], unit))
        o.append('<path d="M%d.5 %dV%d" stroke="%s"/>' % (left - 1, head - 8, height - 20, c['line']))
        save(name, theme, '\n'.join(o) + '\n</svg>\n')


for theme, c in THEMES.items():
    logo(theme, c)
bars('tick', 'Average tick time, shorter is better', 'EPYC server with 4 vCPUs, one server thread, no plugins, measured with bots', ' ms', [
    ('20 players, spread out', '2.3x faster', (35.0, '35.0'), (14.9, '14.9')),
    ('100 players in a town', '2.3x faster', (25.2, '25.2'), (10.8, '10.8')),
    ('About 100 in a lobby', '2.1x faster', (8.9, '8.9'), (4.2, '4.2')),
], 36)
