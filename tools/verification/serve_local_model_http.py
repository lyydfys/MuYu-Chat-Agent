#!/usr/bin/env python3
"""Serve one file over HTTP for the real-device download/resume probe.

Why a custom server: `python -m http.server` does **not** implement Range requests, and the
installer's resume path requires `Range: bytes=N-` -> `206 Partial Content` to be meaningful.
This server implements exactly that, plus optional throttling so a `am force-stop` can be
issued while the transfer is still in flight, and a request log (Range header included) that
the verification report can quote verbatim.

Production download URLs are untouched: the device reaches this server through
`adb reverse tcp:<port> tcp:<port>`, and only the debug probe passes a URL override.

Example:
  python tools/verification/serve_local_model_http.py \
    --file build/sherpa-dl/sensevoice.tar.bz2 --port 8899 --rate-mbps 2.0 \
    --log build/sp-dl-real/http-server.log
"""

import argparse
import datetime
import os
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

CHUNK = 64 * 1024
RANGE_RE = re.compile(r"^bytes=(\d+)-(\d*)$")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "MCA-SP-DL/1.0"

    def log_message(self, fmt, *args):  # silence default stderr logging
        pass

    def _log(self, message):
        line = "{} {} {}".format(
            datetime.datetime.now().isoformat(timespec="seconds"),
            self.client_address[0],
            message,
        )
        print(line, flush=True)
        if self.server.log_path:
            with open(self.server.log_path, "a", encoding="utf-8") as handle:
                handle.write(line + "\n")

    def do_HEAD(self):
        self._serve(head=True)

    def do_GET(self):
        self._serve(head=False)

    def _serve(self, head):
        path = urlsplit(self.path).path
        if path != self.server.url_path:
            self._log("{} {} -> 404".format("HEAD" if head else "GET", path))
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return

        file_size = self.server.file_size
        range_header = self.requestHeaders.get("Range")
        start, end, status = 0, file_size - 1, 200
        if range_header:
            match = RANGE_RE.match(range_header.strip())
            if not match:
                self._log("range header rejected: {!r} -> 416".format(range_header))
                self.send_response(416)
                self.send_header("Content-Range", "bytes */{}".format(file_size))
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            start = int(match.group(1))
            requested_end = match.group(2)
            if requested_end:
                end = min(int(requested_end), file_size - 1)
            if start >= file_size or start > end:
                self._log("range not satisfiable: {!r} -> 416".format(range_header))
                self.send_response(416)
                self.send_header("Content-Range", "bytes */{}".format(file_size))
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            status = 206

        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        if status == 206:
            self.send_header(
                "Content-Range", "bytes {}-{}/{}".format(start, end, file_size)
            )
        self.end_headers()

        self._log(
            "{} {} range={!r} -> {} Content-Length={} range_start={}".format(
                "HEAD" if head else "GET", path, range_header, status, length, start
            )
        )
        if head or length <= 0:
            return

        rate = self.server.rate_mbps
        sent = 0
        started = time.monotonic()
        try:
            with open(self.server.file_path, "rb") as handle:
                handle.seek(start)
                remaining = length
                while remaining > 0:
                    chunk = handle.read(min(CHUNK, remaining))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    self.wfile.flush()
                    sent += len(chunk)
                    remaining -= len(chunk)
                    if rate > 0:
                        target = sent / (rate * 1024 * 1024)
                        elapsed = time.monotonic() - started
                        if target > elapsed:
                            time.sleep(target - elapsed)
            self._log(
                "{} {} finished sent={} elapsed_s={:.2f}".format(
                    "HEAD" if head else "GET", path, sent, time.monotonic() - started
                )
            )
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError) as error:
            self._log(
                "{} {} aborted sent={} reason={}".format(
                    "HEAD" if head else "GET", path, sent, type(error).__name__
                )
            )

    @property
    def requestHeaders(self):
        return self.headers


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--file", required=True, help="file to serve")
    parser.add_argument("--port", type=int, default=8899, help="bind port (default 8899)")
    parser.add_argument(
        "--rate-mbps",
        type=float,
        default=0.0,
        help="throttle to MB/s (0 = unlimited); use a slow rate so force-stop lands mid-transfer",
    )
    parser.add_argument("--log", default=None, help="append request log to this file")
    parser.add_argument("--path", default=None, help="URL path (default: /<file basename>)")
    args = parser.parse_args()

    file_path = os.path.abspath(args.file)
    file_size = os.path.getsize(file_path)
    url_path = args.path or "/" + os.path.basename(file_path)

    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    server.daemon_threads = True
    server.file_path = file_path
    server.file_size = file_size
    server.url_path = url_path
    server.rate_mbps = args.rate_mbps
    server.log_path = args.log

    print(
        "serving {} ({} bytes) at http://127.0.0.1:{}{} rate_mbps={}".format(
            file_path, file_size, args.port, url_path, server.rate_mbps
        ),
        flush=True,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        print("server stopped", flush=True)


if __name__ == "__main__":
    main()
