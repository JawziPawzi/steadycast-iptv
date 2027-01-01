"""Pretend Xtream servers for the emulator test. Usage: fake_server.py FILM.mp4 LIVE.ts...

Port 9001 answers the API but every stream fails. Port 9002 works. Nothing listens on 9000.
/outage?on=1 stops the API on both, and on=0 brings it back. Streams carry on.
"""
import base64, json, struct, sys, threading, time, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

FILM = open(sys.argv[1], "rb").read()
VIDEOS = [open(f, "rb").read() for f in sys.argv[2:]]
VIDEO_SECONDS = 240
HOST = "http://10.0.2.2:9002"
COLORS = [((27, 58, 75), (224, 122, 95)), ((61, 64, 91), (242, 204, 143)), ((38, 70, 83), (42, 157, 143)), ((73, 34, 91), (231, 111, 81)), ((20, 54, 66), (163, 206, 241)), ((52, 78, 65), (218, 215, 205))]
FILMS = ["The Long Platform (2021)", "Coastline by Rail", "Winter Cup", "A Quiet Harbor", "Bread School: The Movie", "Second Stage"]
# Title, group and rating. They come after the six above, which some tests count on.
MORE = [(f"{name} ({2026 - i % 14 if i % 3 else time.localtime().tm_year})", str(1 + i % 4), 5 + (i * 7 % 45) / 10) for i, name in enumerate([
    "Salt and Signal", "The Ninth Lantern", "Paper Rivers", "Night Ferry", "Winter Cup 2", "Orchard Street", "Two Left Turns", "The Quiet Engine",
    "Glass Mountain", "Moss and Pip: Lost", "A Map of Rain", "Copper Sky", "The Last Tram", "Foghorn", "Small Hours", "Northbound",
    "The Clockmaker's Dog", "Tin Roof Summer", "Kingfisher", "Half a Harbor", "Snow on the Line", "The Understudy", "Driftwood", "Marmalade"])]
NAMES = ["Northline News", "Harbor 5", "Field Sports", "Kitchen Table", "Late Reel", "Little Orchard", "Second Stage", "Open Road",
         "US: CNN HD", "US| FOX 32 Chicago", "US: ESPN 2 FHD", "US: ABC 7 Chicago WLS HD"]
SHOWS = ["Evening Report", "Coastline by Rail", "Winter Cup", "Bread School", "The Long Platform", "Moss and Pip"]


def b64(s):
    return base64.b64encode(s.encode()).decode()


def png(w, h, pixel):
    rows = b"".join(b"\0" + b"".join(bytes(pixel(x, y)) for x in range(w)) for y in range(h))
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def poster(n, w=200, h=300):
    """A sun over hills, in different colors for each title."""
    dark, light = COLORS[n % len(COLORS)]
    cx, cy, r = w * (0.3 + 0.1 * (n % 5)), h * 0.42, w * 0.17
    def pixel(x, y):
        for k, base in enumerate((0.72, 0.60)):  # The nearer hill is drawn over the farther one.
            if y > h * (base + 0.05 * (((x / w * 2 + n * 0.37 + k * 0.5) % 2 - 1) ** 2)):
                return tuple(int(c * (0.55 if k == 0 else 0.8)) for c in dark) + (255,)
        if (x - cx) ** 2 + (y - cy) ** 2 < r * r:
            return tuple(min(255, c + 25) for c in light) + (255,)
        t = min(1, y / h * 1.3) * 0.75
        return tuple(int(a + (b - a) * t) for a, b in zip(dark, light)) + (255,)
    return png(w, h, pixel)


def logo(n, s=96):
    dark, light = COLORS[n % len(COLORS)]
    def pixel(x, y):
        d = ((x - s / 2) ** 2 + (y - s / 2) ** 2) ** 0.5 / (s / 2)
        inner = [abs(x - y) < s * 0.16, abs(x - s / 2) < s * 0.12, d < 0.4, abs(y - s / 2) < s * 0.12][n % 4]
        return (*(dark if inner else light), 255 if d < 0.94 else 0)
    return png(s, s, pixel)


IMAGES = {f"/{kind.__name__}/{n}.png": kind(n) for kind in (poster, logo) for n in range(12)}


class Handler(BaseHTTPRequestHandler):
    outage = False

    def do_GET(self):
        url = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == "/outage":
            Handler.outage = q["on"] == "1"
            return self.reply({})
        if url.path == "/player_api.php" and Handler.outage:
            return self.send_error(503)
        if url.path == "/player_api.php":
            return self.reply(self.api(q))
        if url.path in IMAGES:
            return self.reply(IMAGES[url.path], "image/png")
        if url.path.startswith(("/live/", "/timeshift/")) and self.server.server_port == 9002:
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.end_headers()
            number = "".join(c for c in url.path.rsplit("/", 1)[-1].split(".")[0] if c.isdigit())
            video = VIDEOS[int(number or 0) % len(VIDEOS)]
            # A few seconds at once, then at the speed it plays, like a real live channel.
            rate = len(video) // VIDEO_SECONDS
            sent, began = 0, time.time()
            try:
                while sent < len(video):
                    due = min(len(video), int((time.time() - began + 5) * rate))
                    self.wfile.write(video[sent:due])
                    sent = due
                    time.sleep(0.25)
            except OSError:
                pass
            return
        if url.path.startswith(("/movie/", "/series/")) and self.server.server_port == 9002:
            return self.film()
        self.send_error(404)

    def film(self):
        start, stop = 0, len(FILM) - 1
        ranged = self.headers.get("Range", "")
        if ranged.startswith("bytes="):
            a, b = ranged[6:].split("-")
            start, stop = int(a), int(b) if b else stop
        self.send_response(206 if ranged else 200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(stop - start + 1))
        if ranged:
            self.send_header("Content-Range", f"bytes {start}-{stop}/{len(FILM)}")
        self.end_headers()
        try:
            self.wfile.write(FILM[start:stop + 1])
        except OSError:
            pass

    def api(self, q):
        action = q.get("action")
        if action == "get_live_categories":
            return [{"category_id": "1", "category_name": "News"}, {"category_id": "2", "category_name": "Shows"}]
        if action == "get_live_streams":
            return [{"num": i + 1, "name": n, "stream_id": 100 + i, "stream_icon": f"{HOST}/logo/{i}.png", "category_id": "1" if i == 0 else "2", "tv_archive": 1 if i == 1 else 0, "tv_archive_duration": "2"} for i, n in enumerate(NAMES)]
        if action in ("get_short_epg", "get_simple_data_table"):
            i = int(q["stream_id"]) - 100
            start = int(time.time()) // 1800 * 1800 - 1800 * (i % 2) - (0 if action == "get_short_epg" else 6 * 3600)
            out = []
            for k in range(6 if action == "get_short_epg" else 16):
                length = 1800 * (1 + (i + k) % 3)
                out.append({"title": b64(SHOWS[(i + k) % len(SHOWS)]), "description": b64("A made-up program for testing the guide."),
                            "start_timestamp": str(start), "stop_timestamp": str(start + length)})
                start += length
            return {"epg_listings": out}
        if action == "get_vod_categories":
            return [{"category_id": "1", "category_name": "Drama"}, {"category_id": "2", "category_name": "Documentary"}, {"category_id": "3", "category_name": "EN| Comedy"}, {"category_id": "4", "category_name": "FR| Action"}]
        if action == "get_vod_streams":
            return [{"num": i + 1, "name": n, "stream_id": 500 + i, "stream_icon": f"{HOST}/poster/{i}.png", "rating": str(5 + i / 2), "added": str(1700000000 + i), "category_id": "1" if i % 2 == 0 else "2", "container_extension": "mp4"} for i, n in enumerate(FILMS)] + [
                {"num": i + 7, "name": n, "stream_id": 510 + i, "stream_icon": f"{HOST}/poster/{(i + 6) % 12}.png", "rating": str(r), "added": str(int(time.time()) - i * 86400 * 9), "category_id": g, "container_extension": "mp4"} for i, (n, g, r) in enumerate(MORE)]
        if action == "get_vod_info":
            return {"info": {"plot": "A made-up film for testing. The last train is late, and nobody at the station agrees why.", "cast": "Nobody Real, Somebody Else", "director": "A. Tester", "genre": "Drama", "releasedate": "2021-03-04", "duration_secs": 60, "backdrop_path": [f"{HOST}/poster/{int(q['vod_id']) % 12}.png"]},
                    "movie_data": {"stream_id": q["vod_id"], "container_extension": "mp4"}}
        if action == "get_series_categories":
            return [{"category_id": "1", "category_name": "Drama"}]
        if action == "get_series":
            return [{"name": "Harbor Lights", "series_id": 700, "cover": f"{HOST}/poster/7.png", "category_id": "1", "rating": "8"}]
        if action == "get_series_info":
            return {"info": {"plot": "Boats, mostly."}, "episodes": {str(n): [{"id": str(800 + n * 10 + e), "episode_num": e, "title": f"Harbor Lights - S0{n}E0{e} - Part {e}", "container_extension": "mp4", "season": n, "info": {"plot": "Someone finds a boat.", "duration_secs": 60}} for e in (1, 2)] for n in (1, 2)}}
        return {"user_info": {"auth": 1, "status": "Active", "active_cons": "0", "max_connections": "4", "exp_date": str(int(time.time()) + 90 * 86400), "allowed_output_formats": ["ts"]}, "server_info": {"timezone": "America/Chicago"}}

    def reply(self, data, kind="application/json"):
        body = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


threading.Thread(target=ThreadingHTTPServer(("0.0.0.0", 9001), Handler).serve_forever, daemon=True).start()
ThreadingHTTPServer(("0.0.0.0", 9002), Handler).serve_forever()
