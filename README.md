<p align="center"><img src="desktop/build/icon.png" width="160" alt="Logo de MRNode"></p>

# MRNode Cast

Creado por **Sebas Herrera**.

**La pantalla y el sonido de tu Android, en tu PC, por WiFi.**

Sin cables, sin cuentas y sin Internet: solo necesitas que el celular y el computador estén en la misma red WiFi.

### [⬇ Descargar](../../releases)

> Primera versión de prueba (0.2.0). Puede tener fallos.

## Qué puedes hacer

- Ver la pantalla del celular en el PC, también en pantalla completa.
- Escuchar el audio del celular, tu micrófono o ambos, con volumen separado.
- Elegir la calidad: 480p, 720p, 1080p o nativa, de 30 a 144 FPS (según el teléfono).
- Modos Equilibrado, Juegos y Nitidez.
- Conexión por USB para más calidad y fluidez.
- Pausar o detener la transmisión desde el celular.
- Ver en el PC los FPS, el bitrate y el estado de la red.

## Modo USB (para jugar)

Más fluido que por WiFi y sin instalar nada en el celular.

1. En el celular activa **Opciones de desarrollador** (toca 7 veces "Número de compilación") y luego **Depuración USB**.
2. Conecta el cable USB.
3. En el PC abre **Conexión por USB**, elige la calidad y pulsa **Conectar por USB**.
4. Acepta en el celular el permiso de depuración.

El video se abre en otra ventana (Alt+F para pantalla completa). El audio requiere Android 11 o superior. Los FPS reales dependen del teléfono. Desactiva la depuración USB cuando no la uses.

El modo USB usa [scrcpy](https://github.com/Genymobile/scrcpy) de Genymobile (licencia Apache 2.0).

## Qué necesitas

| Celular | Computador |
|---|---|
| Android 10 o superior | Windows 10 u 11 de 64 bits |

## Instalación

**En el PC**
1. Descarga el archivo `.exe` y ábrelo.
2. Si Windows muestra una advertencia, es porque el instalador no está firmado. Si lo descargaste de esta página, pulsa **Más información → Ejecutar de todas formas**.
3. Cuando el firewall pregunte, permite el acceso en **redes privadas**.

**En el celular**
1. Descarga el archivo `.apk` y ábrelo.
2. Android te pedirá permiso para instalar aplicaciones de origen desconocido. Acéptalo para esta instalación.

## Cómo usarlo

1. Conecta el celular y el PC a la **misma red WiFi**.
2. Abre MRNode Cast en el PC. Verás una **dirección IP** y un **código de 6 dígitos**.
3. Abre MRNode Cast en el celular y escribe esa IP y ese código.
4. Elige la calidad y el audio. Para empezar: **720p, 30 FPS, audio Interno**.
5. Pulsa **Iniciar transmisión**, acepta los permisos y elige compartir **toda la pantalla**.

El código cambia después de cada sesión. Para cambiar la calidad, detén la transmisión y vuelve a iniciarla.

## Si algo no funciona

| Problema | Solución |
|---|---|
| No conecta | Misma WiFi (no la de invitados), IP y código correctos, VPN apagada |
| El PC muestra varias IP | Usa la de la red WiFi o Ethernet |
| Conecta pero no se ve | Permite MRNode Cast en el firewall de Windows |
| Va lento o se corta | Baja a 720p y 30 FPS; usa WiFi de 5 GHz |
| Una app no suena | Algunas apps no permiten capturar su audio |
| Una app se ve en negro | Algunas apps bloquean la captura de pantalla |
| Se oye eco | Usa audífonos |

## Privacidad

- La imagen y el sonido van directo de tu celular a tu PC, cifrados.
- No hay cuentas, servidores externos ni rastreo.
- El paso inicial de conexión (IP y código) no va cifrado: úsalo solo en redes de confianza.
- Mientras transmites se ve **todo** lo que aparece en tu pantalla, incluidas las notificaciones.
- La app incluye un anuncio fijo de MRNode Chat, sin redes publicitarias.

## Apoya el proyecto

[Donar con PayPal](https://www.paypal.com/donate/?hosted_button_id=3KN8HY4ECQQZA)

## Más de MRNode

[**MRNode Chat**](https://github.com/mrnodelive/mrnodechat): mensajería descentralizada y cifrada. Activar tu nodo cuesta 1 MRL.

## Para desarrolladores

- `android/`: Kotlin, Jetpack Compose y WebRTC.
- `desktop/`: Electron. `npm ci`, `npm start` y `npm run dist`.
- GitHub Actions compila el APK y el instalador (pestaña **Actions**).
