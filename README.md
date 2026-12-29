<p align="center">
  <img src="docs/icon.png" width="128" alt="UR Screen">
</p>

<h1 align="center">UR Screen</h1>

<p align="center">
  Visor de escritorio remoto para Android que habla directamente el protocolo TCP del servidor de
  <b>Unified Remote</b> (puerto 9800), con su remote <code>Unified.Screen</code>. Siempre en horizontal.
</p>

<p align="center">
  <a href="https://github.com/alexwing/URScreen/actions/workflows/ci.yml"><img src="https://github.com/alexwing/URScreen/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/alexwing/URScreen/releases/latest"><img src="https://img.shields.io/github/v/release/alexwing/URScreen" alt="Última release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/alexwing/URScreen" alt="Licencia"></a>
</p>

> Proyecto independiente: no está afiliado ni respaldado por Unified Software. Usa el protocolo de su servidor, que
> no está documentado oficialmente; se dedujo observando el tráfico y la interfaz web del propio servidor.

## Descarga

Los APK firmados están en [Releases](https://github.com/alexwing/URScreen/releases/latest) (`URScreen-vX.Y.Z.apk`, con
su suma `.sha256`). Hay que permitir la instalación de apps desconocidas para el navegador o el gestor de ficheros que
se use. Requiere Android 8.0 (API 26) o superior y el servidor de Unified Remote en el PC.

## Qué hace

1. Abre un socket TCP al puerto 9800 del PC.
2. Handshake, autenticación (sin contraseña, con contraseña, o con usuario y contraseña) y carga de `Unified.Screen`.
3. Bucle de fotogramas con 2 peticiones en vuelo: el servidor captura el siguiente mientras el anterior viaja.
4. Gestos sobre la imagen:
   - un dedo, toque: clic izquierdo; con zoom, deslizar un dedo desplaza la vista;
   - mantener el dedo quieto 0,4 s: vibra y «agarra». Si se mueve, **arrastra** con el botón izquierdo desde donde se
     apoyó (una lupa enseña lo que tapa el dedo, y con zoom la vista avanza sola al acercarse al borde); si se suelta
     sin mover, clic derecho;
   - dos dedos (o tres), arrastrar en vertical: rueda del ratón, con zoom o sin él;
   - zoom (hasta 6x): la lupa de la barra. Un toque amplía alrededor de lo último que se tocó, u otra vez vuelve a la
     vista completa; deslizar el dedo en horizontal sobre ella lo ajusta. También un pellizco claro de dos dedos.
5. Teclado español flotante (botón «Teclado»): se arrastra por su barra de título, puede salirse de la pantalla, es
   semitransparente con el fondo difuminado. Cada tecla se pulsa al apoyar el dedo y se suelta al levantarlo, así
   que se puede **mantener** una tecla (Windows la repite sola) o mantener Mayús con un dedo y pulsar otra con otro.
   Doble toque rápido sobre un modificador (Mayús, Ctrl, Alt, Win, AltGr) lo deja fijado hasta el siguiente toque.
   Al cerrar el teclado, pasar la app a segundo plano o salir, se sueltan todas las teclas.
6. Barra de controles de solo iconos (selector de pantalla si el PC tiene más de un monitor, lupa, teclado, audio, salir), centrada
   y pegada arriba, en pantalla completa. Se mueve agarrándola por el asa de la izquierda (puntos y fps).
   El Intro del teclado es una sola tecla en forma de L, como en un teclado ISO.
7. Teclado y ratón físicos (Bluetooth o USB): las teclas llegan al PC con los mismos nombres que usa el teclado en
   pantalla, y el ratón mueve el cursor del PC, con rueda, botones izquierdo, derecho y central, y arrastrar y soltar.
8. Al abrir, prueba la conexión con lo guardado (dirección, puerto, usuario y contraseña); si es correcta entra directamente
   al escritorio (con un «Conectando…» en vez del formulario mientras prueba) y, si no, deja el formulario relleno con el
   motivo. Tras «Salir» no se vuelve a conectar solo. Si Android corta la conexión con la app en segundo plano (algunos
   dispositivos lo hacen a los ~10 s), al volver **reconecta sola sin pasar por el formulario**: sigue viéndose el último
   fotograma con un aviso «Reconectando…» (hasta 3 intentos), y vuelve a **la pantalla del PC que se estaba viendo**, que
   además se recuerda entre ejecuciones para el mismo PC.
9. Audio del PC (icono del altavoz de la barra, apagado por defecto): suena en el dispositivo lo que suena en el PC.
   **Necesita un complemento en el PC**, porque el servidor de Unified Remote no transmite audio; ver el apartado
   siguiente. Se apaga solo al pasar la app a segundo plano, al salir o al perder la conexión.
10. Portapapeles compartido con el PC (icono de la tablilla de la barra, apagado hasta que lo enciendes y luego se
    recuerda): lo que copias en el PC se puede pegar en el dispositivo y al revés. **Necesita otro complemento en el PC**
    (apartado «Portapapeles: el complemento»). Pasan **texto, imágenes y ficheros** (hasta 50 MB; el texto, 1 MB). Lo
    copiado en el PC llega solo; lo copiado en el dispositivo se manda al volver a la app (Android solo deja leer el
    portapapeles a la ventana que tiene el foco). El botón de la flecha hacia arriba manda ficheros elegidos en el
    selector al portapapeles del PC. La sincronización se para al pasar la app a segundo plano y se reactiva sola al volver.

## Audio del PC: el complemento

El servidor de Unified Remote no trae audio (su remote `Screen` solo manda imagen y cursor, y ninguna de sus librerías
Lua captura sonido), así que el audio lo da un remote propio, `URScreen.Audio`, que se instala en el PC (Windows):

```
powershell -ExecutionPolicy Bypass -File server\URScreenAudio\Install.ps1
```

Compila `UrAudioCapture.cs` con el compilador de C# que ya trae Windows, copia el remote a
`%ProgramData%\Unified Remote\Remotes\Custom\URScreenAudio` y **hay que reiniciar el servidor de Unified Remote** (solo
lee los remotes al arrancar). `-Quitar` lo desinstala. Si el PC no lo tiene, el icono se pone rojo a los 4 s y dice por qué.

Cómo funciona:

- `UrAudioCapture.exe` captura lo que suena por el dispositivo de salida predeterminado (WASAPI en modo *loopback*) y lo
  deja en trozos de 20 ms, PCM de 16 bits estéreo a la mitad de la frecuencia del dispositivo (24 kHz con 48 kHz: unos
  94 KB/s), en una carpeta propia de cada emisión. Termina solo si desaparece la carpeta, aparece `stop` o el remote deja
  de tocar `alive` durante 6 s, así que no queda colgado si el móvil se va sin avisar.
- `remote.lua` lee esos trozos cada 30 ms y los manda por **la misma conexión autenticada** del puerto 9800, no por un
  puerto nuevo: la app abre una segunda conexión con otro identificador de dispositivo y carga `URScreen.Audio` en ella.
  Llegan en base64 dentro de la propiedad `text` del control `audio` (~130 KB/s), con un latido (`audio_alive`) cada segundo.
- La app los pone en una cola (`JitterQueue`, junta 80 ms antes de sonar y tira lo que pase de 140 ms) y los reproduce con
  un `AudioTrack` de latencia baja. Medido contra un servidor real: 50 trozos/s, ninguno perdido ni descartado, ningún
  corte de la pista en 20 s, y huecos de hasta ~130 ms entre envíos.
- Como el resto del protocolo, **el audio viaja sin cifrar**; úsalo en una red de confianza o por VPN.

## Portapapeles: el complemento

Igual que el audio, el servidor de Unified Remote no tiene API de portapapeles en Lua (ni para leerlo ni, salvo un
`echo | clip` frágil, para escribirlo), así que lo hace un remote propio, `URScreen.Clipboard`, con un programa auxiliar:

```
powershell -ExecutionPolicy Bypass -File server\URScreenClipboard\Install.ps1
```

Compila `UrClipboard.cs` con el compilador de C# de Windows, copia el remote a
`%ProgramData%\Unified Remote\Remotes\Custom\URScreenClipboard` y **hay que reiniciar el servidor de Unified Remote**. `-Quitar`
lo desinstala. Si el PC no lo tiene, el icono se pone rojo a los 4 s y lo dice.

- `UrClipboard.exe` es un único proceso con una ventana oculta que escucha el portapapeles (`AddClipboardFormatListener`).
  Lee ficheros > texto > imagen, ignora lo que el programa que lo copió marca como sensible (los gestores de contraseñas
  usan `ExcludeClipboardContentFromMonitorProcessing`), no devuelve lo que acaba de poner él (anti-eco por hash) y, si el
  portapapeles lo tiene bloqueado otra aplicación, reintenta. Nunca escribe el contenido en ningún log, solo tamaños y
  hash corto.
- Cada elemento viaja como un `payload` con su SHA-256: texto en UTF-8, imagen en PNG, y los ficheros (también carpetas)
  en un ZIP. Se corta en trozos de 48 KiB en base64, por la misma conexión autenticada del puerto 9800 (la app abre una
  tercera conexión con otro identificador de dispositivo). El protocolo entero está en
  [`server/URScreenClipboard/PROTOCOLO.md`](server/URScreenClipboard/PROTOCOLO.md).
- En el dispositivo, lo recibido se pone en el portapapeles: el texto tal cual (con saltos LF), la imagen y los ficheros
  como `content://` de un `FileProvider`, de modo que se pueden pegar en cualquier app que acepte imágenes o ficheros.
  Los ficheros además se guardan en **Descargas/UR Screen** (Android 10 o posterior).
- Los nombres de los ficheros que llegan por la red se sanean (sin `..`, rutas absolutas ni letras de unidad, ni caracteres
  o nombres reservados de Windows) y la descompresión tiene tope de tamaño y de número de entradas (contra *zip bombs*).
- **El portapapeles viaja sin cifrar** y puede llevar contraseñas copiadas: enciéndelo solo en una red de confianza.

## Seguridad

- **La contraseña se guarda cifrada** con AES-256-GCM; la clave vive en el Android Keystore y no sale del dispositivo
  (`security/`). Solo se recuerda una contraseña que el servidor ha aceptado; dejar el campo vacío y conectar la borra.
  No se incluye en copias de seguridad ni en el estado guardado de la actividad.
- A la red no sale la contraseña, sino su prueba: SHA-256 de `nonce del servidor + contraseña + nonce del cliente` (con
  usuario, `nonce del servidor + usuario + ":" + contraseña + nonce del cliente`), la misma fórmula que la interfaz web del
  servidor.
- **El tráfico del protocolo no va cifrado**: las pantallas y las teclas viajan en claro por la red. Úsala solo en una red
  de confianza (tu LAN) o a través de una VPN.
- Por una VPN con datos móviles, los paquetes grandes pueden perderse sin aviso: conecta, pero no llega la imagen. La app
  lo evita pidiendo segmentos TCP de 1200 bytes (`UrConnection`). Si aun así pasa, baja la MTU de la VPN a 1280.

## Compilar

Hace falta JDK 17 y el SDK de Android (compileSdk 35).

```
./gradlew assembleDebug        # APK de depuración en app/build/outputs/apk/debug
./gradlew testDebugUnitTest    # pruebas
```

## Publicar una release

Las releases las crea GitHub Actions (`.github/workflows/release.yml`) al subir una etiqueta `v*`:

```
git tag v1.0.1
git push origin v1.0.1
```

El flujo ejecuta las pruebas, compila `assembleRelease` firmado, comprueba la firma con `apksigner` y publica
`URScreen-v1.0.1.apk` y su `.sha256` con las notas generadas. La clave de firma NO está en el repositorio: el flujo la lee
de estos secretos del repositorio (Settings → Secrets and variables → Actions):

| Secreto | Contenido |
| --- | --- |
| `URSCREEN_KEYSTORE_BASE64` | el `.jks` de firma, en Base64 |
| `URSCREEN_KEYSTORE_PASSWORD` | contraseña del almacén |
| `URSCREEN_KEY_ALIAS` | alias de la clave |
| `URSCREEN_KEY_PASSWORD` | contraseña de la clave |

Para firmar en local, define `URSCREEN_KEYSTORE_FILE`, `URSCREEN_KEYSTORE_PASSWORD`, `URSCREEN_KEY_ALIAS` y
`URSCREEN_KEY_PASSWORD` y ejecuta `./gradlew assembleRelease`. La versión sale de `-PversionName=` y `-PversionCode=`.

**Importante:** hay que conservar siempre la misma clave de firma; si se pierde, Android no dejará actualizar la app
instalada con una versión firmada con otra.

## Estructura

```
app/src/main/java/com/alexwing/urscreen/
  protocol/UrValue.kt      tipos del formato binario + DSL para armar paquetes
  protocol/UrCodec.kt      codificar/decodificar paquetes (sin Android, probado con paquetes reales)
  protocol/UrMessages.kt   mensajes del cliente (handshake, update, MoveTo, Click, KeyDown, Vert...) y fotogramas
  net/UrConnection.kt      socket y framing por longitud
  net/UrSession.kt         handshake, autenticación, carga y bucle de fotogramas
  net/FramePacer.kt        ritmo de peticiones: se frena con la pantalla quieta, vuelve a tope con la actividad
  audio/AudioStreamer.kt   segunda conexión: carga URScreen.Audio, pide el audio y lo reproduce
  audio/AudioChunks.kt     separa los trozos [seq][bytes][PCM] que manda el complemento
  audio/JitterQueue.kt     cola con precarga que absorbe la irregularidad de la red (lógica pura, probada)
  audio/PcmPlayer.kt       AudioTrack en su propio hilo
  clipboard/ClipboardSync.kt   tercera conexión: carga URScreen.Clipboard, manda y recibe elementos
  clipboard/DeviceClipboard.kt portapapeles de Android: leer texto, imágenes y ficheros; ponerlos (FileProvider, Descargas)
  clipboard/ClipAssembler.kt   monta el elemento que llega trozo a trozo y comprueba su SHA-256 (lógica pura, probada)
  clipboard/ClipChunker.kt, ClipZip.kt, ClipHead.kt, EchoGuard.kt   troceado, ZIP seguro, cabeceras y anti-eco (probados)
  security/                contraseña cifrada: SecretBox (AES-GCM), KeystoreKey, CredentialStore
  ui/ViewerViewModel.kt    estado, conexión automática, decodificado JPEG, cola ordenada de entrada, teclas, monitor
  ui/ViewerScreen.kt       formulario de conexión y visor (Compose)
  ui/ControlBar.kt         barra de iconos movible (pantalla, teclado, audio, salir)
  ui/RemoteGestures.kt     reconocimiento de gestos (toque, arrastre, clic derecho, rueda, pellizco)
  ui/DragLoupe.kt          lupa de lo que tapa el dedo mientras arrastra
  ui/ViewTransform.kt      zoom y desplazamiento de la vista (lógica pura)
  ui/TapMapper.kt          toque -> coordenadas del escritorio
  ui/ScrollAccumulator.kt  arrastre en píxeles -> pasos de rueda
  ui/FloatingKeyboard.kt   teclado flotante con fondo esmerilado
  ui/KeyboardLayout.kt     distribución del teclado español y nombres de tecla del servidor
  ui/KeyboardController.kt teclado -> PC, con el fijado de modificadores (KeyLatch)
  ui/BackdropMapper.kt     trozo del fotograma bajo el teclado (para el difuminado)
  ui/WindowOffset.kt       límites al arrastrar la ventana del teclado y la barra
tools/                     scripts de PowerShell: medir los objetos GDI del servidor y subir su límite
server/URScreenAudio/      complemento de audio para el PC: remote Lua, capturador en C# e instalador
server/URScreenClipboard/  complemento de portapapeles para el PC: remote Lua, programa auxiliar en C#, instalador y PROTOCOLO.md
```

## Lo que se sabe del servidor (comprobado contra uno real)

Las acciones van a `Core.Input` como `MoveTo`, `Click`, `MouseDown/Up`, `Vert`, `KeyDown/Up`; los valores van por
posición. Sus efectos, medidos con una ventana de prueba que registra todo lo que recibe:

- `KeyDown` mantiene la tecla pulsada hasta `KeyUp` y Windows la autorrepite. Los nombres de tecla no distinguen
  mayúsculas: letras `a`-`z`, dígitos `0`-`9`, `return`, `back`, `tab`, `space`, `esc`, flechas, `home`, `end`,
  `delete`, `insert`, `pageup`, `pagedown`, `lshift`/`lctrl`/`lalt`/`ralt`, `capital` (alterna Bloq Mayús), `f1`-`f12`,
  y las `oem_*` que dependen de la distribución del PC (en español: `oem_5` º, `oem_4` ', `oem_6` ¡, `oem_1` `,
  `oem_plus` +, `oem_3` ñ, `oem_7` ´, `oem_2` ç, `oem_102` <, `oem_comma`, `oem_period`, `oem_minus`). `lwin` está en la
  tabla de nombres del servidor pero no se ejercitó (abriría el menú Inicio); F13-F24 no producen señal. Las teclas que
  manda el servidor **no** llevan la marca de «inyectado» de Windows.
- **Si se corta la conexión con una tecla pulsada, el servidor no la suelta**: sigue repitiéndose en el PC hasta que
  otra conexión manda `KeyUp`. La app lo guarda y las suelta nada más reconectar; mientras tanto la tecla sigue pulsada.
- `Click`/`MouseDown`/`MouseUp` aceptan `Left`, `Right`, `Middle` (da igual la mayúscula).
- `Vert(n)` mueve la rueda `n` pasos de 120; positivo sube.
- Con N monitores, `monitor` en `update` y `Display` en `MoveTo` van de 0 a N-1; **pedir un monitor que no existe deja
  la conexión sin respuesta**. Las coordenadas son relativas a cada monitor (el origen del fotograma siempre es 0,0).
  El número de monitores llega en un paquete `monitors` (`Index`) al cargar el remote.
- Los parámetros `x`, `y`, `w`, `h` y `update` de `update` se ignoran: siempre llega el monitor entero.
- **El servidor pierde un objeto GDI por cada fotograma que sirve** (`libs.screen.capture`, código nativo): medido con
  `GetGuiResources` sobre `RemoteServerWin`, crece 1,0 por fotograma, no baja al cerrar las sesiones y solo se libera
  reiniciando el servidor. Windows limita cada proceso a 10.000 objetos, así que a 20 fps el servidor se queda sin
  ellos en unos 8 minutos de streaming y la pantalla se cuelga (otros remotes siguen funcionando) hasta reiniciarlo
  desde su panel. Con la app oficial, a 1-2 fps, tardaría más de una hora en pasar. Por eso la app pide menos
  fotogramas cuando la pantalla no cambia (`FramePacer`: espera hasta 400 ms si los JPEG se repiten, ritmo máximo
  durante 2 s tras cualquier toque o tecla) y no pide ninguno con la app en segundo plano.
  Cerrar el socket de golpe con peticiones en vuelo, o dejar de leer sin cerrar, **no** cuelga el servidor (probado
  con `LiveStressTest`). Para ganar margen se puede subir `GDIProcessHandleQuota` en el registro de Windows hasta 65536
  (requiere administrador y reiniciar): `tools/subir-limite-gdi.ps1`; `tools/medir-gdi-unified.ps1` muestra cuánto
  queda.
- **La velocidad a la que el servidor ejecuta acciones de entrada depende del temporizador de Windows** (probable, no
  confirmado): con resolución de 15,6 ms cada `MoveTo`, `MouseDown`, `Vert`... tarda ~40 ms (unas 25 por segundo), con
  o sin fotogramas de por medio; con 1 ms (algo abierto que la suba, como un navegador) aguanta más de 60/s. Medido
  con un ratón inyectado: 182 movimientos mandados en 3 s tardaban 7 s en llegar al cursor en el caso lento, y `MoveTo`,
  `MoveToPx` y `MoveBy` van igual en el rápido. Mandar más de lo que aguanta solo crea una cola y el cursor va
  retrasado varios segundos. Por eso el movimiento del ratón se adapta (`MoveThrottle`): cada fotograma trae la
  posición real del cursor del PC (control `cursor`), con lo que se sabe cuántos `MoveTo` ha ejecutado ya el
  servidor; mientras vaya al día se envía cada 16 ms (hasta 4 sin confirmar) y si se retrasa baja a 16 envíos por
  segundo. Un clic o un giro de rueda no repiten el `MoveTo` si el cursor ya está ahí.
- **Para escribir un remote propio que mande datos al cliente** (lo que hace el complemento de audio):
  - El servidor solo lee los remotes al arrancar; una carpeta nueva en `Remotes\Custom` no se ve hasta reiniciarlo, y
    cargar un remote que no existe no se contesta (el log del servidor dice `unknown or missing remote`).
  - La propiedad `image` de un control **se trata como ruta o URI**: con bytes cualesquiera falla en parte de los envíos
    (`File not found`, `Unknown URI scheme`) y esas actualizaciones se pierden. Los datos binarios hay que mandarlos en
    base64 por `text` (`libs.data.tobase64`).
  - `libs.script.shell` espera a que se cierre la salida del comando, y un proceso lanzado con `start` hereda esa tubería:
    el remote se bloquea mientras viva. `Start-Process` de PowerShell no la hereda.
  - `libs.fs.read` y `fs.write` conservan los bytes (probado con los 256 valores); `libs.fs.temp()` crea una carpeta
    distinta en cada llamada, y `libs.timer.time()` devuelve milisegundos.
  - Un temporizador de 30 ms se ejecuta cada ~33 ms, con huecos de hasta ~130 ms.
  - **Cuando el cliente desaparece sin cerrar el socket** (Android corta la red de una app en segundo plano) el servidor
    no avisa al remote (`events.blur` no se dispara): sus temporizadores siguen y cada `server.update` falla con
    `Invalid socket` una vez por vuelta. Con la conexión siguiente el servidor llegó a bloquearse
    (`potential deadlock at Manager::receiveFromConnection`, sockets en `CLOSE_WAIT`, conexiones nuevas colgadas hasta
    reiniciarlo). Pasó con el remote de portapapeles cuando la app se quedaba en segundo plano con la sesión abierta; por
    eso ese remote no manda latidos (los manda la app con `ping`), solo envía cuando hay algo del PC que contar y la app
    lo para antes de pasar a segundo plano. El de audio, que manda datos cada 30 ms, tiene el riesgo teórico si la red se
    cae con el audio sonando; la app ya lo apaga al pasar a segundo plano.
  - El portapapeles de Windows es de la sesión interactiva: el servidor corre en la sesión del usuario (no es un
    servicio), así que un programa lanzado desde un remote ve el mismo portapapeles.

## Formato del paquete

```
[longitud: 4 bytes big-endian = bytes que siguen]  [00 01]  [campo]... [00]
campo = [tipo][clave\0][valor]
  02 objeto   03 entero 4 B   04 booleano   05 texto\0   06 lista   07 binario (long. 4 B + datos)   08 byte
```

Las acciones son las mismas que en la interfaz web: 0 Handshake, 1 Authenticate, 3 Load, 5 State,
7 Action, 10 Hash. El detalle está en los comentarios de `UrCodec`.

## Pruebas

```
./gradlew testDebugUnitTest
```

`UrCodecTest` usa paquetes reales capturados de la app oficial (`UrFixtures.kt`, con el nombre del equipo, el identificador
del cliente y la dirección MAC sustituidos por valores de ejemplo): decodifica y recodifica byte a byte, y comprueba que
los mensajes del cliente salen idénticos.

`LiveServerTest`, `LiveInputTest` y `LiveStressTest` hablan con un servidor real y no se ejecutan sin `UR_LIVE_HOST`
(las que inyectan teclas o ratón necesitan además una ventana de prueba que absorba la entrada; ver sus comentarios):

```
$env:UR_LIVE_HOST = "127.0.0.1"
./gradlew testDebugUnitTest --tests "*LiveServerTest*"
```

## Pendiente

- Teclas multimedia, otras distribuciones de teclado.
- La autenticación con contraseña sigue la fórmula de la interfaz web del servidor, está fijada con pruebas con valores
  calculados aparte y se ha verificado en vivo contra un servidor con contraseña (el log del servidor la da por buena:
  «authenticated without encryption»); el modo «usuarios» no se ha probado contra un servidor.
- Reducir latencia: decodificar el JPEG con `inBitmap` y reutilizar buffers.
- Reconexión automática y `KeepAlive`.

## Licencia

[MIT](LICENSE)
