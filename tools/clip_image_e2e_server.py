#!/usr/bin/env python3
import http.server
import json
import sys
import threading
from urllib.parse import urlparse, parse_qs

STATE_LOCK = threading.Lock()
EVENTS = []

PAGE_HTML = """<!doctype html>
<html lang="ja">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>Clipboard Image Paste E2E</title>
<style>
  * { box-sizing: border-box; font-family: sans-serif; }
  body { margin: 0; padding: 20px 14px; background: #1f1f1f; color: #e8eaed; }
  .toolbar { display: flex; gap: 10px; margin-bottom: 24px; }
  button {
    background: #303134; color: #e8eaed; border: 1px solid #5f6368;
    border-radius: 10px; padding: 12px 16px; font-size: 15px;
  }
  textarea {
    width: 100%; height: 140px; margin-top: 24px;
    background: #121212; color: #fff; border: 2px solid #8ab4f8;
    border-radius: 12px; padding: 14px; font-size: 16px;
  }
  #status { margin-top: 14px; font-size: 13px; color: #8ab4f8; word-break: break-all; }
</style>
</head>
<body>
  <div class="toolbar">
    <button id="copyBtn" type="button" onclick="copyText()">Copy text</button>
    <button id="clearBtn" type="button" onclick="clearBox()">Clear</button>
  </div>
  <textarea id="box" placeholder="Tap or long-press here to paste"></textarea>
  <div id="status">ready</div>

<script>
const params = new URLSearchParams(location.search);
let caseName = params.get('case') || 'default';

function postEvent(kind, extra) {
  fetch('/event', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(Object.assign({ case: caseName, kind, ts: Date.now() }, extra || {}))
  }).catch(() => {});
}

function clearBox() {
  const b = document.getElementById('box');
  b.value = '';
  document.getElementById('status').textContent = 'cleared';
}

async function copyText() {
  const txt = 'latest plain text';
  let ok = false;
  try {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      await navigator.clipboard.writeText(txt);
      ok = true;
    }
  } catch (_) {}
  if (!ok) {
    const tmp = document.createElement('textarea');
    tmp.value = txt;
    document.body.appendChild(tmp);
    tmp.select();
    ok = document.execCommand('copy');
    document.body.removeChild(tmp);
  }
  document.getElementById('status').textContent = 'copied:' + ok;
  postEvent('copied_text', { ok, text: txt });
}

const box = document.getElementById('box');
box.addEventListener('paste', (ev) => {
  const dt = ev.clipboardData;
  const files = [];
  if (dt && dt.files) {
    for (let i = 0; i < dt.files.length; i++) {
      const f = dt.files[i];
      files.push({ name: f.name || '', type: f.type || '', size: f.size || 0 });
    }
  }
  const items = [];
  if (dt && dt.items) {
    for (let i = 0; i < dt.items.length; i++) {
      items.push({ kind: dt.items[i].kind, type: dt.items[i].type });
    }
  }
  const text = dt ? (dt.getData('text/plain') || '') : '';
  document.getElementById('status').textContent =
    'PASTE files=' + JSON.stringify(files) + ' text=' + JSON.stringify(text);
  postEvent('paste', { files, items, text });
});
</script>
</body>
</html>
"""

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/clip-test":
            body = PAGE_HTML.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if parsed.path == "/events":
            qs = parse_qs(parsed.query)
            case_name = qs.get("case", [None])[0]
            with STATE_LOCK:
                data = [e for e in EVENTS if case_name is None or e.get("case") == case_name]
            body = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.send_response(404)
        self.end_headers()

    def do_POST(self):
        if self.path == "/event":
            n = int(self.headers.get("Content-Length", "0") or "0")
            raw = self.rfile.read(n).decode("utf-8", errors="replace")
            try:
                ev = json.loads(raw)
            except Exception:
                ev = {"raw": raw}
            with STATE_LOCK:
                EVENTS.append(ev)
            print("EVENT:", json.dumps(ev, ensure_ascii=False), flush=True)
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"ok")
            return
        if self.path == "/reset":
            with STATE_LOCK:
                EVENTS.clear()
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"ok")
            return
        self.send_response(404)
        self.end_headers()

if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18081
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print(f"Serving clip image E2E server on 127.0.0.1:{port}", flush=True)
    srv.serve_forever()
