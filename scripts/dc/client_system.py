import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class ClientSystem(BaseHTTPRequestHandler):
    def do_GET(self):
        # Client 6 is the Liquibase seed client with no local projects.
        if self.path != "/client-system/client/6/projects":
            self.send_error(404)
            return
        body = json.dumps({
            "project": [
                {"projectId": 6001, "title": "DC demo project", "dateStarted": "2020-01-01"},
            ],
        }).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    ThreadingHTTPServer(("", 8080), ClientSystem).serve_forever()
