"""Builds app/src/main/assets/local, which Search uses to find the channels near a ZIP code.

    git clone --depth 1 https://github.com/iptv-org/database
    npm install --ignore-scripts us-zips@2022.9.1 all-the-cities@3.1.0
    python3 tools/make_local_tv.py database node_modules

Stations: iptv-org/database (public domain). ZIP codes: US Census, by way of us-zips (MIT).
City locations: GeoNames (CC BY 4.0), by way of all-the-cities (MIT).
"""
import collections, csv, json, os, re, struct, subprocess, sys, unicodedata

data, modules = os.path.join(sys.argv[1], "data"), os.path.abspath(sys.argv[2])
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../app/src/main/assets/local")


def node(js):
    return json.loads(subprocess.run(["node", "-e", js], check=True, capture_output=True, text=True, env={**os.environ, "NODE_PATH": modules}).stdout)


def rows(name):
    with open(os.path.join(data, name), encoding="utf-8", newline="") as f:
        yield from csv.DictReader(f)


def plain(s):
    s = unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().upper()
    s = re.sub(r"\bSAINT\b", "ST", re.sub(r"[^A-Z0-9]+", " ", s))
    return re.sub(r" (CITY|TOWN|VILLAGE)$", "", re.sub(r"\bFORT\b", "FT", s)).strip()


# ZIP codes: 3 bytes of ZIP, then latitude and longitude in hundredths of a degree, sorted by ZIP.
zips = sorted((int(z["zipCode"]), z["latitude"], z["longitude"]) for z in node("console.log(JSON.stringify(require('us-zips/array').map(z=>({...z}))))"))
with open(os.path.join(out, "zips.bin"), "wb") as f:
    for z, lat, lon in zips:
        f.write(struct.pack(">I", z)[1:] + struct.pack(">hh", round(lat * 100), round(lon * 100)))

places = {}
for c in node("console.log(JSON.stringify(require('all-the-cities').filter(c=>['US','PR','VI','GU'].includes(c.country)).map(c=>[c.name,c.country=='US'?c.adminCode:c.country,c.population,c.loc.coordinates])))"):
    k = (plain(c[0]), c[1])
    if k not in places or places[k][0] < c[2]:
        places[k] = (c[2], c[3][1], c[3][0])

# Names the two lists spell differently.
places.update({
    ("WASHINGTON", "DC"): (1, 38.90, -77.04), ("POLAND SPRING", "ME"): (1, 44.03, -70.39), ("CALUMET", "MI"): (1, 47.25, -88.45),
    ("MALAGA", "WA"): (1, 47.37, -120.20), ("PEMBINA", "ND"): (1, 48.97, -97.24), ("LOUISVILLE", "AL"): (1, 31.78, -85.55), ("ALEXANDRIA", "TN"): (1, 36.08, -86.03),
})
cities = {r["code"]: (r["name"], r["subdivision"][3:]) for r in rows("cities.csv") if r["country"] == "US"}
channels = {r["id"]: r for r in rows("channels.csv") if r["country"] == "US" and not r["closed"]}
CALL = re.compile(r"^([KW][A-Z]{2,3})(?:-(TV|DT|LD|CD|LP|CA)\d*)?(?: \d+\.\d+)?$")
found, lost = {}, collections.Counter()
for r in rows("feeds.csv"):
    ch = channels.get(r["channel"])
    if not ch:
        continue
    own = CALL.match(ch["name"].upper())
    m = CALL.match(r["name"].upper()) or own
    if not m:
        continue
    area = next((a[3:] for a in r["broadcast_area"].split(";") if a.startswith("ct/US")), None)
    if area not in cities:
        continue
    name, state = cities[area]
    name = "New York" if name == "New York City" else name
    spot = places.get((plain("New York City" if name == "New York" else name), state))
    if not spot:
        lost[f"{name}, {state}"] += 1
        continue
    small = m[2] in ("LD", "CD", "LP", "CA")
    s = found.setdefault((m[1], small), collections.OrderedDict())
    nets = s.setdefault((name, state, spot[1], spot[2]), set())
    if not own:
        nets.add(ch["name"])

calls = {}
for (call, small), spots in sorted(found.items(), key=lambda x: (x[0][0], x[0][1])):
    if call in calls:  # A small station can share its call sign with a full-power one elsewhere.
        continue
    calls[call] = max(spots.items(), key=lambda x: len(x[1])) if len(spots) == 1 else (max(spots, key=lambda k: len(spots[k])), set().union(*spots.values()))
with open(os.path.join(out, "stations.tsv"), "w", encoding="utf-8") as f:
    for call, ((name, state, lat, lon), nets) in calls.items():
        f.write("\t".join([call, name, state, f"{lat:.2f}", f"{lon:.2f}", "|".join(sorted(nets))]) + "\n")
print(len(zips), "ZIP codes,", len(calls), "stations. No location for", sum(lost.values()), lost.most_common(12))
