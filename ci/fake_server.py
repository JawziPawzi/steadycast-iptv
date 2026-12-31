"""Pretend Xtream servers for the emulator test. Usage: fake_server.py VIDEO.ts

Port 9001 answers the API but every stream fails. Port 9002 works. Nothing listens on 9000.
"""
import base64, json, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

VIDEO = open(sys.argv[1], "rb").read()
NAMES = ["Northline News", "Harbor 5", "Field Sports", "Kitchen Table", "Late Reel", "Little Orchard", "Second Stage", "Open Road"]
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
            try:
                self.wfile.write(VIDEO)
                time.sleep(60)
            except OSError:
                pass
            return
        self.send_error(404)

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
        return {"user_info": {"auth": 1, "status": "Active", "active_cons": "0", "max_connections": "2", "allowed_output_formats": ["ts"]}, "server_info": {"timezone": "America/Chicago"}}

    def reply(self, data):
        body = json.dumps(data).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


threading.Thread(target=ThreadingHTTPServer(("0.0.0.0", 9001), Handler).serve_forever, daemon=True).start()
ThreadingHTTPServer(("0.0.0.0", 9002), Handler).serve_forever()
