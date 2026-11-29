-- URScreen.Audio: pasa a la app UR Screen el audio que suena en el PC.
--
-- El servidor de Unified Remote no transmite audio, así que este remote lo hace con UrAudioCapture.exe (captura
-- WASAPI en «loopback»), que deja el audio en trozos de 20 ms dentro de una carpeta de trabajo. Aquí se leen esos
-- trozos y se mandan a la app dentro del control `audio`, por la misma conexión autenticada con la que la app habla
-- con el servidor: no se abre ningún puerto nuevo. Van en base64, dentro de la propiedad `text`.
--
-- Acciones:  start(factor, chunkMs)  arranca la captura y la emisión;  stop()  las para.
-- Controles que recibe la app:
--   audio_format  text = "<frecuencia> <canales> <bits>"   al empezar, cuando se sabe el formato.
--   audio_alive   text = "1"                               cada segundo, mientras dura la emisión.
--   audio         text = base64 de trozos seguidos [seq u32][bytes u16][PCM 16 bits]; x = primer seq, y = cuántos trozos.

local server = libs.server
local timer = libs.timer
local fs = libs.fs
local script = libs.script

local HERE = "C:\\ProgramData\\Unified Remote\\Remotes\\Custom\\URScreenAudio\\"
local EXE = HERE .. "UrAudioCapture.exe"
local RUN = HERE .. "run\\"

local PUMP_MS = 30        -- cada cuánto se mira si hay trozos nuevos
local MAX_PER_PUMP = 25   -- tope por envío (500 ms de audio): si el servidor se atrasa, se salta lo viejo
local LATE_MS = 300       -- un pump que llega con más retraso que esto se anota en el log

-- Cada emisión usa su propia carpeta: así un capturador que no hubiera llegado a enterarse de que paró no se
-- mezcla con el siguiente (a él le desaparece la carpeta y termina).
local session_dir = nil
local counter = 0
local pump_id = -1
local beat_id = -1
local running = false
local announced = false
local last_seq = -1
local last_pump = 0

local function log(msg)
	pcall(function () libs.log.info("URScreen.Audio: " .. msg) end)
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

-- Nombres de fichero de la carpeta que son trozos, como números de secuencia ordenados.
local function chunk_seqs()
	local seqs = {}
	pcall(function ()
		local names = fs.files(session_dir) or {}
		for _, v in pairs(names) do
			local n = string.match(tostring(v), "c(%d+)%.bin$")
			if n then table.insert(seqs, tonumber(n)) end
		end
	end)
	table.sort(seqs)
	return seqs
end

local function announce_format()
	if announced then return end
	local f = session_dir .. "format.txt"
	if fs.exists(f) then
		local text = fs.read(f)
		if text and text ~= "" then
			announced = true
			server.update({ id = "audio_format", text = text })
		end
	end
end

local function pump()
	if not running then return end
	local t0 = now()
	if last_pump > 0 and t0 - last_pump > LATE_MS then
		log(string.format("el servidor tardó %d ms en volver a ejecutar el envío de audio", t0 - last_pump))
	end
	last_pump = t0
	announce_format()
	if not announced then return end
	local pending = {}
	for _, s in ipairs(chunk_seqs()) do
		if s > last_seq then table.insert(pending, s) end
	end
	if #pending == 0 then return end
	-- Si el servidor se atrasó, se descarta lo más viejo: el audio atrasado no sirve.
	local first = 1
	if #pending > MAX_PER_PUMP then first = #pending - MAX_PER_PUMP + 1 end
	local parts = {}
	local first_used = nil
	for i = first, #pending do
		-- Un trozo puede haber desaparecido entre listar y leer (el capturador borra los viejos).
		local ok, data = pcall(fs.read, session_dir .. "c" .. pending[i] .. ".bin")
		if ok and data and #data > 6 then
			table.insert(parts, data)
			first_used = first_used or pending[i]
		end
	end
	last_seq = pending[#pending]
	if #parts > 0 then
		-- En base64 y como texto: la propiedad `image` el servidor la trata como ruta o URI y, con bytes cualesquiera,
		-- falla en una parte de los envíos (y esos trozos se pierden).
		server.update({ id = "audio", text = libs.data.tobase64(table.concat(parts)), x = first_used, y = #parts })
	end
end

-- Cada segundo: avisa a UrAudioCapture.exe de que sigue habiendo alguien y le dice a la app que seguimos aquí
-- (con el PC en silencio no hay trozos que mandar y la app daría la conexión por muerta).
local function beat()
	if not running then return end
	pcall(function () fs.write(session_dir .. "alive", "1") end)
	server.update({ id = "audio_alive", text = "1" })
end

local function stop_all()
	local was_running = running
	running = false
	if pump_id >= 0 then timer.cancel(pump_id); pump_id = -1 end
	if beat_id >= 0 then timer.cancel(beat_id); beat_id = -1 end
	if was_running and session_dir then pcall(function () fs.write(session_dir .. "stop", "1") end) end
end

events.blur = function ()
	pcall(stop_all)
end

actions.start = function (factor, chunk_ms)
	stop_all()
	-- Limpia lo de emisiones anteriores y abre una carpeta nueva.
	pcall(function () script.shell("rmdir /s /q \"" .. RUN .. "\"") end)
	mkdir(RUN)
	counter = counter + 1
	session_dir = RUN .. "s" .. counter .. "_" .. tostring(math.random(100000, 999999)) .. "\\"
	mkdir(session_dir)
	last_seq = -1
	last_pump = 0
	announced = false
	running = true
	beat()
	local f = tostring(tonumber(factor) or 2)
	local c = tostring(tonumber(chunk_ms) or 20)
	-- script.shell espera a que se cierre la salida del comando, y un proceso lanzado con `start` hereda esa tubería:
	-- el remote se quedaría bloqueado mientras viviera el capturador. Start-Process de PowerShell no la hereda.
	pcall(function ()
		script.shell(
			"powershell -NoProfile -NonInteractive -Command \"Start-Process -FilePath '" .. EXE ..
			"' -ArgumentList '\\\"" .. string.sub(session_dir, 1, -2) .. "\\\" " .. f .. " " .. c .. "' -WindowStyle Hidden\"")
	end)
	beat_id = timer.interval(beat, 1000)
	pump_id = timer.interval(pump, PUMP_MS)
	log("start factor=" .. f .. " chunk=" .. c)
end

actions.stop = function ()
	stop_all()
	log("stop")
end
