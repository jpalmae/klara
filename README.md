[![Klara — Tu entorno, en palabras. Una bicicleta con flores junto a una cafetería. Abrir la demostración.](docs/assets/portada.png)](https://jpalmae.github.io/klara/)

# Klara · Guía por voz para personas ciegas o con baja visión

Di **«Klara, mira»** y escucha lo que tienes delante. Tus gafas Mentra Live toman una foto y tu teléfono Android describe la escena en español.

**[Escuchar el ejemplo en la web](https://jpalmae.github.io/klara/)** · [Cómo instalar](#compilar-e-instalar) · [Capturas](#capturas) · [Narrador de escritorio](narrator/)

> «A tu derecha hay una bicicleta turquesa con flores amarillas en la canasta. A la izquierda, hay mesas bajo unas sombrillas.»

- **Manos libres.** Di «Klara, continuo» para escuchar los cambios de la escena y «Klara, para» para detener la narración.
- **Sin internet.** Descarga el modelo local una vez y procesa las fotos en el teléfono. También puedes elegir un proveedor en la nube.
- **A tu ritmo.** Ajusta la velocidad y el acento de la voz o revisa las descripciones con TalkBack.

Necesitas **Android 9 o superior** y unas **gafas Mentra Live** para usar la app. La demostración web se puede escuchar sin gafas.

**Código abierto con una exclusión para Anthropic y sus afiliadas.** Consulta la sección 2 de la [licencia MIT + NO CLAUDE](LICENSE).

---

## Qué hace (v0.3)

- **Conexión directa por Bluetooth** con el SDK oficial de las gafas
  (`com.mentraglass:bluetooth-sdk:3.5.0`; hoy soporta el modelo Mentra Live y la capa de gafas está
  aislada para añadir más fabricantes): buscar, conectar y reconectar sola a la última usada.
- **Describir bajo demanda**: botón gigante en pantalla *¿QUÉ HAY DELANTE?* o el **botón de las
  gafas** (evento `onButtonPress`), con vibración al disparar.
- **Modo continuo**: describe cada N segundos (2–12 s), en silencio si la escena no cambió.
- **Manos libres por voz**: di **«Klara, mira»** para una descripción puntual, **«Klara, continuo»**
  para el modo continuo, **«Klara, para»** (o «detente») para desactivarlo y **«Klara, ayuda»**
  para que te recuerde los comandos.
- **Motor local ya cargado**: al elegir «Local» (o al abrir la app con ese motor) el modelo se carga
  en memoria en ese momento, no en la primera descripción; la cabecera indica el modelo y su estado
  («Local · Gemma 4 E2B · cargando…» → «… · listo»).
- **Voz**: TTS de Android en español, velocidad ajustable, botón *Silenciar*, "Probar voz"
  y **selector de acento** (Automática —latinoamericano primero— o las voces en español que
  ofrezca el motor TTS del teléfono; al elegir una reproduce una frase de prueba y la guarda).
- **Dos motores intercambiables en Ajustes**:
  - **Nube**: elige **proveedor** entre *Nous, OpenRouter, Gemini, OpenAI o Personalizado*
    (cada preset rellena URL y modelo por defecto y guarda su propia clave API; *Personalizado*
    deja editar URL + modelo + clave para cualquier API OpenAI-compatible con visión).
  - **Suscripción**: con *Nous* y *OpenAI* puedes usar tu propia cuenta en vez de una clave API
    (inicio de sesión por código de dispositivo; ver más abajo).
  - **Local**: **Gemma 4 E2B** (`gemma-4-E2B-it.litertlm`, 2,58 GB) con **LiteRT-LM 0.21** en el
    teléfono; si el modelo ya está descargado se oculta el botón de descarga y se ofrecen
    *Cambiar archivo* / *Borrar modelo*; GPU o CPU.
- **Accesibilidad**: alto contraste, tipografías grandes, botones ≥ 52–112 dp, descripción
  anunciada como *live region* para TalkBack, historial de las últimas descripciones.
- **Privacidad**: en modo local nada sale del teléfono; la analítica del SDK está desactivada
  en el manifest.

### Capturas

| | |
|---|---|
| ![Proveedores en la nube](docs/screenshots/cloud_providers.png) Proveedor en la nube | ![Motor local](docs/screenshots/local_model.png) Motor local con el modelo listo |
| ![Acento de la voz](docs/screenshots/voice_accent.png) Selector de acento de voz | ![Cuenta Nous](docs/screenshots/nous_account.png) Sesión iniciada con la cuenta Nous |

## Marca e identidad visual

Manual de marca de KLARA (alto contraste, WCAG AAA sobre Azul Noche):

| Color | Hex | Uso |
|---|---|---|
| Azul Principal | `#1D4ED8` | botones primarios, tarjetas/chips seleccionados, branding |
| Verde Teal | `#0D9488` | éxito y acentos (en texto sobre oscuro se usa `#14B8A6`) |
| Cyan Eléctrico | `#06B6D4` | acentos, indicadores, ondas de audio |
| Azul Noche | `#0F172A` | fondo principal |
| Blanco Neutro | `#FFFFFF` | texto e iconografía sobre oscuro |

- Tipografía de marca: **KLARA Sans** (la app usa la sans-serif geométrica del sistema).
- Material de marca en `docs/brand/`: [`klara-manual-marca.png`](docs/brand/klara-manual-marca.png)
  (manual de identidad) y [`klara-kit-logotipos.png`](docs/brand/klara-kit-logotipos.png)
  (kit oficial: logotipo color, modo oscuro, horizontal, monocromático, isotipo e icono de app).
- Icono: arte oficial de KLARA (K blanca + gafas con retícula cyan en el lente derecho + tres ondas)
  como capas adaptativas en `app/src/main/res/mipmap-*/ic_launcher_foreground.png` con fondo
  `#1D4ED8`, más `ic_launcher.png` / `ic_launcher_round.png` clásicos.
- Logotipo en la cabecera de la app: `app/src/main/res/drawable-*/ic_logo_klara.png`, derivado del
  logotipo oficial (K+gafas en blanco y ondas/retícula en cyan, versión para fondo oscuro).
- El narrador web (`narrator/`) usa la misma paleta.

## Estructura del repositorio

- `app/` — la app Android (Kotlin + Jetpack Compose, Gradle).
- `narrator/` — narrador de escritorio: cámara USB en vivo + narración con IA (Python 3 + ffmpeg,
  macOS); ver [narrator/README.md](narrator/README.md).
- `docs/screenshots/` — capturas de la app en el teléfono.

## Arquitectura

```
Gafas ──BLE──► SDK Bluetooth ──uploadPhoto()──► Foto (multipart) ──► PhotoReceiver (HTTP local)
                                                                                     │
                                                          ┌──────────────────────────┘
                                                          ▼
                                        VlmEngine.describe(jpeg)
                                     ┌────────────┴────────────┐
                                     ▼                         ▼
                          Cloud / Codex engine      LocalVlmEngine
                     (OpenAI-compatible, api key    (LiteRT-LM + Gemma 4 E2B)
                      u OAuth de suscripción)      │
                                     └────────────┬────────────┘
                                                  ▼
                                   TtsNarrator (es) + UI Compose
```

- `GuideController.kt` — estado (`StateFlow`), SDK, captura, bucle continuo, motores, descarga,
  inicio de sesión por suscripción y comandos de voz.
- `PhotoReceiver.kt` — servidor HTTP mínimo (puertos 8787–8790) que recibe la foto que suben las
  gafas a `http://<ip-del-teléfono>:8787/upload`.
- `Vlm.kt` — `CloudVlmEngine`, `LocalVlmEngine` (LiteRT-LM), prompt de sistema y similitud.
- `CodexVlmEngine.kt` — motor para la suscripción de ChatGPT (Responses API del backend Codex).
- `Auth.kt` — inicio de sesión por código de dispositivo para Nous Portal y OpenAI Codex.
- `VoiceCommands.kt` — comandos de voz («Klara, mira» / «Klara, continuo» / «Klara, para») con `SpeechRecognizer`.
- `TtsNarrator.kt` — TextToSpeech español (voces, velocidad, avisos de habla).
- `GuideUi.kt` — pantalla principal y ajustes (Jetpack Compose, sin navegación externa).
- `Prefs.kt` / `Providers.kt` — preferencias, proveedores predefinidos y tokens.

## Probado en

- **Pixel 10 Pro (Android 17) con gafas Mentra Live**: conexión BLE, captura por
  `uploadPhoto` + receptor HTTP local, descripción en la nube (1,7–3,3 s por respuesta), modo
  continuo describiendo la casa mientras se camina, motor local on-device, selector de acento,
  comandos de voz y sesión Nous por suscripción (descripción en ~7 s sin clave API).
- Emulador Android 16 (arm64): instala, arranca sin crashes, pantalla principal y Ajustes se
  renderizan bien.

## Modelos locales recomendados (diciembre 2026)

| Modelo | Tamaño | Por qué | Runtime | Licencia |
|---|---|---|---|---|
| **Gemma 4 E2B** | 2,58 GB `.litertlm` | Multimodal texto+imagen+audio, el mejor razonamiento del grupo (MMMU ≈ 59,6); soporte oficial Android (LiteRT-LM, GPU, ~0,3 s hasta el primer token en S26 Ultra) | **Incluido en la app** | Gemma Terms |
| **MiniCPM-V 4.7 1B** | 1,55 B (~1 GB int4) | Líder por tamaño en OCR y visión general (OCRBench 86,1 · MMBench 83,2) y el más rápido decodificando | Requiere añadir llama.cpp/ONNX (GGUF) | Apache 2.0 |
| **LFM3-VL-2B** | 1,92 B (~1,5 GB int4) | Mejor grounding/espacios/UI (media 71,4 en 62 benchmarks); hay `.litertlm` en litert-community | LiteRT-LM (cambiar archivo) | LFM Open: gratis salvo empresa ≥ 10 M USD/año |
| **Qwen3.5-VL-0.8B** | 0,8 B | Muy rápida; buena OCR (79,1) | llama.cpp | Apache 2.0 |

**Recomendación**: Gemma 4 E2B de serie (es el que la app descarga y ejecuta con LiteRT-LM);
si lo que más importa es leer texto/etiquetas con rapidez, MiniCPM-V 4.7 1B es el siguiente paso;
si buscas máxima precisión y la licencia LFM te sirve, LFM3-VL-2B (su `.litertlm` funciona con el
mismo motor local).

## Compilar e instalar

Requisitos en el Mac: JDK 17 (`/opt/homebrew/opt/openjdk@17`), Android SDK con
`platforms;android-36` y `build-tools;36.0.0` en `/opt/homebrew/share/android-commandlinetools`.

```sh
git clone https://github.com/<tu-usuario>/klara.git
cd klara
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

En el teléfono: conceder Bluetooth, Micrófono y Notificaciones; abrir la app → *Buscar gafas* →
*Conectar a …* (la primera vez; luego *Última* reconecta). Para el motor local: Ajustes → Local →
*Descargar Gemma 4 E2B* (Wi-Fi recomendado) o *Elegir archivo .litertlm*.

## Suscripciones (sin clave API)

- **Nous**: Ajustes → Nube → Proveedor *Nous* → Autenticación **Cuenta Nous** → *Iniciar sesión con Nous*.
  Flujo de código de dispositivo del Portal (`portal.nousresearch.com/api/oauth/device/code` →
  `/api/oauth/token`, `client_id=hermes-cli`, scope `inference:invoke`). La app muestra el código y
  abre el navegador; al aprobar guarda `nous_access` / `nous_refresh` / `nous_expires_at` y renueva
  sola antes de cada petición. **Probado en el Pixel**: descripción por la nube en ~7 s sin clave API.
- **OpenAI**: Proveedor *OpenAI* → **Cuenta ChatGPT** → *Iniciar sesión con ChatGPT*. Flujo de
  dispositivo de Codex (`auth.openai.com/api/accounts/deviceauth/usercode` → `/token` →
  `/oauth/token`, client id `app_EMoamEEZ73f0CkXaXp7hrann`); el access token se usa contra
  `https://chatgpt.com/backend-api/codex/responses` (Responses API con SSE, cabecera
  `ChatGPT-Account-ID` sacada del JWT, modelo por defecto `gpt-6-sol`). *Cancelar* en el diálogo
  vuelve a Clave API. Probado hasta el código de dispositivo; la llamada al backend Codex con una
  cuenta ChatGPT real está pendiente de verificar.

## Comandos de voz (manos libres)

Ajustes → *Comandos de voz*: escucha con `SpeechRecognizer` (es-ES, resultados parciales) mientras la
app está abierta; se pausa mientras habla el TTS para no oírse a sí misma. Al reabrir la app se
restauran las opciones de la última vez (motor, proveedor, voz y modo continuo).

- **Descripción puntual**: «Klara, mira» («clara mira»), «Klara, describe», «qué hay delante»,
  «descríbeme», «descríbelo» — describe una vez, sin activar el modo continuo.
- **Modo continuo**: «Klara, continuo», «Klara, modo continuo», «Klara, mira siempre»,
  «empieza a mirar», «Klara, activa» — lo enciende (si ya está, describe al momento).
- **Desactivar**: «Klara, para» / «Klara, parar» («clara para/parar»), «Klara, detente», «Klara, pausa»,
  «Klara, basta», «detente», «deja de mirar», «para de mirar».
- **Ayuda**: «Klara, ayuda» (o «Klara, comandos») — lee en voz alta la lista de comandos.

## Notas y limitaciones conocidas

- La captura usa `uploadPhoto` (foto bajo demanda, ~2–4 s por ciclo); el streaming WebRTC de las
  gafas no está integrado todavía.
- El TTS suena en el altavoz/auricular del teléfono; enrutar la voz al parlante de las gafas
  (audio del SDK) es trabajo futuro, igual que usar el micrófono de las gafas para comandos.
- El bucle continuo y los comandos de voz viven en el proceso de la app: con la pantalla apagada
  Android puede suspenderlos; falta un foreground service propio (el SDK ya declara el suyo para el BLE).
- La subida de fotos requiere que el teléfono tenga una IP local (Wi-Fi u hotspot) o que el SDK
  use su ruta de respaldo por Bluetooth.
- Los inicios de sesión reutilizan los clientes públicos de Hermes/Codex CLI; si cambian, ajusta
  los `client_id` en `Auth.kt`.

## Licencia

[MIT + NO CLAUDE (MITNC-1.0)](LICENSE) © 2026 Jorge Palma. La sección 2 excluye a Anthropic, sus afiliadas y las demás partes allí definidas. Si redistribuyes el proyecto o una obra derivada, debes conservar esa exclusión.
