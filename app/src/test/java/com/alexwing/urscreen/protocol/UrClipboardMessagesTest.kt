package com.alexwing.urscreen.protocol

import com.alexwing.urscreen.clipboard.ClipHead
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mensajes del portapapeles: construcción de las acciones y lectura de los controles que manda el remote. */
class UrClipboardMessagesTest {


    private val source = "android-0123456789abcdef"

    private fun clipPacket(vararg controls: UrObjectBuilder.() -> Unit) = UrCodec.decode(
        UrCodec.encode(urObject { obj("Layout") { list("Controls") { for (c in controls) item(c) } } }),
    )

    private fun extras(action: UrObject) = action.obj("Run")!!.obj("Extras")!!.list("Values")!!
        .associate { it.string("Key") to it.string("Value") }

    @Test
    fun `clipStart va al remote del portapapeles con sus extras en orden`() {
        val start = UrMessages.clipStart(source, chunkKb = 48, perTick = 2, maxMb = 50)
        assertEquals("URScreen.Clipboard", start.string("ID"))
        assertEquals("start", start.obj("Run")!!.string("Name"))
        assertNull(start.obj("Run")!!.string("Target"))
        assertEquals(listOf("chunk_kb", "per_tick", "max_mb"), start.obj("Run")!!.obj("Extras")!!.list("Values")!!.map { it.string("Key") })
        assertEquals(mapOf<String?, String?>("chunk_kb" to "48", "per_tick" to "2", "max_mb" to "50"), extras(start))
    }

    @Test
    fun `clipStart usa los valores por defecto del protocolo`() {
        val start = UrMessages.clipStart(source)
        assertEquals(mapOf<String?, String?>("chunk_kb" to "48", "per_tick" to "2", "max_mb" to "50"), extras(start))
    }

    @Test
    fun `clipStop va al remote del portapapeles con la accion stop`() {
        val stop = UrMessages.clipStop(source)
        assertEquals("URScreen.Clipboard", stop.string("ID"))
        assertEquals("stop", stop.obj("Run")!!.string("Name"))
        assertNull(stop.obj("Run")!!.string("Target"))
    }

    @Test
    fun `clipPing va al remote del portapapeles con la accion ping y sin valores`() {
        val ping = UrMessages.clipPing(source)
        assertEquals("URScreen.Clipboard", ping.string("ID"))
        assertEquals("ping", ping.obj("Run")!!.string("Name"))
        assertTrue(extras(ping).isEmpty())
    }

    @Test
    fun `clipPut lleva id, kind, i, n, hash y data en ese orden exacto`() {
        val put = UrMessages.clipPut(source, id = 42L, kind = "files", index = 1, count = 3, hash = "abc", data = "AQID")
        assertEquals("URScreen.Clipboard", put.string("ID"))
        assertEquals("put", put.obj("Run")!!.string("Name"))
        assertEquals(listOf("id", "kind", "i", "n", "hash", "data"), put.obj("Run")!!.obj("Extras")!!.list("Values")!!.map { it.string("Key") })
        assertEquals(
            mapOf<String?, String?>("id" to "42", "kind" to "files", "i" to "1", "n" to "3", "hash" to "abc", "data" to "AQID"),
            extras(put),
        )
    }

    @Test
    fun `clipPut va en la lista de controles con el mismo contenido que en Run`() {
        val put = UrMessages.clipPut(source, id = 1L, kind = "text", index = 0, count = 1, hash = "h", data = "AQID")
        val onAction = put.obj("Layout")!!.list("Controls")!!.single().obj("OnAction")!!
        assertEquals("put", onAction.string("Name"))
        assertEquals(extras(put), onAction.obj("Extras")!!.list("Values")!!.associate { it.string("Key") to it.string("Value") })
    }

    @Test
    fun `clip_ready y clip_alive se reconocen por su id y los demas paquetes no lo son`() {
        assertTrue(UrMessages.isClipReady(clipPacket({ str("ID", "clip_ready"); str("Text", "1") })))
        assertFalse(UrMessages.isClipReady(clipPacket({ str("ID", "clip_alive"); str("Text", "1") })))
        assertTrue(UrMessages.isClipAlive(clipPacket({ str("ID", "clip_alive"); str("Text", "1") })))
        assertFalse(UrMessages.isClipAlive(clipPacket({ str("ID", "audio_alive"); str("Text", "1") })))
        assertFalse(UrMessages.isClipAlive(UrCodec.decode(UrCodec.encode(urObject {}))))
    }

    @Test
    fun `clip_head se lee como cabecera del elemento`() {
        val hash = "b".repeat(64)
        val head = UrMessages.parseClipHead(clipPacket({ str("ID", "clip_head"); str("Text", "7 image 3 150000 $hash") }))!!
        assertEquals(ClipHead(7L, "image", 3, 150000L, hash), head)
    }

    @Test
    fun `clip_head invalido o ausente no da cabecera`() {
        assertNull(UrMessages.parseClipHead(clipPacket({ str("ID", "clip_head"); str("Text", "no es una cabecera") })))
        assertNull(UrMessages.parseClipHead(clipPacket({ str("ID", "clip_head") })))
        assertNull(UrMessages.parseClipHead(clipPacket({ str("ID", "clip_alive"); str("Text", "1") })))
    }

    @Test
    fun `clip_chunk lleva el id en X, el indice en Y y los bytes decodificados`() {
        val all = ByteArray(256) { it.toByte() }
        val text = java.util.Base64.getEncoder().encodeToString(all)
        val msg = UrMessages.parseClipChunk(clipPacket({ str("ID", "clip_chunk"); str("Text", text); int("X", 41); int("Y", 3) }))!!
        assertEquals(41L, msg.id)
        assertEquals(3, msg.index)
        assertArrayEquals(all, msg.data)
    }

    @Test
    fun `clip_chunk sin base64 valido, sin campos o de otro control no da trozo`() {
        assertNull(UrMessages.parseClipChunk(clipPacket({ str("ID", "clip_chunk"); str("Text", "esto no es base64 !!"); int("X", 1); int("Y", 0) })))
        assertNull(UrMessages.parseClipChunk(clipPacket({ str("ID", "clip_chunk"); str("Text", "AQID"); int("Y", 0) })))
        assertNull(UrMessages.parseClipChunk(clipPacket({ str("ID", "clip_chunk"); str("Text", "AQID"); int("X", 1) })))
        assertNull(UrMessages.parseClipChunk(clipPacket({ str("ID", "clip_head"); str("Text", "AQID"); int("X", 1); int("Y", 0) })))
    }
}
