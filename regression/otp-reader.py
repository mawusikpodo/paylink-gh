#!/usr/bin/env python3
"""#86: hands the regression suite the one-time code onboarding-service logged for a sign-up.

Locally, codes go to onboarding-service's log (console delivery, development only), the way the
integration tests read them. Newman cannot read a file, so regression/run.sh starts this on
127.0.0.1 and the collection asks it: GET /signups/<id> -> {"code": "123456"}, or 404.

    otp-reader.py <onboarding-service log> <port>
"""
import json
import re
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

LOG, PORT = sys.argv[1], int(sys.argv[2])
PATH = re.compile(r"^/signups/([0-9a-f-]{36})$")


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        match = PATH.match(self.path)
        code = None
        if match:
            line = re.compile(r"One-time code for sign-up " + match.group(1) + r": ([0-9]{6})")
            with open(LOG, encoding="utf-8", errors="replace") as log:
                for found in map(line.search, log):
                    code = found.group(1) if found else code  # the latest code wins
        body = json.dumps({"code": code} if code else {"error": "no code logged"}).encode()
        self.send_response(200 if code else 404)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):  # quiet: the codes stay out of the run's output
        pass


HTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
