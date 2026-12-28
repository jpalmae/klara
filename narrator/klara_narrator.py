#!/usr/bin/env python3
"""Klara Narrador: live video from the glasses (UVC camera) + AI narration in Spanish.

Camera frames come from ffmpeg/avfoundation (UVC camera, name in NARRATOR_CAMERA).
Every ~2.8 s the latest frame is sent to a vision LLM via the Nous inference API
and the resulting Spanish description is pushed to the web UI.
"""
import base64
import glob
import json
import os
import re
import signal
import subprocess
import threading
import time
import urllib.error
import urllib.request
from collections import deque
from difflib import SequenceMatcher
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SCRATCH = os.path.dirname(os.path.abspath(__file__))
FFMPEG = sorted(glob.glob(os.path.expanduser("~/.hermes/tools/ffmpeg-*/ffmpeg")))[-1]
PORT_FILE = os.path.join(SCRATCH, "klara_narrator.port")
AUTH_FILE = os.path.expanduser("~/.hermes/auth.json")
MODEL = os.environ.get("NARRATOR_MODEL", "google/gemini-3.5-flash-lite")
CYCLE = float(os.environ.get("NARRATOR_CYCLE", "2.8"))
# UVC device name of the glasses camera (override with NARRATOR_CAMERA for other models).
CAMERA_NAME = os.environ.get("NARRATOR_CAMERA", "Mentra Camera")

cond = threading.Condition()
cam = {"frame": None, "seq": 0, "w": 0, "h": 0, "times": deque(maxlen=120), "started": time.time(), "error": None}
nar = {"current": None, "history": [], "busy": False, "error": None, "last_latency": None,
       "calls": 0, "changed": 0, "last_change": 0.0}
watch = {"proc": None, "spawned": 0.0, "restarts": 0}
children = []
LOG = open(os.path.join(SCRATCH, "klara_narrator_ffmpeg.log"), "ab", buffering=0)


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


# ---------------------------------------------------------------- camera -----

def find_camera():
    out = subprocess.run(
        [FFMPEG, "-hide_banner", "-f", "avfoundation", "-list_devices", "true", "-i", ""],
        capture_output=True, text=True, timeout=20,
    ).stderr
    in_video = False
    for line in out.splitlines():
        if "AVFoundation video devices" in line:
            in_video = True
            continue
        if "AVFoundation audio devices" in line:
            in_video = False
            continue
        if in_video:
            m = re.search(r"\[(\d+)\]\s+(.*)$", line)
            if m and CAMERA_NAME in m.group(2):
                return int(m.group(1))
    return None


def jpeg_size(b):
    i, n = 2, len(b)
    while i + 9 < n:
        if b[i] != 0xFF:
            i += 1
            continue
        marker = b[i + 1]
        if marker in (0xC0, 0xC1, 0xC2, 0xC3):
            return (b[i + 7] << 8) | b[i + 8], (b[i + 5] << 8) | b[i + 6]
        if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
            i += 2
            continue
        if i + 4 > n:
            break
        i += 2 + max((b[i + 2] << 8) | b[i + 3], 2)
    return 0, 0


def reader_loop():
    while True:
        proc = None
        try:
            idx = find_camera()
            if idx is None:
                with cond:
                    cam["error"] = f"No se encontró '{CAMERA_NAME}' por USB"
                    cond.notify_all()
                time.sleep(2)
                continue
            cmd = [
                FFMPEG, "-hide_banner", "-loglevel", "warning", "-f", "avfoundation",
                "-framerate", "30", "-i", f"{idx}:none", "-an",
                "-vf", "fps=12,scale=960:-2", "-f", "mjpeg", "-q:v", "5", "pipe:1",
            ]
            log(f"spawning ffmpeg (camera idx {idx})")
            proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=LOG, bufsize=0)
            children.append(proc)
            watch["proc"] = proc
            watch["spawned"] = time.time()
            watch["base_seq"] = cam["seq"]
            buf = b""
            while True:
                chunk = proc.stdout.read(32768)
                if not chunk:
                    break
                buf += chunk
                while True:
                    a = buf.find(b"\xff\xd8")
                    if a < 0:
                        buf = b""
                        break
                    end = buf.find(b"\xff\xd9", a + 2)
                    if end < 0:
                        if a > 0:
                            buf = buf[a:]
                        break
                    frame = buf[a:end + 2]
                    buf = buf[end + 2:]
                    w, h = jpeg_size(frame)
                    now = time.time()
                    with cond:
                        cam["frame"] = frame
                        cam["seq"] += 1
                        cam["w"], cam["h"] = w, h
                        cam["times"].append(now)
                        cam["error"] = None
                        cond.notify_all()
        except Exception as e:
            with cond:
                cam["error"] = str(e)
                cond.notify_all()
            time.sleep(1)
        finally:
            if proc is not None:
                try:
                    proc.terminate()
                except Exception:
                    pass
                try:
                    children.remove(proc)
                except ValueError:
                    pass


def watchdog():
    while True:
        time.sleep(1)
        with cond:
            times = list(cam["times"])
            seq = cam["seq"]
        now = time.time()
        proc = watch["proc"]
        last = times[-1] if times else watch["spawned"]
        if proc is not None and proc.poll() is None and now - watch["spawned"] > 5 and now - last > 3:
            if seq == watch.get("base_seq") and now - watch["spawned"] < 8:
                continue  # still warming up: the camera can take several seconds to deliver its first frame
            watch["restarts"] += 1
            log(f"stall detected ({now - last:.1f}s without frames) -> restarting ffmpeg #{watch['restarts']}")
            try:
                proc.kill()
            except Exception:
                pass


# -------------------------------------------------------------- narrator -----

SYSTEM = (
    "Eres el narrador en vivo de unas gafas inteligentes que lleva puesta una persona. "
    "Describe en 1 o 2 frases muy breves (máximo 24 palabras), en español, lo que se ve ahora mismo en la cámara. "
    "Sé concreto: personas, objetos, acciones, lugares; si hay texto legible, cítalo. "
    "No inventes ni supongas lo que no se ve. Responde solo con la descripción, sin comillas ni viñetas."
)


def nous_auth():
    d = json.load(open(AUTH_FILE))["providers"]["nous"]
    return d["access_token"], d["inference_base_url"].rstrip("/")


def downscale(jpeg):
    raw = os.path.join(SCRATCH, "_narr_raw.jpg")
    small = os.path.join(SCRATCH, "_narr_small.jpg")
    with open(raw, "wb") as f:
        f.write(jpeg)
    subprocess.run(
        [FFMPEG, "-hide_banner", "-loglevel", "error", "-i", raw, "-vf", "scale=512:-2", "-q:v", "6", "-y", small],
        check=True, timeout=10,
    )
    with open(small, "rb") as f:
        return f.read()


def describe(jpeg):
    token, api = nous_auth()
    small = downscale(jpeg)
    if len(small) < 5000:  # camera warm-up black frame: nothing worth narrating
        return None, 0
    b64 = base64.b64encode(small).decode()
    with cond:
        prev = nar["current"]["text"] if nar["current"] else None
    user_text = "¿Qué se ve ahora mismo en la cámara?"
    if prev:
        user_text += f"\n(Contexto: la descripción anterior fue «{prev}». Céntrate en lo que se ve ahora.)"
    payload = {
        "model": MODEL,
        "messages": [
            {"role": "system", "content": SYSTEM},
            {"role": "user", "content": [
                {"type": "text", "text": user_text},
                {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + b64}},
            ]},
        ],
        "max_tokens": 140,
        "temperature": 0.25,
        "reasoning_effort": "minimal",
    }
    req = urllib.request.Request(
        api + "/chat/completions",
        data=json.dumps(payload).encode(),
        headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
    )
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=20) as r:
        d = json.load(r)
    dt = time.time() - t0
    text = (d["choices"][0]["message"].get("content") or "").strip()
    text = " ".join(text.replace("\n", " ").strip('"“”').split())
    return text, dt


def narrator_loop():
    while True:
        t_start = time.time()
        with cond:
            frame = cam["frame"]
            last_frame = cam["times"][-1] if cam["times"] else 0
        if frame is None or time.time() - last_frame > 3:
            time.sleep(0.4)
            continue
        try:
            with cond:
                nar["busy"] = True
            frame_ts = time.time()
            text, dt = describe(frame)
            if text is None:
                with cond:
                    nar["busy"] = False
                time.sleep(0.4)
                continue
            if not text:
                raise ValueError("respuesta vacía")
            now = time.time()
            with cond:
                nar["busy"] = False
                nar["error"] = None
                nar["last_latency"] = round(dt, 2)
                nar["calls"] += 1
                cur = nar["current"]
                same = bool(cur) and SequenceMatcher(None, cur["text"].lower(), text.lower()).ratio() > 0.86
                if same:
                    cur["seen"] = now
                    cur["stable_for"] = round(now - nar["last_change"], 1)
                else:
                    nar["changed"] += 1
                    nar["last_change"] = now
                    item = {"id": nar["changed"], "text": text, "ts": frame_ts, "latency": round(dt, 2), "seen": now, "stable_for": 0}
                    nar["current"] = item
                    nar["history"].insert(0, dict(item))
                    nar["history"] = nar["history"][:30]
        except urllib.error.HTTPError as e:
            body = ""
            try:
                body = e.read().decode("utf-8", "replace")[:200]
            except Exception:
                pass
            with cond:
                nar["busy"] = False
                nar["error"] = f"HTTP {e.code}: {body}"
        except Exception as e:
            with cond:
                nar["busy"] = False
                nar["error"] = f"{type(e).__name__}: {e}"
        time.sleep(max(0.3, CYCLE - (time.time() - t_start)))


def snapshot():
    now = time.time()
    with cond:
        times = [t for t in cam["times"] if now - t <= 2.0]
        fresh = bool(cam["times"]) and (now - cam["times"][-1] <= 3)
        cur = None
        if nar["current"]:
            cur = dict(nar["current"])
            cur["age"] = round(now - cur["seen"], 1)
            cur["stable_for"] = round(now - nar["last_change"], 1)
        return {
            "camera": {"ok": cam["frame"] is not None and fresh, "w": cam["w"], "h": cam["h"],
                        "fps": round(len(times) / 2.0, 1), "frames": cam["seq"], "error": cam["error"]},
            "narrator": {"model": MODEL, "cycle": CYCLE, "busy": nar["busy"], "error": nar["error"],
                          "last_latency": nar["last_latency"], "calls": nar["calls"],
                          "current": cur, "history": [dict(h) for h in nar["history"][:14]]},
            "ts": now,
        }


# -------------------------------------------------------------------- UI -----

HTML = r"""<!doctype html>
<html lang="es">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Klara · Narrador en vivo</title>
<style>
  :root { color-scheme: dark; --bg:#0f172a; --card:#1e293b; --line:rgba(148,163,184,.28);
    --fg:#f8fafc; --muted:rgba(226,232,240,.66); --mint:#06b6d4; --red:#ff6b6b; }
  * { box-sizing:border-box; }
  html,body { margin:0; min-height:100%; background:
    radial-gradient(90% 60% at 20% -10%, rgba(70,130,110,.14), transparent 60%),
    radial-gradient(70% 50% at 110% 10%, rgba(120,90,200,.12), transparent 60%), var(--bg);
    color:var(--fg); font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text","Helvetica Neue",Arial,sans-serif; }
  .wrap { max-width:1280px; margin:0 auto; padding:22px 22px 18px; display:flex; flex-direction:column; gap:16px; min-height:100vh; }
  header { display:flex; align-items:flex-end; justify-content:space-between; gap:16px; flex-wrap:wrap; }
  .kicker { display:flex; align-items:center; gap:8px; font-size:11px; font-weight:700; letter-spacing:.18em; color:var(--mint); text-transform:uppercase; }
  .dot { width:8px; height:8px; border-radius:50%; background:var(--red); box-shadow:0 0 0 0 rgba(255,69,58,.6); animation:pulse 1.6s ease-out infinite; }
  @keyframes pulse { 0%{box-shadow:0 0 0 0 rgba(255,69,58,.55)} 70%{box-shadow:0 0 0 8px rgba(255,69,58,0)} 100%{box-shadow:0 0 0 0 rgba(255,69,58,0)} }
  h1 { margin:8px 0 0; font-size:clamp(19px, 2.2vw, 26px); font-weight:650; letter-spacing:-.01em; line-height:1.2; }
  .chips { display:flex; gap:8px; flex-wrap:wrap; }
  .chip { font-size:11.5px; padding:6px 10px; border:1px solid var(--line); border-radius:999px; color:var(--muted); background:rgba(255,255,255,.03); white-space:nowrap; }
  .chip.acc { color:var(--mint); border-color:rgba(155,231,196,.28); background:rgba(155,231,196,.07); }
  main { display:grid; grid-template-columns:minmax(0, 1.45fr) minmax(280px, 1fr); gap:16px; align-items:stretch; }
  @media (max-width: 720px) { main { grid-template-columns:1fr; } }
  @media (max-width: 720px) { .wrap { padding:16px 16px 14px; gap:12px; } h1 { font-size:18px; } }
  .stage { position:relative; width:100%; align-self:start; aspect-ratio:16/9; border-radius:18px; overflow:hidden; background:#000;
    box-shadow:0 0 0 1px var(--line), 0 26px 70px rgba(0,0,0,.55); }
  .stage img { position:absolute; inset:0; width:100%; height:100%; object-fit:cover; display:block; }
  .hud { position:absolute; left:0; right:0; display:flex; align-items:center; justify-content:space-between; padding:12px 15px; z-index:2; gap:10px; }
  .hud.top { top:0; background:linear-gradient(180deg, rgba(0,0,0,.55), transparent); }
  .hud.bottom { bottom:0; background:linear-gradient(0deg, rgba(0,0,0,.55), transparent); font-size:12px; }
  .hud .l, .hud .r { display:flex; align-items:center; gap:9px; min-width:0; }
  .live { font-size:11px; font-weight:700; letter-spacing:.15em; text-transform:uppercase; }
  .sep { width:1px; height:13px; background:rgba(255,255,255,.25); }
  .dim { color:rgba(235,237,242,.68); font-size:12px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
  .mono { font-family:ui-monospace,"SF Mono",Menlo,Consolas,monospace; font-variant-numeric:tabular-nums; }
  .corner { position:absolute; width:16px; height:16px; border:1.5px solid rgba(255,255,255,.42); z-index:2; pointer-events:none; }
  .c1 { top:46px; left:15px; border-right:0; border-bottom:0; } .c2 { top:46px; right:15px; border-left:0; border-bottom:0; }
  .c3 { bottom:46px; left:15px; border-right:0; border-top:0; } .c4 { bottom:46px; right:15px; border-left:0; border-top:0; }
  .cover { position:absolute; inset:0; z-index:3; display:flex; flex-direction:column; gap:10px; align-items:center; justify-content:center;
    background:radial-gradient(120% 120% at 50% 40%, #1e293b 0%, #0f172a 70%); color:rgba(226,232,240,.72); font-size:13px;
    transition:opacity .35s ease; text-align:center; padding:0 24px; }
  .cover.hide { opacity:0; pointer-events:none; }
  .spinner { width:22px; height:22px; border-radius:50%; border:2px solid rgba(255,255,255,.18); border-top-color:#fff; animation:spin 1s linear infinite; }
  @keyframes spin { to { transform:rotate(360deg); } }
  .panel { background:linear-gradient(180deg, rgba(255,255,255,.035), rgba(255,255,255,0)), var(--card);
    border:1px solid var(--line); border-radius:18px; padding:20px 20px 16px; display:flex; flex-direction:column; gap:12px; min-height:100%; }
  .label { font-size:10.5px; font-weight:700; letter-spacing:.18em; text-transform:uppercase; color:var(--muted); }
  .nowHead, .histHead { display:flex; align-items:baseline; justify-content:space-between; gap:10px; }
  .nowHead .label { color:var(--mint); }
  .ts { font-size:11.5px; color:var(--muted); }
  .nowText { font-size:clamp(17px, 1.6vw, 23px); font-weight:560; line-height:1.36; letter-spacing:-.005em; text-wrap:pretty; min-height:3.9em; }
  .nowText .placeholder { color:var(--muted); font-weight:450; font-size:15px; }
  .nowText.swap { animation:swapIn .45s cubic-bezier(.2,.7,.2,1); }
  @keyframes swapIn { 0%{ opacity:0; transform:translateY(5px); filter:blur(3px); } 100%{ opacity:1; transform:none; filter:none; } }
  .nowMeta { font-size:11.5px; color:var(--muted); display:flex; align-items:center; gap:8px; flex-wrap:wrap; min-height:1.4em; }
  .nowMeta .err { color:#ff8a80; }
  .think { display:inline-flex; align-items:center; gap:6px; color:var(--mint); }
  .think i { width:6px; height:6px; border-radius:50%; background:var(--mint); animation:blink 1.1s ease-in-out infinite; }
  .think i:nth-child(2){ animation-delay:.18s; } .think i:nth-child(3){ animation-delay:.36s; }
  @keyframes blink { 0%,100%{ opacity:.25 } 50%{ opacity:1 } }
  .rule { height:1px; background:var(--line); margin:4px 0 2px; }
  ol.history { list-style:none; margin:0; padding:0 4px 0 0; display:flex; flex-direction:column; gap:11px; overflow-y:auto; max-height:36vh; scrollbar-width:thin; scrollbar-color:rgba(255,255,255,.14) transparent; }
  ol.history li { display:grid; grid-template-columns:44px 1fr; gap:10px; align-items:start; animation:fadeIn .3s ease; }
  @keyframes fadeIn { from{opacity:0} to{opacity:1} }
  ol.history .t { font-size:11px; color:var(--muted); padding-top:2px; }
  ol.history .x { font-size:13px; line-height:1.45; color:rgba(242,243,246,.82); }
  .empty { color:var(--muted); font-size:12.5px; padding:6px 0; }
  footer { display:flex; gap:8px 14px; flex-wrap:wrap; font-size:11px; color:var(--muted); padding-top:2px; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <div class="kicker"><span class="dot"></span> Klara · narrador en vivo</div>
      <h1>Lo que ven tus gafas, contado en tiempo real</h1>
    </div>
    <div class="chips">
      <span class="chip acc" id="chipModel">—</span>
      <span class="chip" id="chipCycle">—</span>
      <span class="chip" id="chipLive">en vivo</span>
    </div>
  </header>
  <main>
    <section class="stage">
      <img id="cam" alt="Vista en vivo de las gafas" src="/stream">
      <div class="hud top">
        <div class="l"><span class="dot"></span><span class="live">En vivo</span><span class="sep"></span><span class="dim">Cámara USB</span></div>
        <div class="r"><span class="mono" id="clock" style="font-size:13.5px">--:--:--</span></div>
      </div>
      <div class="hud bottom">
        <div class="l"><span class="dim mono" id="camMeta">—</span></div>
        <div class="r"><span class="dim">Klara · guía por voz</span></div>
      </div>
      <i class="corner c1"></i><i class="corner c2"></i><i class="corner c3"></i><i class="corner c4"></i>
      <div class="cover" id="cover"><div class="spinner"></div><div id="coverText">Conectando cámara…</div></div>
    </section>
    <aside class="panel">
      <div class="nowHead"><span class="label">Ahora</span><span class="ts mono" id="nowTs">—</span></div>
      <div class="nowText" id="nowText"><span class="placeholder">Esperando la primera descripción…</span></div>
      <div class="nowMeta" id="nowMeta"></div>
      <div class="rule"></div>
      <div class="histHead"><span class="label">Antes</span><span class="ts" id="histCount"></span></div>
      <ol class="history" id="history"><li class="empty">Aquí irán apareciendo los cambios de escena.</li></ol>
    </aside>
  </main>
  <footer>
    <span>Cámara USB · <span id="footCam">—</span></span>
    <span>Modelo: <span id="footModel">—</span></span>
    <span>Latencia: <span id="footLat">—</span></span>
  </footer>
</div>
<script>
  const $ = id => document.getElementById(id);
  const cam = $('cam'), cover = $('cover'), coverText = $('coverText');
  const pad = n => String(n).padStart(2, '0');
  const hhmmss = d => pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
  let stalled = 0, hadFrame = false, lastId = null, lastHistorySig = '';
  setInterval(() => { $('clock').textContent = hhmmss(new Date()); }, 250);

  function setNow(item, n) {
    if (!item) return;
    const box = $('nowText');
    if (lastId !== item.id) {
      box.innerHTML = '';
      box.textContent = item.text;
      box.classList.remove('swap'); void box.offsetWidth; box.classList.add('swap');
      lastId = item.id;
    }
    const t = new Date(item.ts * 1000);
    $('nowTs').textContent = hhmmss(t);
  }

  function renderHistory(items, currentId) {
    const list = items.filter(i => i.id !== currentId);
    const sig = list.map(i => i.id).join(',');
    if (sig === lastHistorySig) return;
    lastHistorySig = sig;
    const ol = $('history');
    ol.innerHTML = '';
    if (!list.length) { ol.innerHTML = '<li class="empty">Aquí irán apareciendo los cambios de escena.</li>'; }
    list.slice(0, 12).forEach(i => {
      const li = document.createElement('li');
      const t = document.createElement('span'); t.className = 't mono'; t.textContent = hhmmss(new Date(i.ts * 1000));
      const x = document.createElement('span'); x.className = 'x'; x.textContent = i.text;
      li.appendChild(t); li.appendChild(x); ol.appendChild(li);
    });
    $('histCount').textContent = list.length ? list.length + ' escena' + (list.length === 1 ? '' : 's') : '';
  }

  async function poll() {
    try {
      const r = await fetch('/api/state', {cache: 'no-store'});
      const s = await r.json();
      const c = s.camera, n = s.narrator;
      $('chipModel').textContent = n.model.split('/').pop();
      $('chipCycle').textContent = 'cada ' + (n.cycle >= 1 ? n.cycle.toFixed(1).replace('.0','') : n.cycle) + ' s';
      $('footModel').textContent = n.model;
      $('camMeta').textContent = (c.w || '—') + '×' + (c.h || '—') + ' · ' + c.fps + ' fps';
      $('footCam').textContent = c.fps + ' fps · ' + c.w + '×' + c.h;
      if (n.last_latency) $('footLat').textContent = n.last_latency.toFixed(2) + ' s';
      if (c.ok && c.fps > 0) {
        stalled = 0; hadFrame = true; cover.classList.add('hide');
      } else {
        stalled++;
        if (!hadFrame || stalled >= 3) { cover.classList.remove('hide'); coverText.textContent = c.error || (stalled >= 3 ? 'Señal detenida · reconectando…' : 'Conectando cámara…'); }
        if (stalled >= 8) { stalled = 3; cam.src = '/stream?t=' + Date.now(); }
      }
      if (n.current) setNow(n.current, n);
      // meta line
      let meta = '';
      if (n.error) meta += '<span class="err">' + n.error.replace(/</g,'&lt;').slice(0,140) + '</span>';
      else if (n.busy) meta += '<span class="think"><i></i><i></i><i></i> mirando…</span>';
      else meta += 'hace ' + (n.current ? n.current.age.toFixed(1).replace('.0','') : '—') + ' s';
      if (n.current && n.current.stable_for >= 3) meta += ' · <span>escena estable ' + Math.round(n.current.stable_for) + ' s</span>';
      if (n.current && n.current.latency) meta += ' · respondió en ' + n.current.latency.toFixed(2) + ' s';
      $('nowMeta').innerHTML = meta;
      renderHistory(n.history || [], n.current ? n.current.id : null);
    } catch (e) {
      cover.classList.remove('hide'); coverText.textContent = 'Sin conexión con el servidor';
    }
  }
  setInterval(poll, 900); poll();
  cam.addEventListener('error', () => {
    hadFrame = false; cover.classList.remove('hide'); coverText.textContent = 'Reconectando…';
    setTimeout(() => { cam.src = '/stream?t=' + Date.now(); }, 1200);
  });
</script>
</body>
</html>
"""


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def _send(self, body, ctype, status=200):
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in ("/", "/index.html"):
            self._send(HTML.encode("utf-8"), "text/html; charset=utf-8")
            return
        if path == "/api/state":
            self._send(json.dumps(snapshot()).encode(), "application/json")
            return
        if path == "/frame.jpg":
            with cond:
                frame = cam["frame"]
            if frame is None:
                self.send_error(503, "No frame yet")
                return
            self._send(frame, "image/jpeg")
            return
        if path == "/stream":
            self.send_response(200)
            self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
            self.send_header("Cache-Control", "no-store, no-cache, must-revalidate")
            self.send_header("Pragma", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            last = -1
            try:
                while True:
                    with cond:
                        while cam["seq"] == last:
                            if not cond.wait(timeout=5):
                                break
                        frame = cam["frame"]
                        last = cam["seq"]
                    if frame is None:
                        time.sleep(0.1)
                        continue
                    head = (b"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + str(len(frame)).encode() + b"\r\n\r\n")
                    self.wfile.write(head + frame + b"\r\n")
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            return
        self.send_error(404)


def _stop(*_):
    for p in list(children):
        try:
            p.terminate()
        except Exception:
            pass
    os._exit(0)


def main():
    signal.signal(signal.SIGTERM, _stop)
    signal.signal(signal.SIGINT, _stop)
    threading.Thread(target=reader_loop, daemon=True).start()
    threading.Thread(target=watchdog, daemon=True).start()
    threading.Thread(target=narrator_loop, daemon=True).start()
    port = int(os.environ.get("NARRATOR_PORT", "8787"))
    try:
        srv = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    except OSError:
        srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    srv.daemon_threads = True
    port = srv.server_address[1]
    with open(PORT_FILE, "w") as f:
        f.write(str(port))
    log(f"narrator ready at http://127.0.0.1:{port}/ (model={MODEL}, cycle={CYCLE}s)")
    srv.serve_forever()


if __name__ == "__main__":
    main()
