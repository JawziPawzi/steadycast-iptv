"""Pretend Xtream servers for the emulator test. Usage: fake_server.py VIDEO.ts FILM.mp4

Port 9001 answers the API but every stream fails. Port 9002 works. Nothing listens on 9000.
"""
import base64, json, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

VIDEO = open(sys.argv[1], "rb").read()
VIDEO_SECONDS = 240
FILM = open(sys.argv[2], "rb").read()
FILMS = ["The Long Platform (2021)", "Coastline by Rail", "Winter Cup", "A Quiet Harbor", "Bread School: The Movie", "Second Stage"]
NAMES = ["Northline News", "Harbor 5", "Field Sports", "Kitchen Table", "Late Reel", "Little Orchard", "Second Stage", "Open Road",
         "US: CNN HD", "US| FOX 32 Chicago", "US: ESPN 2 FHD", "US: ABC 7 Chicago WLS HD"]
SHOWS = ["Evening Report", "Coastline by Rail", "Winter Cup", "Bread School", "The Long Platform", "Moss and Pip"]


def b64(s):
    return base64.b64encode(s.encode()).decode()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == "/player_api.php":
            return self.reply(self.api(q))
        if url.path.startswith(("/live/", "/timeshift/")) and self.server.server_port == 9002:
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.end_headers()
            # A few seconds at once, then at the speed it plays, like a real live channel.
            rate = len(VIDEO) // VIDEO_SECONDS
            sent, began = 0, time.time()
            try:
                while sent < len(VIDEO):
                    due = min(len(VIDEO), int((time.time() - began + 5) * rate))
                    self.wfile.write(VIDEO[sent:due])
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
            return [{"num": i + 1, "name": n, "stream_id": 100 + i, "category_id": "1" if i == 0 else "2", "tv_archive": 1 if i == 1 else 0, "tv_archive_duration": "2"} for i, n in enumerate(NAMES)]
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
            return [{"category_id": "1", "category_name": "Drama"}, {"category_id": "2", "category_name": "Documentary"}]
        if action == "get_vod_streams":
            return [{"num": i + 1, "name": n, "stream_id": 500 + i, "stream_icon": "", "rating": str(5 + i / 2), "added": str(1700000000 + i), "category_id": "1" if i % 2 == 0 else "2", "container_extension": "mp4"} for i, n in enumerate(FILMS)]
        if action == "get_vod_info":
            return {"info": {"plot": "A made-up film for testing. The last train is late, and nobody at the station agrees why.", "cast": "Nobody Real, Somebody Else", "director": "A. Tester", "genre": "Drama", "releasedate": "2021-03-04", "duration_secs": 60, "backdrop_path": []},
                    "movie_data": {"stream_id": q["vod_id"], "container_extension": "mp4"}}
        if action == "get_series_categories":
            return [{"category_id": "1", "category_name": "Drama"}]
        if action == "get_series":
            return [{"name": "Harbor Lights", "series_id": 700, "cover": "", "category_id": "1", "rating": "8"}]
        if action == "get_series_info":
            return {"info": {"plot": "Boats, mostly."}, "episodes": {str(n): [{"id": str(800 + n * 10 + e), "episode_num": e, "title": f"Harbor Lights - S0{n}E0{e} - Part {e}", "container_extension": "mp4", "season": n, "info": {"plot": "Someone finds a boat.", "duration_secs": 60}} for e in (1, 2)] for n in (1, 2)}}
        return {"user_info": {"auth": 1, "status": "Active", "active_cons": "0", "max_connections": "4", "allowed_output_formats": ["ts"]}, "server_info": {"timezone": "America/Chicago"}}

    def reply(self, data):
        body = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


threading.Thread(target=ThreadingHTTPServer(("0.0.0.0", 9001), Handler).serve_forever, daemon=True).start()
ThreadingHTTPServer(("0.0.0.0", 9002), Handler).serve_forever()
