import json
import re
import ssl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import NamedTemporaryFile
from time import monotonic, sleep


class ClientSystem(BaseHTTPRequestHandler):
    def do_GET(self):
        match = re.fullmatch(r"/client-system/client/([1-9][0-9]*)/projects", self.path)
        if match is None:
            self.send_error(404)
            return
        client_id = int(match[1])
        gate = Path(f"/tmp/snowman-smoke-enrichment-{client_id}")
        if gate.is_dir():
            started = monotonic()
            with NamedTemporaryFile(mode="w", dir=gate, prefix="arrival-", delete=False) as arrival:
                while not (gate / "release").exists():
                    if monotonic() - started >= 2.5:
                        self.send_error(504, "Smoke enrichment gate did not open")
                        return
                    sleep(0.01)
                arrival.write(f"{monotonic() - started}\n")
        body = json.dumps({
            "project": [
                {"projectId": client_id * 1000 + 1, "title": f"DC demo project for client {client_id}",
                 "dateStarted": "2020-01-01"},
            ],
        }).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain("/tls/server.crt", "/tls/server.key")
    with ThreadingHTTPServer(("", 8080), ClientSystem) as server:
        server.socket = context.wrap_socket(server.socket, server_side=True)
        server.serve_forever()
