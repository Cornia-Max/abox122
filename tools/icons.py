"""Convert Lucide SVG icons (ISC licence) into Android vector drawables. Usage: icons.py <lucide icons dir> <res/drawable dir>"""
import sys, re, xml.etree.ElementTree as ET, os
src, dst = sys.argv[1:3]
NAMES = {'mic':'mic','mic-off':'mic_off','audio-lines':'voices','plus':'plus','upload':'upload','file-audio':'file_audio','phone':'phone','settings-2':'tune','play':'play','square':'stop','pause':'pause','share-2':'share','trash-2':'trash','pencil':'edit','check':'check','x':'close','chevron-right':'chevron_right','arrow-left':'back','headphones':'headphones','gauge':'gauge','blend':'blend','sparkles':'sparkles','shield-check':'shield','download':'download','globe':'globe','rotate-cw':'refresh','volume-2':'volume','circle-alert':'alert','messages-square':'chat','video':'video','save':'save','ear':'ear','info':'info','wand-sparkles':'convert','radio':'live'}
f = lambda v: ('%.3f' % float(v)).rstrip('0').rstrip('.')
def path(e):
    t = e.tag.split('}')[1]; g = lambda k, d=0: float(e.get(k, d))
    if t == 'path': return e.get('d')
    if t == 'line': return f"M{f(g('x1'))},{f(g('y1'))}L{f(g('x2'))},{f(g('y2'))}"
    if t in ('circle', 'ellipse'):
        rx, ry = (g('r'), g('r')) if t == 'circle' else (g('rx'), g('ry')); x, y = g('cx'), g('cy')
        return f"M{f(x-rx)},{f(y)}a{f(rx)},{f(ry)} 0 1,0 {f(2*rx)},0a{f(rx)},{f(ry)} 0 1,0 {f(-2*rx)},0"
    if t == 'rect':
        x, y, w, h = g('x'), g('y'), g('width'), g('height'); r = g('rx', e.get('ry', 0))
        return f"M{f(x+r)},{f(y)}h{f(w-2*r)}a{f(r)},{f(r)} 0 0,1 {f(r)},{f(r)}v{f(h-2*r)}a{f(r)},{f(r)} 0 0,1 {f(-r)},{f(r)}h{f(2*r-w)}a{f(r)},{f(r)} 0 0,1 {f(-r)},{f(-r)}v{f(2*r-h)}a{f(r)},{f(r)} 0 0,1 {f(r)},{f(-r)}z"
    if t in ('polyline', 'polygon'):
        p = re.findall(r'-?[\d.]+', e.get('points')); return 'M' + 'L'.join(f'{a},{b}' for a, b in zip(p[::2], p[1::2])) + ('z' if t == 'polygon' else '')
for s, d in NAMES.items():
    root = ET.parse(os.path.join(src, s + '.svg')).getroot()
    ps = '\n'.join(f'    <path android:pathData="{path(e)}" android:strokeWidth="1.9" android:strokeColor="#FF000000" android:strokeLineCap="round" android:strokeLineJoin="round"/>' for e in root)
    open(os.path.join(dst, f'ic_{d}.xml'), 'w').write(f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n{ps}\n</vector>\n')
print(len(NAMES), 'icons')
