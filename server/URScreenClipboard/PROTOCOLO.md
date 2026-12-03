# URScreen.Clipboard: protocolo entre la app, el remote y el programa auxiliar

El servidor de Unified Remote no tiene API de portapapeles en Lua, así que, como con el audio, el trabajo lo hace
un programa auxiliar (`UrClipboard.exe`, C#) y el remote Lua (`remote.lua`) solo pasa ficheros a mensajes y al revés.
Toda la lógica va en el programa auxiliar y en la app: cada cambio del Lua obliga a reiniciar el servidor.

Tres piezas, de dentro a fuera:

```
app  <--TCP 9800 (protocolo de Unified)-->  remote.lua  <--ficheros en la carpeta de sesión-->  UrClipboard.exe  <-->  portapapeles de Windows
```

## Lo que se transfiere: un «elemento»

Un elemento es un `payload` (bytes) de un tipo (`kind`):

| kind    | payload                                                                 | Portapapeles de Windows                 |
|---------|-------------------------------------------------------------------------|-----------------------------------------|
| `text`  | UTF-8 sin BOM                                                           | texto Unicode                           |
| `image` | PNG (hacia la app) / PNG, JPEG, GIF o BMP (hacia el PC)                 | imagen (mapa de bits y formato «PNG»)   |
| `files` | un ZIP con los ficheros y carpetas copiados (rutas relativas con `/`)   | lista de ficheros (`FileDropList`)      |

`hash` = SHA-256 del payload completo, en hexadecimal minúscula. Un elemento se corta en trozos de
`chunk_kb` KiB (múltiplo de 3, para que cada trozo sea un base64 válido por sí solo; por defecto 48) y cada trozo
viaja en base64. El elemento se da por bueno cuando llegan todos los trozos y el SHA-256 coincide.

Topes (`max_mb`, por defecto 50): `files` e `image` no pueden pasar de `max_mb` MiB (para `files`, la suma de los
tamaños de los ficheros sin comprimir); `text`, de 1 MiB. Si se pasan, no se manda nada: el emisor lo dice con un
elemento `skip` (solo desde el PC; la app avisa al usuario sin mandar nada al PC).

## Carpeta de sesión

Cada `start` crea `…\URScreenClipboard\run\s<contador>_<aleatorio>\` con:

- `in\`   lo que la app manda al PC (lo escribe el Lua, lo lee y borra el programa auxiliar).
- `out\`  lo que el PC manda a la app (lo escribe el programa auxiliar, lo lee y borra el Lua).
- `ready` lo crea el programa auxiliar cuando ya escucha el portapapeles.
- `alive` el Lua lo toca cada vez que llega un `ping` de la app (cada segundo). Si no se toca en más de 6 s (10 s
  mientras no exista), el programa termina.
- `stop`  si aparece, el programa termina. También termina si desaparece la carpeta de sesión.

Lo que escribe el programa auxiliar para el Lua se crea escribiendo `nombre.tmp` y renombrando a `nombre` al
acabar (atómico). El Lua no renombra: escribe primero los `.b64` y por último el `.done`, y el programa auxiliar
tolera un `.done` vacío o a medias (lo reintenta en la vuelta siguiente, y lo descarta si a los 3 s sigue mal).

### `out\` (PC → app), lo escribe el programa auxiliar

Por cada cambio del portapapeles de Windows, con un `id` creciente (1, 2, 3…) por sesión:

1. `out\<id>_<i>.bin` para `i` = 0..n-1: los trozos en binario (no en base64).
2. `out\<id>.head`: **al final**, una línea de texto ASCII: `<id> <kind> <n> <bytes> <hash>`
   (`bytes` = tamaño del payload; `n` = número de trozos). Si el contenido no se puede mandar:
   `<id> skip 0 <bytes> <motivo>` con motivo `toolarge`, `empty` o `error`.

Solo cuenta el último: si al programa le llega un cambio nuevo, el elemento anterior que siga en `out\` se
borra (el Lua también descarta lo que no haya empezado a mandar cuando ve una cabecera más nueva).

### `in\` (app → PC), lo escribe el Lua

El Lua escribe, por cada acción `put`: `in\<id>_<i>.b64` (el base64 tal cual llega, como texto). Cuando llega el
último trozo (`i == n-1`) escribe `in\<id>.done` con una línea `<kind> <n> <hash>`. El programa auxiliar solo mira
los `.done`: junta los trozos 0..n-1 (decodifica cada `.b64`), comprueba el SHA-256 y, si coincide, lo pone en el
portapapeles de Windows y borra los ficheros. Si algo no cuadra, lo descarta y lo apunta en su log.

## Lo que ve la app (controles de `server.update`)

| id            | text                              | x      | y         |
|---------------|-----------------------------------|--------|-----------|
| `clip_ready`  | `1` (el programa ya escucha)      |        |           |
| `clip_head`   | la línea de `<id>.head`           |        |           |
| `clip_chunk`  | base64 del trozo                  | `<id>` | índice `i`|

El Lua manda `clip_head` primero y luego los `clip_chunk` del elemento, `per_tick` trozos cada 30 ms.

## Acciones (app → PC), todas con valores nombrados en este orden

- `start(chunk_kb, per_tick, max_mb)` arranca el programa auxiliar y los temporizadores.
- `stop()` lo para.
- `ping()` la app avisa de que sigue ahí; se manda cada segundo. Si el Lua pasa 6 s sin `ping` ni `put`, da la sesión
  por perdida: pide parar al programa auxiliar y no manda nada más a la app.

**Por qué no hay latido del servidor a la app**: cuando Android corta la red de una app en segundo plano el servidor
no se entera, y un temporizador del remote que sigue haciendo `server.update` contra esa conexión falla con
`Invalid socket`; en las pruebas eso acabó bloqueando al servidor entero (`potential deadlock at
Manager::receiveFromConnection`, sockets en `CLOSE_WAIT`). Por eso el remote solo manda a la app cuando hay algo del
PC que contar, los temporizadores solo se cancelan desde las acciones `start` y `stop` (nunca desde su propia llamada) y la
app se para (`stop`) al pasar a segundo plano, con la red todavía viva.
- `put(id, kind, i, n, hash, data)`: `id` entero de la app, `kind` ∈ `text|image|files`, `i`/`n` índice y total
  de trozos, `hash` el SHA-256 del payload completo, `data` el base64 del trozo.

## Reglas del programa auxiliar

- Un solo proceso largo, hilo STA, ventana oculta con `AddClipboardFormatListener`. Tras un `WM_CLIPBOARDUPDATE`
  espera 200 ms de calma antes de leer, y reintenta la lectura hasta 5 veces (cada 100 ms) si el portapapeles
  está bloqueado por otra aplicación.
- Prioridad al leer: ficheros (`FileDropList`) > texto > imagen.
- Ignora contenido marcado como sensible por el que lo copió (formato registrado
  `ExcludeClipboardContentFromMonitorProcessing`, que usan los gestores de contraseñas).
- **Anti-eco**: recuerda los hashes (últimos 8) de lo que él mismo ha puesto en el portapapeles por orden de la
  app; si el cambio siguiente tiene uno de esos hashes, no lo manda. Para el texto, lo que pone en Windows
  lleva los saltos de línea como CRLF y el hash que recuerda es el del texto ya convertido. También recuerda el
  hash del último elemento que mandó y no repite uno igual.
- Al poner ficheros en el portapapeles los descomprime en `%TEMP%\URScreen\clip\<id>\` (nombres saneados: sin
  `..`, sin rutas absolutas ni letras de unidad, sin caracteres no válidos; tope de 2000 entradas y de `max_mb`
  MiB descomprimidos) y usa `SetFileDropList`. Borra las carpetas de más de un día.
- No escribe nunca el contenido del portapapeles en ningún log, solo tamaños, tipo y hash (primeros 8 caracteres).
