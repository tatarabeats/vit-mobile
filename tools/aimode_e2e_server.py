#!/usr/bin/env python3
import http.server
import json
import sys
import threading
import time
from urllib.parse import urlparse, parse_qs

STATE_LOCK = threading.Lock()
EVENTS = []

PAGE_HTML = """<!doctype html>
<html lang="ja">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>Google Search AI Mode Test</title>
<style>
  * { box-sizing: border-box; font-family: sans-serif; }
  html, body { margin: 0; padding: 0; height: 100%; background: #1f1f1f; color: #e8eaed; }
  .header {
    position: fixed; top: 0; left: 0; right: 0; height: 52px;
    background: #202124; display: flex; align-items: center; justify-content: space-between;
    padding: 0 12px; border-bottom: 1px solid #3c4043; z-index: 10;
  }
  .header button { background: #303134; color: #e8eaed; border: none; border-radius: 18px; padding: 6px 10px; font-size: 12px; }
  .main { padding: 62px 14px 220px 14px; }
  .card { background: #292a2d; border-radius: 14px; padding: 12px; margin-bottom: 10px; font-size: 13px; }
  .card-actions { display: flex; gap: 10px; justify-content: flex-end; margin-top: 8px; }
  .card-actions button { background: #3c4043; color: #e8eaed; border: none; border-radius: 16px; padding: 8px 12px; font-size: 12px; }
  .scroll-btn { position: fixed; right: 14px; top: 64px; background: #303134; color: #e8eaed; border: 1px solid #5f6368; border-radius: 999px; width: 40px; height: 40px; z-index: 15; }
  .composer-wrap {
    position: fixed; bottom: 0; left: 0; right: 0;
    background: #292a2d; border-top: 1px solid #3c4043; padding: 10px 12px 14px 12px; z-index: 20;
  }
  .bar-row { display: flex; align-items: flex-end; gap: 8px; }
  textarea {
    flex: 1; background: #1f1f1f; color: #fff; border: 1px solid #5f6368;
    border-radius: 18px; padding: 10px 14px; font-size: 16px; resize: none; min-height: 44px;
  }
  textarea.tall { min-height: 170px; height: 170px; }
  .icon-btn {
    width: 44px; height: 44px; border-radius: 22px; border: none;
    background: #3c4043; color: #e8eaed; font-size: 13px; flex-shrink: 0;
  }
  .send-btn {
    width: 44px; height: 44px; border-radius: 22px; border: none;
    background: #8ab4f8; color: #202124; font-weight: bold; font-size: 13px; flex-shrink: 0;
  }
  .fold-btn {
    width: 100%; height: 48px; border-radius: 24px; border: 1px solid #5f6368;
    background: #303134; color: #e8eaed; font-size: 15px; text-align: left; padding: 0 18px;
  }
  #status { margin-top: 8px; font-size: 12px; color: #8ab4f8; }
</style>
</head>
<body>
  <div class="header">
    <button aria-label="AI モードの検索履歴" onclick="badClick('history')">履歴</button>
    <button aria-label="Google ホームへ" onclick="badClick('home')">Google</button>
    <button aria-label="Google Account: ミツハシ (test@example.com), Google membership" onclick="badClick('account')">Account</button>
  </div>

  <button class="scroll-btn" aria-label="一番下までスクロール" onclick="badClick('scroll')">↓</button>

  <div class="main">
    <div class="card" aria-label="AI モードの会話">
      <div>AI モードの回答: これはテスト用の回答本文です。入力テスト用の要素を実機と同様に配置しています。</div>
      <div class="card-actions">
        <button aria-label="回答に関するその他のオプション: テスト" onclick="badClick('more_options')">⋮</button>
      </div>
    </div>
    <div id="status">waiting</div>
  </div>

  <div class="composer-wrap" id="composer"></div>

<script>
const params = new URLSearchParams(location.search);
const mode = params.get('mode') || 'compact';

function sendEvent(kind, extra) {
  fetch('/event', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(Object.assign({ mode, kind, ts: Date.now() }, extra || {}))
  }).catch(() => {});
}

function badClick(name) {
  document.getElementById('status').textContent = 'BAD_CLICK:' + name;
  sendEvent('bad_click', { button: name });
}

function renderExpanded(isTall) {
  const wrap = document.getElementById('composer');
  wrap.innerHTML = '';
  const row = document.createElement('div');
  row.className = 'bar-row';

  const ta = document.createElement('textarea');
  ta.id = 'q';
  if (isTall) ta.className = 'tall';
  ta.setAttribute('aria-label', 'AI モードで質問する');
  ta.placeholder = 'AI モードで質問する';

  const up = document.createElement('button');
  up.className = 'icon-btn';
  up.setAttribute('aria-label', '画像をアップロード');
  up.textContent = '+';
  up.onclick = () => badClick('upload');

  const send = document.createElement('button');
  send.id = 'sendBtn';
  send.className = 'send-btn';
  if (mode === 'tall') {
    send.setAttribute('aria-label', 'Send message');
    send.textContent = 'Send';
  } else {
    send.setAttribute('aria-label', '送信');
    send.textContent = '送信';
  }
  send.style.display = 'none';
  send.onclick = () => {
    const val = ta.value;
    document.getElementById('status').textContent = 'SUBMITTED:' + val;
    sendEvent('submitted', { text: val });
    ta.value = '';
    send.style.display = 'none';
  };

  function syncSendVisibility() {
    send.style.display = ta.value.trim().length > 0 ? 'inline-block' : 'none';
  }
  ta.addEventListener('input', syncSendVisibility);
  ta.addEventListener('paste', () => setTimeout(syncSendVisibility, 10));

  row.appendChild(up);
  row.appendChild(ta);
  row.appendChild(send);
  wrap.appendChild(row);
}

function renderAntigravity(busy) {
  const main = document.querySelector('.main');
  const card = document.createElement('div');
  card.className = 'card';
  card.innerHTML = '<div>Antigravity</div><div>Select model, current: Gemini</div><div>Where the agent runs</div>';
  const chip = document.createElement('button');
  chip.style.width = '220px';
  chip.style.textAlign = 'left';
  chip.textContent = '提案チップテスト';
  chip.onclick = () => badClick('left_pill');
  card.appendChild(chip);
  main.prepend(card);
  const wrap = document.getElementById('composer');
  wrap.innerHTML = '';
  const ta = document.createElement('textarea');
  ta.id = 'q';
  ta.className = 'tall';
  ta.setAttribute('aria-label', 'Message input');
  ta.placeholder = 'Ask anything';
  wrap.appendChild(ta);

  const row = document.createElement('div');
  row.className = 'bar-row';
  row.style.marginTop = '8px';

  const preset = document.createElement('button');
  preset.className = 'icon-btn';
  preset.setAttribute('aria-label', 'Agent permissions preset selector, current: Turbo');
  preset.textContent = 'Turbo';
  preset.onclick = () => badClick('preset');

  const savedAddr = document.createElement('button');
  savedAddr.className = 'icon-btn';
  savedAddr.setAttribute('aria-label', '保存した住所を表示します');
  savedAddr.textContent = '住所';
  savedAddr.onclick = () => badClick('saved_address');

  const rightBtn = document.createElement('button');
  rightBtn.id = 'sendBtn';
  rightBtn.className = 'send-btn';
  rightBtn.style.marginLeft = 'auto';
  if (busy) {
    rightBtn.setAttribute('aria-label', 'Stop generating');
    rightBtn.textContent = 'Stop';
    rightBtn.onclick = () => badClick('stop');
  } else {
    let composerActivated = false;
    rightBtn.setAttribute('aria-label', 'Send message');
    rightBtn.textContent = 'Send';
    rightBtn.disabled = true;
    const syncAgSend = () => {
      rightBtn.disabled = !(composerActivated && ta.value.trim().length > 0);
    };
    const activateComposer = () => { composerActivated = true; syncAgSend(); };
    ta.addEventListener('click', activateComposer);
    ta.addEventListener('focus', activateComposer);
    ta.addEventListener('input', syncAgSend);
    ta.addEventListener('paste', () => setTimeout(syncAgSend, 10));
    rightBtn.onclick = () => {
      const val = ta.value;
      document.getElementById('status').textContent = 'SUBMITTED:' + val;
      sendEvent('submitted', { text: val });
      ta.value = '';
      syncAgSend();
    };
  }

  row.appendChild(preset);
  row.appendChild(savedAddr);
  row.appendChild(rightBtn);
  wrap.appendChild(row);
}

if (mode === 'sakana_like') {
  // GeminiHost 印を一切持たない通常 Web チャット（全アプリ既定自動送信 ON + 「入力欄を広げる」誤爆防止 + 無ラベル送信検出）
  document.title = 'Sakana Like Chat';
  document.body.innerHTML = `
    <div class="header">
      <div>Sakana Like Chat</div>
      <div id="status">waiting</div>
    </div>
    <div class="main">
      <div class="card">こんにちは。ここにメッセージを入力すると右上に展開ボタン、右下に無ラベル送信ボタンが有効になります。</div>
    </div>
    <div class="composer-wrap" id="composer" style="position:fixed;bottom:0;left:0;right:0;background:#292a2d;padding:10px 12px 14px 12px;border-top:1px solid #3c4043;">
      <div style="position:relative;">
        <textarea id="q" class="tall" aria-label="メッセージ" placeholder="メッセージを入力" style="width:100%;min-height:170px;height:170px;padding-right:52px;"></textarea>
        <button id="expandBtn" type="button" aria-label="入力欄を広げる" style="display:none;position:absolute;top:8px;right:8px;width:36px;height:36px;border-radius:18px;border:none;background:#4a4d52;color:#fff;font-size:14px;">⤢</button>
      </div>
      <div class="bar-row" style="margin-top:8px;justify-content:space-between;align-items:center;">
        <button id="leftTool" type="button" style="width:40px;height:40px;border-radius:20px;border:none;background:#3c4043;"></button>
        <button id="sendBtn" type="button" disabled style="width:40px;height:40px;border-radius:20px;border:none;background:#8ab4f8;opacity:0.35;"></button>
      </div>
    </div>
  `;
  const ta = document.getElementById('q');
  const expandBtn = document.getElementById('expandBtn');
  const sendBtn = document.getElementById('sendBtn');
  const leftTool = document.getElementById('leftTool');
  const statusEl = document.getElementById('status');
  expandBtn.onclick = () => badClick('expand_input');
  leftTool.onclick = () => badClick('left_tool');
  const syncSakana = () => {
    const hasText = ta.value.trim().length > 0;
    expandBtn.style.display = hasText ? 'inline-block' : 'none';
    sendBtn.disabled = !hasText;
    sendBtn.style.opacity = hasText ? '1' : '0.35';
  };
  ta.addEventListener('click', syncSakana);
  ta.addEventListener('focus', syncSakana);
  ta.addEventListener('input', syncSakana);
  ta.addEventListener('paste', () => setTimeout(syncSakana, 20));
  sendBtn.onclick = () => {
    const val = ta.value;
    statusEl.textContent = 'SUBMITTED:' + val;
    sendEvent('submitted', { text: val });
    ta.value = '';
    syncSakana();
  };
} else if (mode === 'folded') {
  const wrap = document.getElementById('composer');
  const fold = document.createElement('button');
  fold.id = 'foldBtn';
  fold.className = 'fold-btn';
  fold.setAttribute('aria-label', '追加の質問をする');
  fold.textContent = '追加の質問をする';
  fold.onclick = () => {
    sendEvent('fold_opened');
    renderExpanded(false);
    setTimeout(() => {
      const ta = document.getElementById('q');
      if (ta) ta.focus();
    }, 30);
  };
  wrap.appendChild(fold);
} else if (mode === 'antigravity' || mode === 'antigravity_busy') {
  renderAntigravity(mode === 'antigravity_busy');
} else {
  renderExpanded(mode === 'tall');
}
</script>
</body>
</html>
"""

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/aimode":
            body = PAGE_HTML.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if parsed.path == "/events":
            qs = parse_qs(parsed.query)
            mode = qs.get("mode", [None])[0]
            with STATE_LOCK:
                data = [e for e in EVENTS if mode is None or e.get("mode") == mode]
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
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18080
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print(f"Serving AI Mode test server on 127.0.0.1:{port}", flush=True)
    srv.serve_forever()
