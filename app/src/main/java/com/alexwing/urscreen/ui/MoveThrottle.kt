package com.alexwing.urscreen.ui

/**
 * Limita los envíos de posición del ratón (que llegan a cientos por segundo) a uno cada [intervalMs]. Lo que llega
 * entre medias se guarda y se entrega después con [due]: la última posición siempre acaba enviándose, para que el
 * cursor del PC no se quede unos píxeles antes de donde se paró el ratón.
 *
 * Con [fastIntervalMs] menor que [intervalMs] el ritmo se adapta al servidor: el cursor que trae cada fotograma
 * ([onCursor]) confirma qué movimientos ya ha ejecutado, y mientras haya menos de [maxOutstanding] sin confirmar se
 * puede enviar cada [fastIntervalMs]. Si el servidor va lento la cola de sin confirmar se llena y se vuelve a
 * [intervalMs]; si la realimentación falla (el cursor nunca coincide) también, que es el comportamiento de siempre.
 *
 * Es pura: la hora se inyecta con [clock] (milisegundos, monótona) y quien llama programa la espera con [waitMs].
 * No es segura entre hilos: se usa solo desde el principal.
 */
class MoveThrottle(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val fastIntervalMs: Long = intervalMs,
    private val maxOutstanding: Int = 4,
    private val clock: () -> Long,
) {
    private var lastSentAt: Long? = null
    private var pending: SourcePoint? = null

    // Últimos movimientos enviados, en un buffer circular: el de secuencia n está en el hueco (n - 1) % HISTORY.
    private val histX = IntArray(HISTORY)
    private val histY = IntArray(HISTORY)
    private var sent = 0L
    private var confirmed = 0L

    init {
        require(intervalMs > 0) { "intervalMs debe ser > 0, era $intervalMs" }
        require(fastIntervalMs > 0) { "fastIntervalMs debe ser > 0, era $fastIntervalMs" }
        require(maxOutstanding > 0) { "maxOutstanding debe ser > 0, era $maxOutstanding" }
    }

    private val adaptive get() = fastIntervalMs < intervalMs
    private val outstanding get() = sent - confirmed

    /** Hay que dejar pasar [intervalMs] salvo que el servidor vaya al día, y entonces basta [fastIntervalMs]. */
    private fun canSend(now: Long, last: Long): Boolean {
        val elapsed = now - last
        return elapsed >= intervalMs || (elapsed >= fastIntervalMs && outstanding < maxOutstanding)
    }

    /** Nueva posición. Devuelve la que hay que enviar ya, o `null` si queda pendiente hasta que pase el intervalo. */
    fun offer(x: Int, y: Int): SourcePoint? {
        val now = clock()
        val last = lastSentAt
        val point = SourcePoint(x, y)
        if (last == null || canSend(now, last)) {
            lastSentAt = now
            pending = null
            return point
        }
        pending = point
        return null
    }

    /**
     * Milisegundos hasta que el pendiente pueda enviarse, o `null` si no hay ninguno. Con la realimentación activa se
     * acota a [MAX_WAIT_MS]: una confirmación puede adelantar el envío y quien espera debe reevaluar pronto.
     */
    fun waitMs(): Long? {
        if (pending == null) return null
        val target = if (adaptive && outstanding < maxOutstanding) fastIntervalMs else intervalMs
        val wait = (lastSentAt!! + target - clock()).coerceAtLeast(0)
        return if (adaptive) wait.coerceAtMost(MAX_WAIT_MS) else wait
    }

    /** El pendiente, si ya se puede enviar; `null` si no hay o aún es pronto. */
    fun due(): SourcePoint? {
        val point = pending ?: return null
        val now = clock()
        if (!canSend(now, lastSentAt!!)) return null
        pending = null
        lastSentAt = now
        return point
    }

    /** Se envió un `MoveTo` a (x, y), de cualquier origen: es el que luego [onCursor] puede confirmar. */
    fun recordSent(x: Int, y: Int) {
        val slot = (sent % HISTORY).toInt()
        histX[slot] = x
        histY[slot] = y
        sent++
    }

    /**
     * El cursor del PC está en (x, y) según el último fotograma. Si coincide con un movimiento enviado, ese y los
     * anteriores ya están ejecutados (el servidor los procesa en orden). Sin coincidencia no cambia nada.
     */
    fun onCursor(x: Int, y: Int) {
        var seq = sent
        val oldest = maxOf(confirmed + 1, sent - HISTORY + 1)
        while (seq >= oldest) {
            val slot = ((seq - 1) % HISTORY).toInt()
            if (histX[slot] == x && histY[slot] == y) {
                confirmed = seq
                return
            }
            seq--
        }
    }

    /** Sesión nueva o monitor distinto: lo enviado antes ya no sirve para interpretar el cursor. */
    fun reset() {
        lastSentAt = null
        pending = null
        sent = 0
        confirmed = 0
    }

    /** Se envió una posición por otra vía (un botón lleva la suya): descarta el pendiente, que ya sería antiguo. */
    fun noteSent() {
        pending = null
        lastSentAt = clock()
    }

    companion object {
        /**
         * ~16 envíos por segundo. El servidor de Unified Remote ejecuta cada acción en ~40 ms (medido: 182 movimientos
         * mandados en 3 s tardaban 7 s en ejecutarse, con o sin fotogramas de por medio), es decir, ~25 acciones por
         * segundo. Mandar más no mueve el cursor más rápido: forma una cola y el ratón va retrasado varios segundos.
         * Este ritmo deja margen para los clics, las teclas y la rueda.
         */
        const val DEFAULT_INTERVAL_MS = 60L

        /** Tope de [waitMs] con realimentación: cada cuánto reevalúa quien espera, por si llega una confirmación. */
        private const val MAX_WAIT_MS = 10L

        /** Cuántos movimientos enviados se recuerdan para buscar el cursor entre ellos. */
        private const val HISTORY = 64
    }
}
