import json
import re
import ssl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class ClientSystem(BaseHTTPRequestHandler):
    def do_GET(self):
        match = re.fullmatch(r"/client-system/client/([1-9][0-9]*)/projects", self.path)
        if match is None:
            self.send_error(404)
            return
        client_id = int(match[1])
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
