#!/usr/bin/env python3
"""Draws the logo and the charts of the README, each for the light and the dark theme of GitHub: python3 docs/assets/make.py

No fonts and no libraries are needed. The wordmark is drawn with strokes, so it looks the same everywhere.
"""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = "system-ui, -apple-system, 'Segoe UI', 'Noto Sans', Helvetica, Arial, sans-serif"
THEMES = {
    'light': dict(ink='#1f2328', soft='#59636e', thread='#e5481f', top='#ff7a3d', other='#c4cbd3', line='#d1d9e0'),
    'dark': dict(ink='#f0f6fc', soft='#9198a1', thread='#ff6b3d', top='#ff8f59', other='#59636e', line='#3d444d'),
}


def save(name, theme, text):
    with open(os.path.join(HERE, '%s-%s.svg' % (name, theme)), 'w') as f:
        f.write(text)


def mark(c, x, y, size=100.0, threads=3, gap=0.075):
    """A block whose three faces are made of threads. x, y: the corner where they meet. size: twice the length of an edge."""
    e = size / 2
    a, b, down = (e * 0.866, -e / 2), (-e * 0.866, -e / 2), (0, e)  # the three edges that leave that corner
    round_ = 0.024 * size
    o = ['<g stroke-linejoin="round" stroke-width="%.2f">' % round_]
    for across, along, color in ((a, b, c['top']), (down, a, c['thread']), (b, down, c['ink'])):
        for i in range(threads):
            s0 = i / threads + gap * (0.55 if i else 0.75)
            s1 = (i + 1) / threads - gap * (0.55 if i < threads - 1 else 0.1)
            corners = ((s0, 0.055), (s1, 0.055), (s1, 0.985), (s0, 0.985))
            o.append('<path d="M%sz" fill="%s" stroke="%s"/>' % (
                ' '.join('%.2f %.2f' % (x + across[0] * s + along[0] * l, y + across[1] * s + along[1] * l) for s, l in corners), color, color))
    return ''.join(o) + '</g>'


def word(c):
    """weft: one bar runs through the f and the t."""
    return ('<g fill="{0}"><path d="M-1.100 0H10.800L18.920 31 26.820 0H38.180L46.080 31 54.200 0H66.100L53.500 48H38.530L32.500 24.300 26.470 48H11.500z"/>'
            '<path fill-rule="evenodd" d="M126.450 30.250A28 28 0 1 0 118.250 44.880L110.370 36.510A16.500 16.500 0 0 1 83.580 30.250zM83.580 18.750A16.500 16.500 0 0 1 114.520 18.750z"/></g>'
            '<path d="M165 -18.300H160.500A14 14 0 0 0 146.500 -4.300V48M185.500 -14V28.300A14 14 0 0 0 199.500 42.300H206M134 5.750H206" fill="none" stroke="{0}" stroke-width="11.500"/>').format(c['ink'])


def logo(theme, c):
    save('logo', theme, '<svg xmlns="http://www.w3.org/2000/svg" width="330" height="112" viewBox="0 0 330 112" role="img" aria-label="Weft">\n'
         + mark(c, 46.5, 56) + '\n<g transform="translate(122 36)">' + word(c) + '</g>\n</svg>\n')


def icon(c):
    """For places that show one picture on any background. The small one has fewer threads, so that 16 pixels are enough."""
    for name, size, threads, gap in (('icon', 390, 3, 0.075), ('icon-small', 440, 2, 0.13)):
        with open(os.path.join(HERE, name + '.svg'), 'w') as f:
            f.write('<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512" role="img" aria-label="Weft">\n'
                    '<rect width="512" height="512" rx="112" fill="#0d1117"/>\n' + mark(c, 256, 256, size, threads, gap) + '\n</svg>\n')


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
icon(THEMES['dark'])
bars('tick', 'Average tick time, shorter is better', 'EPYC server with 4 vCPUs, one server thread, no plugins, measured with bots', ' ms', [
    ('20 players, spread out', '2.3x faster', (35.0, '35.0'), (14.9, '14.9')),
    ('100 players in a town', '2.3x faster', (25.2, '25.2'), (10.8, '10.8')),
    ('About 100 in a lobby', '2.1x faster', (8.9, '8.9'), (4.2, '4.2')),
], 36)
