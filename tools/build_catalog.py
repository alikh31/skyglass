import json, sys, math, os
src, out = sys.argv[1], sys.argv[2]
stars = json.load(open(os.path.join(src, 'stars.6.json')))['features']
names = json.load(open(os.path.join(src, 'starnames.json')))
lines = json.load(open(os.path.join(src, 'constellations.lines.json')))['features']
n = 0
with open(os.path.join(out, 'stars.csv'), 'w') as f:
    for s in stars:
        mag = s['properties']['mag']
        if mag > 5.5: continue
        lon, lat = s['geometry']['coordinates']
        try: bv = float(s['properties'].get('bv') or 0.6)
        except ValueError: bv = 0.6
        nm = names.get(str(s['id']), {}).get('name', '') if mag < 2.0 else ''
        f.write(f"{lon % 360:.4f},{lat:.4f},{mag:.2f},{bv:.2f},{nm}\n"); n += 1
m = 0
with open(os.path.join(out, 'lines.csv'), 'w') as f, open(os.path.join(out, 'constellations.csv'), 'w') as g:
    for c in lines:
        pts = []
        for poly in c['geometry']['coordinates']:
            for a, b in zip(poly, poly[1:]):
                f.write(f"{a[0] % 360:.4f},{a[1]:.4f},{b[0] % 360:.4f},{b[1]:.4f}\n"); m += 1
            pts += poly
        x = y = z = 0.0
        for lon, lat in pts:
            r, d = math.radians(lon), math.radians(lat)
            x += math.cos(d)*math.cos(r); y += math.cos(d)*math.sin(r); z += math.sin(d)
        ra = math.degrees(math.atan2(y, x)) % 360
        dec = math.degrees(math.atan2(z, math.hypot(x, y)))
        g.write(f"{ra:.3f},{dec:.3f},{c['id']}\n")
print(n, 'stars', m, 'segments', len(lines), 'constellations')
