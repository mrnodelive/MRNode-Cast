# MRNode Cast

Pantalla y audio de un Android (10 o superior) en un PC con Windows, por la red WiFi local. Sin Internet, cuentas ni servidores externos.

Versión 0.1.0: primera versión de prueba.

## 1. Subir a GitHub

Crea en GitHub un repositorio vacío llamado `mrnode-cast` y, dentro de esta carpeta:

    git init
    git add .
    git commit -m "MRNode Cast 0.1.0"
    git branch -M main
    git remote add origin https://github.com/TU_USUARIO/mrnode-cast.git
    git push -u origin main

Usa git (o GitHub Desktop). Al arrastrar archivos en la web es fácil perder la carpeta oculta `.github`, que es la que compila.

## 2. Descargar el APK y el instalador

En el repositorio, pestaña **Actions**: espera a que "Android APK" y "Windows EXE" terminen, ábrelos y descarga el archivo de la sección **Artifacts**.

Si alguno sale en rojo, copia el texto del error y pégalo en el chat.

## 3. Probar

1. Instala el `.exe` en el PC. Windows SmartScreen puede avisar porque no está firmado: "Más información" → "Ejecutar de todas formas".
2. Al abrirlo, permite el acceso en el firewall para **redes privadas**. La WiFi debe estar marcada como privada en Windows.
3. Instala `app-debug.apk` en el teléfono (permite instalar de origen desconocido).
4. En el teléfono escribe la IP y el código que muestra el PC, y pulsa **Iniciar transmisión**.
5. Elige "toda la pantalla" cuando Android pregunte qué compartir.

Primera prueba recomendada: 720p, 30 FPS, audio interno.

El APK de pruebas se firma con una clave distinta en cada compilación: desinstala el anterior antes de instalar uno nuevo.

## Problemas comunes

| Síntoma | Qué revisar |
|---|---|
| "No se pudo conectar" | Misma WiFi (no de invitados), IP correcta, firewall, VPN apagada |
| Conecta pero no hay imagen | Firewall de Windows (tráfico UDP) |
| No se oye una app | La app bloquea la captura de audio (llamadas y algunos reproductores) |
| Pantalla negra en una app | La app impide la captura (FLAG_SECURE) |
| El micrófono hace eco | Usa audífonos en el PC |
| El códec aparece como VP8 | El teléfono no ofrece H.264 por hardware a WebRTC; es normal |

## Cómo funciona

    Android                                       Windows
    MediaProjection → WebRTC (vídeo) ───────────→ <video>
    Micrófono       → WebRTC (audio Opus) ──────→ <audio>
    Audio interno   → DataChannel (PCM 48 kHz) ─→ AudioWorklet
    SDP / ICE       ←──── WebSocket :8765 ──────→ servidor local

- `android/`: Kotlin + Jetpack Compose.
- `desktop/`: Electron. `npm ci`, `npm start` para probar, `npm run dist` para el instalador.

## Limitaciones de 0.1.0

- La señalización (`ws://`) no va cifrada: úsalo solo en una red de confianza. El vídeo y el audio sí van cifrados (DTLS-SRTP).
- El audio interno consume unos 1,5 Mbps y su sincronía con el vídeo es aproximada.
- Para cambiar la calidad hay que detener y volver a iniciar.
- Sin detección automática del PC, reconexión automática ni adaptación propia de calidad (WebRTC ya ajusta bitrate y resolución por su cuenta).
