# Klara Narrador (escritorio)

App local que muestra el video en vivo de la cámara USB de las gafas y lo va
describiendo en tiempo real con un modelo de visión (español). Es el hermano
"escritorio" de la app Android de este repositorio.

## Cómo corre

```sh
cd narrator
python3 klara_narrator.py
```

- Lee la cámara UVC de las gafas con `ffmpeg` (avfoundation) a 12 fps. El nombre
  del dispositivo se busca por `NARRATOR_CAMERA` (por defecto `Mentra Camera`,
  el nombre UVC de las Mentra Live; cámbialo para otras cámaras).
- Cada ~2.8 s manda el último frame (512 px de ancho) al modelo
  `google/gemini-3.5-flash-lite` vía la Inference API de Nous
  (token OAuth de `~/.hermes/auth.json`, de Hermes Agent; si usas otra cuenta,
  ajusta `AUTH_FILE` y el proveedor en el script).
- Sirve la UI en `http://127.0.0.1:8787/` (puerto fijo; `NARRATOR_PORT` lo
  cambia; si está ocupado cae a un puerto libre y lo escribe en
  `klara_narrator.port`).

Variables opcionales: `NARRATOR_MODEL`, `NARRATOR_CYCLE` (segundos), `NARRATOR_CAMERA`.

Requisitos: macOS con `ffmpeg` (por defecto busca en `~/.hermes/tools/ffmpeg-*/ffmpeg`;
ajusta `FFMPEG` a tu ruta si hace falta), gafas conectadas por USB
(aparecen como cámara UVC) y Python 3 (solo biblioteca estándar).

## Endpoints

- `/` — UI (video + panel "Ahora" + historial "Antes")
- `/stream` — stream MJPEG
- `/frame.jpg` — último frame JPEG (960×540)
- `/api/state` — JSON con estado de cámara y narrador

## Notas / trampas conocidas

- La cámara UVC tarda varios segundos en entregar el primer frame y a veces
  el primer arranque de ffmpeg no entrega nada: hay un watchdog que relanza
  ffmpeg si pasan >3 s sin frames (con 15 s de gracia para el arranque).
- Los primeros frames salen negros: se descartan si el JPEG reescalado pesa
  < 5 KB (`describe()` devuelve `None`).
- El token OAuth de Nous caduca (~1 h); el script lo relee de auth.json en
  cada llamada. Si Hermes lo renueva, la app lo toma solo; si no, la UI
  muestra el error HTTP 401.
- No abrir la cámara con otro programa a la vez (ffmpeg/QuickTime/Zoom).
- Al matar el proceso, el ffmpeg hijo puede quedar vivo: `pkill -f "avfoundation -framerate"`.
