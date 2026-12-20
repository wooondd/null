"""Converte un estratto Overpass (come shared/src/jvmTest/resources/osm/roma.json) nelle zone mostrate
dall'app: corridoi di 12 m per lato lungo le strade a pagamento, parcheggi a raso (esclusi garage e privati).
Uso: python3 -I make_zones.py <estratto.json>  -> zones.geojson, labels.geojson nella cartella corrente."""
import json, math, sys

def corridor(line, half=12.0):
    lat0 = line[0][1]; kx = 111320 * math.cos(math.radians(lat0)); ky = 110540
    p = [(x * kx, y * ky) for x, y in line]
    left, right = [], []
    for i, (x, y) in enumerate(p):
        a = p[max(i - 1, 0)]; b = p[min(i + 1, len(p) - 1)]
        dx, dy = b[0] - a[0], b[1] - a[1]; n = math.hypot(dx, dy) or 1
        nx, ny = -dy / n, dx / n
        left.append(((x + nx * half) / kx, (y + ny * half) / ky)); right.append(((x - nx * half) / kx, (y - ny * half) / ky))
    ring = [list(q) for q in left + right[::-1]]; ring.append(ring[0]); return ring

zones, labels = [], []
for e in json.load(open(sys.argv[1]))['elements']:
    t = e.get('tags', {}); g = [[q['lon'], q['lat']] for q in e['geometry']]
    if t.get('amenity') == 'parking':
        if t.get('parking') in ('underground', 'multi-storey', 'rooftop') or t.get('access') in ('private', 'customers') or g[0] != g[-1]:
            continue
        ring, kind = g, 'lot'
    else:
        ring, kind = corridor(g), 'street'
    zones.append({'type': 'Feature', 'properties': {'kind': kind}, 'geometry': {'type': 'Polygon', 'coordinates': [ring]}})
    labels.append({'type': 'Feature', 'properties': {}, 'geometry': {'type': 'Point', 'coordinates': [
        sum(q[0] for q in ring) / len(ring), sum(q[1] for q in ring) / len(ring)]}})
json.dump({'type': 'FeatureCollection', 'features': zones}, open('zones.geojson', 'w'))
json.dump({'type': 'FeatureCollection', 'features': labels}, open('labels.geojson', 'w'))
