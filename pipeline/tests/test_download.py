"""Fetch helpers against a local server and a throwaway snapshot root."""
import http.server
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from fetchers import common


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Length", "1000" if self.path == "/cut" else "4")
        self.end_headers()
        self.wfile.write(b"data")

    def log_message(self, *args):
        pass


class DownloadTest(unittest.TestCase):
    def setUp(self):
        self.server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(self.server.server_close)
        thread = threading.Thread(target=self.server.serve_forever)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)

    def url(self, path):
        return f"http://127.0.0.1:{self.server.server_port}{path}"

    def test_a_whole_file_lands_at_its_destination(self):
        common.download(self.url("/whole"), self.dir / "f")
        self.assertEqual(b"data", (self.dir / "f").read_bytes())

    def test_a_truncated_body_is_an_error_and_leaves_no_file(self):
        with self.assertRaisesRegex(OSError, "4 of 1000 bytes"):
            common.download(self.url("/cut"), self.dir / "f")
        self.assertEqual([], list(self.dir.iterdir()))

    def test_a_refetch_withdraws_the_old_manifest_first(self):
        with mock.patch.object(common, "SNAPSHOT_ROOT", self.dir):
            common.write_manifest("s", "u", "v", "CC0", common.start_snapshot("s", "v"), [])
            self.assertTrue(common.manifest_exists("s", "v"))
            common.start_snapshot("s", "v")
            self.assertFalse(common.manifest_exists("s", "v"))


if __name__ == "__main__":
    unittest.main()
