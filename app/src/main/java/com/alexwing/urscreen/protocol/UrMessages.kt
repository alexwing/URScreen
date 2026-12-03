package com.alexwing.urscreen.protocol

import com.alexwing.urscreen.clipboard.ClipHead
import java.util.Base64

/** Valores del campo `Action`, comunes a la web y al TCP. */
object UrAction {
    const val HANDSHAKE = 0
    const val AUTHENTICATE = 1
    const val LOAD = 3
    const val UNLOAD = 4
    const val STATE = 5
    const val ACTION = 7
    const val LAYOUT = 8
    const val HASH = 10
}

/** Valores del campo `Security` en la respuesta al handshake y a la autenticación. */
object UrSecurity {
    const val ENABLE = 0
    const val DISABLED = 1
    const val INVALID = 2
    const val ANONYMOUS = 3
    const val USERS = 4
}

/** Fotograma que devuelve `Unified.Screen`: un JPEG y la posición del cursor. */
class UrFrame(
    val jpeg: ByteArray,
    /** Origen y tamaño de la zona capturada, en píxeles del escritorio. */
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val cursorX: Int?,
    val cursorY: Int?,
)

/** Formato del audio que va a mandar el complemento del PC: PCM de 16 bits intercalado. */
class AudioFormatInfo(val sampleRate: Int, val channels: Int, val bits: Int)

/** Trozos de audio seguidos tal como llegan del complemento ([AudioChunks][com.alexwing.urscreen.audio.AudioChunks] los separa). */
class AudioBlob(val data: ByteArray, val firstSeq: Int, val count: Int)

/** Trozo de un elemento del portapapeles que manda el PC: [id] del elemento, [index] del trozo y sus bytes ya decodificados. */
class ClipChunkMsg(val id: Long, val index: Int, val data: ByteArray)

/**
 * Constructores de los paquetes que envía el cliente. Los campos van en orden alfabético, como hace la
 * app oficial, y los tests comprueban que salen byte a byte iguales a los capturados.
 */
object UrMessages {
    const val PROTOCOL_VERSION = 10
    const val SCREEN_REMOTE = "Unified.Screen"
    const val INPUT_REMOTE = "Core.Input"

    /** Remote propio (carpeta `server/URScreenAudio` del repositorio) que instala el usuario en el PC: el servidor no trae audio. */
    const val AUDIO_REMOTE = "URScreen.Audio"

    /** Remote propio del portapapeles (`server/URScreenClipboard`), como [AUDIO_REMOTE]: el servidor no trae portapapeles. */
    const val CLIPBOARD_REMOTE = "URScreen.Clipboard"

    fun handshake(source: String, clientNonce: String) = urObject {
        byte("Action", UrAction.HANDSHAKE)
        str("Password", clientNonce)
        str("Platform", "android")
        byte("Request", UrAction.HANDSHAKE)
        str("Source", source)
        int("Version", PROTOCOL_VERSION)
    }

    fun authenticate(source: String, passwordHash: String) = urObject {
        byte("Action", UrAction.AUTHENTICATE)
        obj("Capabilities") {
            bool("Actions", true)
            bool("Encryption2", true)
            bool("Fast", false)
            bool("Grid", true)
            bool("Loading", true)
            bool("Sync", true)
        }
        str("Password", passwordHash)
        byte("Request", UrAction.AUTHENTICATE)
        str("Source", source)
    }

    fun hash(source: String) = urObject {
        byte("Action", UrAction.HASH)
        byte("Request", UrAction.HASH)
        str("Source", source)
    }

    fun load(source: String, remoteId: String) = urObject {
        byte("Action", UrAction.LOAD)
        str("ID", remoteId)
        obj("Layout") {}
        byte("Request", UrAction.LOAD)
        str("Source", source)
    }

    fun state(source: String, remoteId: String) = urObject {
        byte("Action", UrAction.STATE)
        str("ID", remoteId)
        byte("Request", UrAction.STATE)
        str("Source", source)
    }

    /**
     * Ejecuta una acción de un remote. La app oficial repite la acción dentro de `Layout.Controls` y en
     * `Run`; `target` es el remote destino cuando no es el propio (el ratón va a `Core.Input`).
     */
    fun runAction(
        source: String,
        remoteId: String,
        name: String,
        target: String?,
        values: List<Pair<String, String>>,
    ) = urObject {
        byte("Action", UrAction.ACTION)
        str("ID", remoteId)
        obj("Layout") {
            list("Controls") {
                item {
                    obj("OnAction") {
                        extras(values)
                        str("Name", name)
                        if (target != null) str("Target", target)
                    }
                    byte("Type", 8)
                }
            }
        }
        byte("Request", UrAction.ACTION)
        obj("Run") {
            extras(values)
            str("Name", name)
            if (target != null) str("Target", target)
        }
        str("Source", source)
    }

    /** Pide un fotograma. Con `x`, `y`, `w` y `h` a 0 el servidor devuelve el monitor entero. */
    fun update(
        source: String,
        monitor: Int = 0,
        x: Int = 0,
        y: Int = 0,
        w: Int = 0,
        h: Int = 0,
        onlyChanges: Boolean = false,
    ) = runAction(
        source, SCREEN_REMOTE, "update", null,
        listOf(
            "x" to x.toString(), "y" to y.toString(), "w" to w.toString(), "h" to h.toString(),
            "update" to onlyChanges.toString(), "monitor" to monitor.toString(),
        ),
    )

    /** Mueve el cursor a una posición absoluta, en píxeles, del monitor `display`. */
    fun moveTo(source: String, x: Int, y: Int, display: Int = 0) = runAction(
        source, SCREEN_REMOTE, "MoveTo", INPUT_REMOTE,
        listOf("X" to x.toString(), "Y" to y.toString(), "Display" to display.toString()),
    )

    fun click(source: String, button: String = "Left") = runAction(
        source, SCREEN_REMOTE, "Click", INPUT_REMOTE,
        listOf("Button" to button),
    )

    /** Pulsa una tecla y la deja pulsada hasta [keyUp]. `key` es un nombre del servidor ("a", "shift", "oem_comma"...). */
    fun keyDown(source: String, key: String) = runAction(
        source, SCREEN_REMOTE, "KeyDown", INPUT_REMOTE, listOf("Key" to key),
    )

    fun keyUp(source: String, key: String) = runAction(
        source, SCREEN_REMOTE, "KeyUp", INPUT_REMOTE, listOf("Key" to key),
    )

    /** Pulsa un botón del ratón y lo deja pulsado hasta [mouseUp]. */
    fun mouseDown(source: String, button: String) = runAction(
        source, SCREEN_REMOTE, "MouseDown", INPUT_REMOTE, listOf("Button" to button),
    )

    fun mouseUp(source: String, button: String) = runAction(
        source, SCREEN_REMOTE, "MouseUp", INPUT_REMOTE, listOf("Button" to button),
    )

    /** Rueda vertical. Unidad y signo por confirmar contra el servidor. */
    fun scroll(source: String, amount: Int) = runAction(
        source, SCREEN_REMOTE, "Vert", INPUT_REMOTE, listOf("Amount" to amount.toString()),
    )

    /**
     * Pide al complemento que empiece a mandar el audio del PC. `factor` divide la frecuencia del dispositivo
     * (2: 48 kHz pasan a 24 kHz) y `chunkMs` es lo que dura cada trozo.
     */
    fun audioStart(source: String, factor: Int = 2, chunkMs: Int = 20) = runAction(
        source, AUDIO_REMOTE, "start", null,
        listOf("factor" to factor.toString(), "chunk" to chunkMs.toString()),
    )

    fun audioStop(source: String) = runAction(source, AUDIO_REMOTE, "stop", null, listOf("why" to "user"))

    /** Formato del audio, que el complemento anuncia al empezar (`audio_format`, texto `"24000 2 16"`), o `null`. */
    fun parseAudioFormat(packet: UrObject): AudioFormatInfo? {
        val control = packet.obj("Layout")?.list("Controls")?.firstOrNull { it.string("ID") == "audio_format" } ?: return null
        val parts = control.string("Text")?.trim()?.split(' ')?.mapNotNull { it.toIntOrNull() } ?: return null
        return if (parts.size == 3 && parts[0] > 0 && parts[1] in 1..2 && parts[2] == 16) AudioFormatInfo(parts[0], parts[1], parts[2]) else null
    }

    /**
     * Trozos de audio de un paquete (control `audio`, en base64 dentro de `Text`), o `null` si no los lleva o el texto
     * no es base64 válido. Van como texto porque la propiedad binaria `Image` el servidor la trata como ruta o URI.
     */
    fun parseAudio(packet: UrObject): AudioBlob? {
        val control = packet.obj("Layout")?.list("Controls")?.firstOrNull { it.string("ID") == "audio" } ?: return null
        val text = control.string("Text") ?: return null
        val data = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return AudioBlob(data, control.int("X") ?: 0, control.int("Y") ?: 0)
    }

    /** ¿Lleva el paquete el latido que el complemento manda cada segundo (control `audio_alive`)? */
    fun isAudioAlive(packet: UrObject): Boolean =
        packet.obj("Layout")?.list("Controls")?.any { it.string("ID") == "audio_alive" } == true

    /** Arranca el programa auxiliar del portapapeles: tamaño de trozo en KiB, trozos por tick y tope en MiB. */
    fun clipStart(source: String, chunkKb: Int = 48, perTick: Int = 2, maxMb: Int = 50) = runAction(
        source, CLIPBOARD_REMOTE, "start", null,
        listOf("chunk_kb" to chunkKb.toString(), "per_tick" to perTick.toString(), "max_mb" to maxMb.toString()),
    )

    fun clipStop(source: String) = runAction(source, CLIPBOARD_REMOTE, "stop", null, emptyList())

    /** Aviso de que la app sigue ahí (cada segundo): el complemento termina su sesión si dejan de llegar. */
    fun clipPing(source: String) = runAction(source, CLIPBOARD_REMOTE, "ping", null, emptyList())

    /**
     * Manda un trozo (base64 en [data]) de un elemento que la app quiere poner en el portapapeles del PC. [kind] es
     * `text`, `image` o `files`; [index] y [count] son el índice y el total de trozos; [hash] el SHA-256 del payload entero.
     */
    fun clipPut(source: String, id: Long, kind: String, index: Int, count: Int, hash: String, data: String) = runAction(
        source, CLIPBOARD_REMOTE, "put", null,
        listOf(
            "id" to id.toString(), "kind" to kind, "i" to index.toString(), "n" to count.toString(),
            "hash" to hash, "data" to data,
        ),
    )

    /** ¿Lleva el paquete el control `clip_ready` (el programa auxiliar ya escucha el portapapeles)? */
    fun isClipReady(packet: UrObject): Boolean = clipControl(packet, "clip_ready") != null

    /** ¿Lleva el paquete el latido del programa auxiliar (control `clip_alive`)? */
    fun isClipAlive(packet: UrObject): Boolean = clipControl(packet, "clip_alive") != null

    /** Cabecera de un elemento del PC (control `clip_head`, la línea de `<id>.head` en `Text`), o `null` si no es válida. */
    fun parseClipHead(packet: UrObject): ClipHead? {
        val text = clipControl(packet, "clip_head")?.string("Text") ?: return null
        return ClipHead.parse(text)
    }

    /**
     * Un trozo de un elemento del PC (control `clip_chunk`: base64 en `Text`, `X` = id del elemento, `Y` = índice), o
     * `null` si faltan esos campos o el base64 no es válido.
     */
    fun parseClipChunk(packet: UrObject): ClipChunkMsg? {
        val control = clipControl(packet, "clip_chunk") ?: return null
        val text = control.string("Text") ?: return null
        val id = control.int("X") ?: return null
        val index = control.int("Y") ?: return null
        val data = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return ClipChunkMsg(id.toLong(), index, data)
    }

    private fun clipControl(packet: UrObject, id: String): UrObject? =
        packet.obj("Layout")?.list("Controls")?.firstOrNull { it.string("ID") == id }

    /** Número de monitores que anuncia el servidor, o `null` si el paquete no lo lleva. */
    fun parseMonitorCount(packet: UrObject): Int? {
        val controls = packet.obj("Layout")?.list("Controls") ?: return null
        return controls.firstOrNull { it.string("ID") == "monitors" }?.int("Index")
    }

    private fun UrObjectBuilder.extras(values: List<Pair<String, String>>) {
        obj("Extras") {
            list("Values") {
                for ((k, v) in values) item {
                    str("Key", k)
                    str("Value", v)
                }
            }
        }
    }

    /** Extrae el fotograma de un paquete del servidor, o `null` si el paquete no lleva imagen. */
    fun parseFrame(packet: UrObject): UrFrame? {
        val controls = packet.obj("Layout")?.list("Controls") ?: return null
        var back: UrObject? = null
        var cursor: UrObject? = null
        for (c in controls) {
            when (c.string("ID")) {
                "back" -> back = c
                "cursor" -> cursor = c
            }
        }
        val jpeg = back?.binary("Image") ?: return null
        return UrFrame(
            jpeg = jpeg,
            x = back.int("X") ?: 0,
            y = back.int("Y") ?: 0,
            width = back.int("W") ?: 0,
            height = back.int("H") ?: 0,
            cursorX = cursor?.int("X"),
            cursorY = cursor?.int("Y"),
        )
    }
}
