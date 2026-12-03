-- URScreen.Clipboard: sincroniza el portapapeles del PC con la app UR Screen.
--
-- El servidor de Unified Remote no tiene API de portapapeles, así que el trabajo lo hace UrClipboard.exe (ventana
-- oculta con AddClipboardFormatListener). Este remote solo pasa mensajes entre la app y la carpeta de sesión.
-- El protocolo completo está en PROTOCOLO.md, en esta misma carpeta del repositorio.
--
-- Acciones:  start(chunk_kb, per_tick, max_mb)  arranca el programa auxiliar y el temporizador;
--            stop()                             los para;
--            ping()                             la app avisa de que sigue ahí (cada segundo);
--            put(id, kind, i, n, hash, data)    un trozo (base64) de un elemento que la app manda al PC.
-- Controles que recibe la app:
--   clip_ready   text = "1"                                   cuando el programa ya escucha el portapapeles.
--   clip_head    text = "<id> <kind> <n> <bytes> <hash>"      o "<id> skip 0 <bytes> <motivo>".
--   clip_chunk   text = base64 del trozo; x = id; y = índice.
--
-- Por qué la app avisa con `ping` en vez de que este remote mande un latido: cuando Android corta la red de una app en
-- segundo plano el servidor no se entera, y un temporizador que sigue haciendo `server.update` contra esa conexión
-- muerta falla con «Invalid socket» y, en las pruebas, acabó bloqueando al servidor entero («potential deadlock at
-- Manager::receiveFromConnection»). Así, este remote solo envía a la app cuando hay algo del PC que contar, y cuando la
-- app deja de dar señales no envía nada más. Los temporizadores solo se cancelan desde las acciones start y stop, nunca
-- desde dentro de su propia llamada.

local server = libs.server
local timer = libs.timer
local fs = libs.fs
local script = libs.script

local HERE = "C:\\ProgramData\\Unified Remote\\Remotes\\Custom\\URScreenClipboard\\"
local EXE = HERE .. "UrClipboard.exe"
local RUN = HERE .. "run\\"

local PUMP_MS = 30           -- cada cuánto se mira si hay trozos que mandar
local LIST_EVERY = 10        -- cada cuántas vueltas se lista out\ (300 ms): el listado cuesta, los trozos no
local TRASH_PER_PUMP = 40    -- trozos abandonados que se borran por vuelta, como mucho
local PING_TIMEOUT_MS = 6000 -- sin `ping` de la app durante este tiempo, la sesión se da por perdida
local MAX_PUMP_ERRORS = 20   -- vueltas seguidas con error antes de dar la sesión por perdida

local session_dir = nil
local counter = 0
local pump_id = -1
local running = false
local ready_sent = false
local pumps = 0
local pump_errors = 0
local last_id = 0          -- último id del PC que ya se ha tomado (mandado o saltado)
local sending = nil        -- { id, n, next } mientras se manda la tanda de trozos de un elemento
local per_tick = 4
local trash = {}           -- rutas de trozos abandonados, pendientes de borrar
local last_ping = 0

local function log(msg)
	pcall(function () libs.log.info("URScreen.Clipboard: " .. msg) end)
end

local function now()
	local ok, v = pcall(timer.time) -- milisegundos
	return ok and tonumber(v) or 0
end

local function mkdir(path)
	if not fs.exists(path) then
		pcall(function () script.shell("mkdir \"" .. path .. "\"") end)
	end
end

local function int(v, def)
	local n = tonumber(v)
	if not n then return def end
	return math.floor(n)
end

-- Da la sesión por terminada sin tocar los temporizadores: pide parar al programa auxiliar y deja de mandar a la app.
local function end_session(motivo)
	if not running then return end
	running = false
	sending = nil
	trash = {}
	if session_dir then pcall(function () fs.write(session_dir .. "stop", "1") end) end
	log("sesión terminada: " .. motivo)
end

-- Mayor id de los .head de out\ (o nil). El PC solo deja el último elemento, así que la lista es corta.
local function newest_head()
	local best = nil
	pcall(function ()
		local names = fs.files(session_dir .. "out\\") or {}
		for _, v in pairs(names) do
			local n = string.match(tostring(v), "(%d+)%.head$")
			if n then
				n = tonumber(n)
				if best == nil or n > best then best = n end
			end
		end
	end)
	return best
end

-- Toma la cabecera del elemento id: la manda a la app y, si el elemento tiene trozos, deja preparada la tanda.
local function take_head(id)
	local path = session_dir .. "out\\" .. string.format("%d", id) .. ".head"
	local ok, text = pcall(fs.read, path)
	pcall(fs.delete, path)
	if not ok or not text then return end
	local hid, kind, n, bytes, hash = string.match(tostring(text), "^(%d+) (%S+) (%d+) (%d+) (%S+)")
	if not hid or tonumber(hid) ~= id then
		log("cabecera mal formada, se descarta")
		return
	end
	last_id = id
	-- En skip, el último campo es el motivo (toolarge, empty, error): no hay trozos.
	server.update({ id = "clip_head", text = string.format("%d %s %s %s %s", id, kind, n, bytes, hash) })
	n = tonumber(n)
	if kind == "skip" or n == 0 then
		log(string.format("out id=%d skip %s bytes=%s", id, hash, bytes))
		return
	end
	sending = { id = id, n = n, next = 0 }
	log(string.format("out id=%d kind=%s bytes=%s n=%d", id, kind, bytes, n))
end

-- Manda como mucho per_tick trozos. Si falta alguno (el PC lo ha borrado), se abandona el elemento.
local function send_next()
	local s = sending
	local sent = 0
	local dir = session_dir .. "out\\"
	while sent < per_tick and s.next < s.n do
		local path = dir .. string.format("%d_%d.bin", s.id, s.next)
		local ok, data = pcall(fs.read, path)
		if not ok or not data or #data == 0 then
			log(string.format("trozo %d del elemento %d desaparecido, se abandona", s.next, s.id))
			sending = nil
			return
		end
		server.update({ id = "clip_chunk", text = libs.data.tobase64(data), x = s.id, y = s.next })
		pcall(fs.delete, path)
		s.next = s.next + 1
		sent = sent + 1
	end
	if s.next >= s.n then sending = nil end
end

-- Abandona la tanda en curso: sus trozos pendientes se borran poco a poco (en trash).
local function abandon(motivo)
	local s = sending
	if not s then return end
	local dir = session_dir .. "out\\"
	for i = s.next, s.n - 1 do
		table.insert(trash, dir .. string.format("%d_%d.bin", s.id, i))
	end
	sending = nil
	log(string.format("abandono el elemento %d: %s", s.id, motivo))
end

local function drain_trash()
	local k = 0
	while #trash > 0 and k < TRASH_PER_PUMP do
		pcall(fs.delete, table.remove(trash))
		k = k + 1
	end
end

local function pump_once()
	pumps = pumps + 1
	if now() - last_ping > PING_TIMEOUT_MS then
		end_session("la app dejó de avisar")
		return
	end
	if not ready_sent and fs.exists(session_dir .. "ready") then
		ready_sent = true
		server.update({ id = "clip_ready", text = "1" })
		log("el programa auxiliar ya escucha el portapapeles")
	end
	if pumps % LIST_EVERY == 0 then
		local newest = newest_head()
		if newest and newest > last_id then
			-- Una cabecera más nueva que la que se manda: la vieja se abandona.
			abandon("llega un elemento más nuevo")
			take_head(newest)
		end
	end
	if sending then send_next() end
	drain_trash()
end

local function pump()
	if not running then return end
	local ok, err = pcall(pump_once)
	if ok then
		pump_errors = 0
		return
	end
	pump_errors = pump_errors + 1
	if pump_errors == 1 then log("error en el envío: " .. tostring(err)) end
	if pump_errors >= MAX_PUMP_ERRORS then end_session("la app ya no contesta") end
end

-- Para temporizador y sesión. Solo se llama desde las acciones, nunca desde la llamada del propio temporizador.
local function stop_all()
	if pump_id >= 0 then timer.cancel(pump_id); pump_id = -1 end
	end_session("stop")
end

events.blur = function ()
	pcall(stop_all)
end

actions.start = function (chunk_kb, pt, max_mb)
	pcall(stop_all)
	-- Limpia lo de sesiones anteriores y abre una carpeta nueva.
	pcall(function () script.shell("rmdir /s /q \"" .. RUN .. "\"") end)
	mkdir(RUN)
	counter = counter + 1
	session_dir = RUN .. string.format("s%d_%d", counter, math.random(100000, 999999)) .. "\\"
	mkdir(session_dir)
	mkdir(session_dir .. "in")
	mkdir(session_dir .. "out")
	-- Solo se corrigen valores imposibles (0 o negativos); los demás los decide la app tal cual.
	local kb = math.max(3, int(chunk_kb, 48))
	kb = kb - kb % 3 -- múltiplo de 3, como en el protocolo
	per_tick = math.max(1, int(pt, 4))
	if per_tick > 50 then per_tick = 50 end -- tope de seguridad: 50 trozos de ~64 KB por vuelta frenarían al servidor
	local mb = math.max(1, int(max_mb, 50))
	ready_sent = false
	pumps = 0
	pump_errors = 0
	last_id = 0
	sending = nil
	trash = {}
	last_ping = now()
	running = true
	pcall(function () fs.write(session_dir .. "alive", "1") end)
	-- script.shell espera a que se cierre la salida del comando, y un proceso lanzado con `start` hereda esa tubería:
	-- el remote se quedaría bloqueado mientras viviera el programa. Start-Process de PowerShell no la hereda.
	pcall(function ()
		script.shell(
			"powershell -NoProfile -NonInteractive -Command \"Start-Process -FilePath '" .. EXE ..
			"' -ArgumentList '\\\"" .. string.sub(session_dir, 1, -2) .. "\\\" " ..
			string.format("%d %d", kb, mb) .. "' -WindowStyle Hidden\"")
	end)
	pump_id = timer.interval(pump, PUMP_MS)
	log(string.format("start chunk=%dKB per_tick=%d max=%dMB", kb, per_tick, mb))
end

actions.stop = function ()
	pcall(stop_all)
end

-- La app avisa cada segundo de que sigue ahí; el programa auxiliar termina si el fichero `alive` deja de tocarse.
actions.ping = function ()
	if not running or not session_dir then return end
	last_ping = now()
	pcall(function () fs.write(session_dir .. "alive", "1") end)
end

-- Un trozo de un elemento de la app. Los trozos llegan en orden; el último (i == n-1) escribe el .done, que es lo que
-- mira el programa auxiliar.
actions.put = function (id, kind, i, n, hash, data)
	if not running or not session_dir then return end
	last_ping = now() -- recibir datos de la app también es una señal de vida
	local iid, ii, nn = int(id, -1), int(i, -1), int(n, 0)
	kind = tostring(kind or "")
	hash = string.lower(tostring(hash or ""))
	if iid < 1 or ii < 0 or nn < 1 or ii >= nn or nn > 1000000 then
		log("put descartado: índices no válidos")
		return
	end
	if kind ~= "text" and kind ~= "image" and kind ~= "files" then
		log("put descartado: tipo no válido")
		return
	end
	if #hash ~= 64 or not string.match(hash, "^%x+$") then
		log("put descartado: hash no válido")
		return
	end
	local dir = session_dir .. "in\\"
	local ok = pcall(fs.write, dir .. string.format("%d_%d.b64", iid, ii), tostring(data or ""))
	if not ok then
		log(string.format("put: no se pudo escribir el trozo %d del elemento %d", ii, iid))
		return
	end
	if ii == 0 then log(string.format("put id=%d kind=%s n=%d", iid, kind, nn)) end
	if ii == nn - 1 then
		pcall(fs.write, dir .. string.format("%d.done", iid), kind .. " " .. string.format("%d", nn) .. " " .. hash)
		log(string.format("put id=%d completo", iid))
	end
end
