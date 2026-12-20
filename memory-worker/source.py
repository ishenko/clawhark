import base64
import os
import re
import secrets
import time
import json
from pathlib import Path
from urllib.request import build_opener, HTTPRedirectHandler, Request

from cryptography.hazmat.primitives.serialization import load_pem_private_key

BASE = Path(os.getenv("ARCHIVE_DIR", "/state"))
NAME = re.compile(r"chunk_([0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2})(?:_[0-9]{3})?(?:_(?:capture|final)_[0-9]+)?\.(?:wav|m4a)")


class Direct(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def pull(name):
    if name != "list" and not NAME.fullmatch(name):
        raise ValueError("invalid name")
    data = f"{int(time.time())}\n{secrets.token_hex(16)}\n{name}".encode()
    key = load_pem_private_key((BASE / "worker.pem").read_bytes(), password=None)
    signature = base64.b64encode(key.sign(data)).decode()
    url = os.environ["RECEIVER"]
    if not url.startswith("https://"):
        raise ValueError("HTTPS required")
    request = Request(url + "/v1/worker", data, {"X-Signature": signature, "Content-Type": "application/octet-stream"})
    with build_opener(Direct()).open(request, timeout=90) as r:
        limit = (8 if name == "list" else 64) << 20
        body = r.read(limit + 1)
        if r.status != 200 or not body or len(body) > limit:
            raise ValueError("invalid response")
        if name == "list":
            return [n for n in json.loads(body) if NAME.fullmatch(n)]
        if len(body) != int(r.headers["Content-Length"]):
            raise ValueError("short read")
        return body, r.headers.get("X-Place")
