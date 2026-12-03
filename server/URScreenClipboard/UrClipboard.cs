// Sincroniza el portapapeles de Windows con la app UR Screen. Lo lanza el remote URScreen.Clipboard y lo para.
// Se compila con el csc.exe que trae Windows (C# 5): ver Install.ps1. El protocolo completo está en PROTOCOLO.md.
//
//   UrClipboard.exe <carpeta de sesión> <chunk_kb> <max_mb>
//
// La carpeta de sesión tiene:
//   in\     lo que manda la app: <id>_<i>.b64 (trozos en base64) y <id>.done («<kind> <n> <hash>», lo último).
//           Este programa los junta, comprueba el SHA-256 y, si coincide, pone el elemento en el portapapeles.
//   out\    lo que manda este programa: <id>_<i>.bin (trozos binarios) y <id>.head («<id> <kind> <n> <bytes> <hash>»,
//           lo último). Solo cuenta el último elemento: al publicar uno nuevo se borran los anteriores.
//   ready   lo crea este programa cuando ya escucha el portapapeles.
//   alive   lo toca el remote cada segundo. Si no se toca en más de 6 s (10 s mientras no exista), este programa termina.
//   stop    si aparece, este programa termina. También termina si desaparece la carpeta de sesión.
//   clip.log  solo tamaños, tipos y hashes cortos: nunca el contenido del portapapeles ni nombres de fichero.
//
// Los ficheros se envían como un ZIP (rutas relativas con «/») y se reciben descomprimidos en
// %TEMP%\URScreen\clip\<id>\ (nombres saneados, sin salir de esa carpeta).

using System;
using System.Collections.Generic;
using System.Collections.Specialized;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.IO.Compression;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows.Forms;

static class Program
{
    const int WM_CLIPBOARDUPDATE = 0x031D;
    const string SENSITIVE = "ExcludeClipboardContentFromMonitorProcessing";
    const long TEXT_MAX = 1024 * 1024;     // tope fijo para text
    const int RECENT_MAX = 8;              // hashes recordados para el anti-eco
    const int MAX_ENTRIES = 2000;          // entradas máximas al descomprimir
    const int STRIP_SECONDS = 3;           // un .done a medias o con trozos que faltan se descarta a los 3 s
    const int ORPHAN_SECONDS = 10;         // trozos sin .done se borran a los 10 s
    static readonly DateTime ZIP_MIN = new DateTime(1980, 1, 1);
    static readonly DateTime ZIP_MAX = new DateTime(2107, 12, 31, 23, 59, 58);

    static string sessionDir, inDir, outDir;
    static int chunkBytes;
    static long maxBytes;
    static DateTime startedAt;
    static int nextId = 0;
    static string lastSent = "";
    static readonly List<string> recent = new List<string>();
    static readonly Dictionary<int, DateTime> firstSeen = new Dictionary<int, DateTime>();
    static DateTime lastCleanup = DateTime.MinValue;
    static Listener listener;
    static Timer calm;
    static Timer tick;
    static bool quitting;

    [DllImport("user32.dll", SetLastError = true)]
    static extern bool AddClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll", SetLastError = true)]
    static extern bool RemoveClipboardFormatListener(IntPtr hwnd);

    [STAThread]
    static int Main(string[] args)
    {
        if (args.Length < 3) return 2;
        int chunkKb, maxMb;
        if (!int.TryParse(args[1], out chunkKb) || !int.TryParse(args[2], out maxMb)) return 2;
        sessionDir = Path.GetFullPath(args[0]).TrimEnd('\\');
        if (!Directory.Exists(sessionDir)) return 2;
        chunkKb = Math.Max(3, chunkKb / 3 * 3);   // múltiplo de 3, como en el protocolo
        chunkBytes = chunkKb * 1024;
        maxBytes = (long)Math.Max(1, maxMb) * 1024 * 1024;
        inDir = Path.Combine(sessionDir, "in");
        outDir = Path.Combine(sessionDir, "out");
        startedAt = DateTime.UtcNow;
        try
        {
            Directory.CreateDirectory(inDir);
            Directory.CreateDirectory(outDir);
            Log("start chunk=" + chunkKb + "KB max=" + maxMb + "MB");
            RunUi();
            return 0;
        }
        catch (Exception e)
        {
            Log("error fatal: " + e.GetType().Name);
            return 1;
        }
    }

    static void RunUi()
    {
        // Ventana de mensajes oculta (sin pantalla ni barra de tareas) para recibir WM_CLIPBOARDUPDATE.
        listener = new Listener();
        if (!AddClipboardFormatListener(listener.Handle)) throw new InvalidOperationException("AddClipboardFormatListener");

        // Espera de calma: 200 ms sin cambios antes de leer el portapapeles.
        calm = new Timer();
        calm.Interval = 200;
        calm.Tick += delegate { calm.Stop(); SafeRun(OnClipboardChanged, "cambio"); };

        tick = new Timer();
        tick.Interval = 100;
        tick.Tick += delegate { SafeRun(OnTick, "vigilancia"); };

        CleanTemp();
        File.WriteAllText(Path.Combine(sessionDir, "ready"), "1");
        tick.Start();
        Application.Run(new ApplicationContext());

        tick.Stop();
        calm.Stop();
        RemoveClipboardFormatListener(listener.Handle);
        listener.DestroyHandle();
    }

    static void SafeRun(Action accion, string que)
    {
        try { accion(); }
        catch (Exception e) { Log(que + ": " + e.GetType().Name); }
    }

    // Ventana oculta que solo sirve para recibir el mensaje del portapapeles.
    sealed class Listener : NativeWindow
    {
        public Listener()
        {
            CreateParams cp = new CreateParams();
            cp.Parent = new IntPtr(-3); // HWND_MESSAGE
            CreateHandle(cp);
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == WM_CLIPBOARDUPDATE)
            {
                calm.Stop();
                calm.Start();
            }
            base.WndProc(ref m);
        }
    }

    static void OnTick()
    {
        if (quitting) return;
        if (!Directory.Exists(sessionDir)) { Quit("carpeta de sesión desaparecida"); return; }
        if (File.Exists(Path.Combine(sessionDir, "stop"))) { Quit("stop"); return; }
        string alive = Path.Combine(sessionDir, "alive");
        if (File.Exists(alive))
        {
            if ((DateTime.UtcNow - File.GetLastWriteTimeUtc(alive)).TotalSeconds > 6) { Quit("alive sin tocar"); return; }
        }
        else if ((DateTime.UtcNow - startedAt).TotalSeconds > 10) { Quit("sin alive"); return; }

        ScanIn();
        if ((DateTime.UtcNow - lastCleanup).TotalHours > 1) CleanTemp();
    }

    static void Quit(string motivo)
    {
        if (quitting) return;
        quitting = true;
        Log("fin: " + motivo);
        Application.ExitThread();
    }

    // ---------------------------------------------------------------- entrada: app -> PC (in\)

    static void ScanIn()
    {
        string[] names = Directory.GetFiles(inDir);
        var ids = new List<int>();
        var trozos = new List<string>();
        foreach (string f in names)
        {
            string nombre = Path.GetFileName(f);
            Match m = Regex.Match(nombre, @"^(\d{1,9})\.done$");
            if (m.Success) { ids.Add(int.Parse(m.Groups[1].Value)); continue; }
            if (Regex.IsMatch(nombre, @"^\d{1,9}_\d{1,9}\.b64$")) trozos.Add(f);
        }

        // Por orden de id (no el de Directory.GetFiles, que da 10.done antes que 9.done): el más nuevo se aplica último.
        ids.Sort();
        foreach (string f in trozos)
        {
            // Trozos sin su .done que llevan demasiado parados: la app ya no los va a terminar.
            string id = Path.GetFileName(f).Split('_')[0];
            if (File.Exists(Path.Combine(inDir, id + ".done"))) continue;
            try
            {
                if ((DateTime.UtcNow - File.GetLastWriteTimeUtc(f)).TotalSeconds > ORPHAN_SECONDS) File.Delete(f);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }

        foreach (int id in ids)
        {
            try { ProcessIn(id); }
            catch (Exception e) { Log("in " + id + ": " + e.GetType().Name); }
        }
    }

    static void ProcessIn(int id)
    {
        string kind, hash;
        int n;
        bool headOk = ParseDone(ReadTextOrNull(Path.Combine(inDir, id + ".done")), out kind, out n, out hash);
        bool complete = headOk;
        bool tooBig = false;
        using (MemoryStream ms = new MemoryStream())
        {
            long cap = kind == "text" ? TEXT_MAX : maxBytes;
            if (headOk)
            {
                for (int i = 0; i < n; i++)
                {
                    string b64 = ReadTextOrNull(Path.Combine(inDir, id + "_" + i + ".b64"));
                    byte[] part = null;
                    if (b64 != null)
                    {
                        try { part = Convert.FromBase64String(b64.Trim()); }
                        catch (FormatException) { part = null; }
                    }
                    if (part == null) { complete = false; break; }
                    ms.Write(part, 0, part.Length);
                    if (ms.Length > cap) { tooBig = true; break; }
                }
            }
            if (tooBig) { Discard(id, "tamaño por encima del tope"); return; }
            if (!complete)
            {
                if (Expired(id)) Discard(id, headOk ? "trozos incompletos" : "cabecera incompleta");
                return;
            }

            byte[] data = ms.ToArray();
            if (Sha256Hex(data) != hash) { Discard(id, "hash no coincide"); return; }
            try { Apply(id, kind, data); }
            catch (Exception e) { Discard(id, "no se pudo aplicar (" + e.GetType().Name + ")"); return; }
            Log("in " + id + " " + kind + " bytes=" + data.Length + " n=" + n + " ok");
            CleanupIn(id);
        }
    }

    static bool ParseDone(string line, out string kind, out int n, out string hash)
    {
        kind = null; n = 0; hash = null;
        if (line == null) return false;
        string[] p = line.Trim().Split(' ');
        if (p.Length != 3) return false;
        if (p[0] != "text" && p[0] != "image" && p[0] != "files") return false;
        if (!int.TryParse(p[1], out n) || n < 1 || n > 1000000) return false;
        string h = p[2].ToLowerInvariant();
        if (h.Length != 64) return false;
        foreach (char c in h)
        {
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        kind = p[0];
        hash = h;
        return true;
    }

    static bool Expired(int id)
    {
        DateTime primera;
        if (!firstSeen.TryGetValue(id, out primera))
        {
            firstSeen[id] = DateTime.UtcNow;
            return false;
        }
        return (DateTime.UtcNow - primera).TotalSeconds > STRIP_SECONDS;
    }

    static void Discard(int id, string motivo)
    {
        Log("in " + id + " descartado: " + motivo);
        CleanupIn(id);
    }

    static void CleanupIn(int id)
    {
        firstSeen.Remove(id);
        string prefijo = id + "_";
        try
        {
            foreach (string f in Directory.GetFiles(inDir))
            {
                string nombre = Path.GetFileName(f);
                if ((nombre.StartsWith(prefijo) && nombre.EndsWith(".b64")) || nombre == id + ".done")
                {
                    try { File.Delete(f); } catch (IOException) { }
                }
            }
        }
        catch (IOException) { }
    }

    static void Apply(int id, string kind, byte[] data)
    {
        if (kind == "text") ApplyText(data);
        else if (kind == "image") ApplyImage(data);
        else ApplyFiles(id, data);
    }

    static void ApplyText(byte[] data)
    {
        string text = new UTF8Encoding(false, true).GetString(data); // lanza si no es UTF-8 válido
        text = text.Replace("\r\n", "\n").Replace("\n", "\r\n");
        // Se recuerda el hash de lo que queda en Windows, para no reenviarlo cuando el propio cambio llegue.
        Remember(Sha256Hex(new UTF8Encoding(false).GetBytes(text)));
        DataObject d = new DataObject();
        d.SetData(DataFormats.UnicodeText, text);
        SetClipboard(d);
    }

    static void ApplyImage(byte[] data)
    {
        Bitmap bmp;
        using (MemoryStream src = new MemoryStream(data))
        using (Image img = Image.FromStream(src))
        {
            bmp = new Bitmap(img);
        }
        byte[] png;
        using (MemoryStream dst = new MemoryStream())
        {
            bmp.Save(dst, ImageFormat.Png);
            png = dst.ToArray();
        }
        // Se pone el mapa de bits y el formato «PNG» con los mismos bytes que se van a leer de vuelta.
        Remember(Sha256Hex(png));
        DataObject d = new DataObject();
        d.SetData(DataFormats.Bitmap, bmp);
        d.SetData("PNG", false, new MemoryStream(png));
        SetClipboard(d);
    }

    static void ApplyFiles(int id, byte[] zip)
    {
        string root = Path.Combine(Path.GetTempPath(), "URScreen", "clip", id.ToString());
        try
        {
            if (Directory.Exists(root)) Directory.Delete(root, true);
            Directory.CreateDirectory(root);
            Unzip(zip, root);
        }
        catch (Exception)
        {
            TryDeleteDir(root);
            throw;
        }

        var tops = new List<string>(Directory.GetFileSystemEntries(root));
        if (tops.Count == 0) throw new InvalidDataException("sin elementos");
        SortByName(tops);
        long total;
        byte[] rebuilt = WriteZip(CollectFiles(tops, out total));
        Remember(Sha256Hex(rebuilt));
        StringCollection sc = new StringCollection();
        foreach (string t in tops) sc.Add(t);
        DataObject d = new DataObject();
        d.SetFileDropList(sc);
        SetClipboard(d);
    }

    // Descomprime el ZIP en root. Nunca escribe fuera de root: cada nombre se sanea y se comprueba la ruta final.
    static void Unzip(byte[] data, string root)
    {
        string rootFull = Path.GetFullPath(root).TrimEnd('\\') + "\\";
        long total = 0;
        byte[] buf = new byte[65536];
        using (ZipArchive za = new ZipArchive(new MemoryStream(data), ZipArchiveMode.Read))
        {
            if (za.Entries.Count > MAX_ENTRIES) throw new InvalidDataException("demasiadas entradas");
            foreach (ZipArchiveEntry e in za.Entries)
            {
                string rel = SanitizeEntryName(e.FullName);
                if (rel == null) continue;
                string dest = Path.GetFullPath(Path.Combine(root, rel));
                if (!dest.StartsWith(rootFull, StringComparison.OrdinalIgnoreCase)) continue;
                if (e.FullName.EndsWith("/") || e.FullName.EndsWith("\\"))
                {
                    Directory.CreateDirectory(dest);
                    continue;
                }
                Directory.CreateDirectory(Path.GetDirectoryName(dest));
                using (Stream src = e.Open())
                using (FileStream dst = new FileStream(dest, FileMode.Create, FileAccess.Write))
                {
                    int r;
                    while ((r = src.Read(buf, 0, buf.Length)) > 0)
                    {
                        total += r;
                        if (total > maxBytes) throw new InvalidDataException("pasa el tope descomprimido");
                        dst.Write(buf, 0, r);
                    }
                }
                File.SetLastWriteTime(dest, e.LastWriteTime.DateTime);
            }
        }
    }

    // Rutas relativas seguras: sin «..», sin rutas absolutas ni letras de unidad, sin caracteres no válidos.
    // Devuelve null si no queda ningún segmento.
    static string SanitizeEntryName(string name)
    {
        var partes = new List<string>();
        foreach (string seg0 in name.Replace('\\', '/').Split('/'))
        {
            if (seg0.Length == 0 || seg0 == "." || seg0 == "..") continue;
            string seg = ReplaceInvalid(seg0).TrimEnd(' ', '.');
            if (seg.Length == 0) seg = "_";
            if (IsReservedName(seg)) seg = "_" + seg;
            partes.Add(seg);
        }
        return partes.Count == 0 ? null : string.Join("\\", partes);
    }

    static string ReplaceInvalid(string s)
    {
        char[] invalidos = Path.GetInvalidFileNameChars();
        StringBuilder sb = new StringBuilder(s.Length);
        foreach (char c in s) sb.Append(Array.IndexOf(invalidos, c) >= 0 ? '_' : c);
        return sb.ToString();
    }

    static bool IsReservedName(string seg)
    {
        int punto = seg.IndexOf('.');
        string b = (punto >= 0 ? seg.Substring(0, punto) : seg).ToUpperInvariant();
        if (b == "CON" || b == "PRN" || b == "AUX" || b == "NUL") return true;
        return b.Length == 4 && (b.StartsWith("COM") || b.StartsWith("LPT")) && b[3] >= '1' && b[3] <= '9';
    }

    // ---------------------------------------------------------------- salida: PC -> app (out\)

    static void OnClipboardChanged()
    {
        if (quitting) return;
        Item it;
        try { it = WithRetry<Item>(ReadClipboard); }
        catch (ExternalException)
        {
            Log("portapapeles bloqueado por otra aplicación, no se manda");
            return;
        }
        catch (Exception e)
        {
            Log("lectura fallida: " + e.GetType().Name);
            Publish(Item.Skipped("error", 0));
            return;
        }
        if (it == null) return;

        if (it.Skip == null)
        {
            if (recent.Contains(it.Hash)) { Log("eco ignorado " + it.Kind + " " + Hash8(it.Hash)); return; }
            if (it.Hash == lastSent) { Log("repetido, no se manda " + it.Kind + " " + Hash8(it.Hash)); return; }
            lastSent = it.Hash;
        }
        Publish(it);
    }

    // Reintenta 5 veces (cada 100 ms) mientras otra aplicación tiene el portapapeles abierto.
    static T WithRetry<T>(Func<T> f)
    {
        for (int reintento = 0; ; reintento++)
        {
            try { return f(); }
            catch (ExternalException)
            {
                if (reintento >= 5) throw;
                System.Threading.Thread.Sleep(100);
            }
        }
    }

    sealed class Item
    {
        public string Kind;      // text | image | files (null si es skip)
        public byte[] Data;
        public string Hash;
        public string Skip;      // toolarge | empty | error (null si hay datos)
        public long Size;

        public static Item Skipped(string motivo, long size)
        {
            Item it = new Item();
            it.Skip = motivo;
            it.Size = size;
            return it;
        }

        public static Item Of(string kind, byte[] data)
        {
            Item it = new Item();
            it.Kind = kind;
            it.Data = data;
            it.Hash = Sha256Hex(data);
            it.Size = data.Length;
            return it;
        }
    }

    // Texto, imagen o ficheros, por ese orden de prioridad para los ficheros. Devuelve null si no hay nada que mandar.
    static Item ReadClipboard()
    {
        if (Clipboard.ContainsData(SENSITIVE)) return null;
        if (Clipboard.ContainsFileDropList())
        {
            var tops = new List<string>();
            foreach (string p in Clipboard.GetFileDropList()) tops.Add(p);
            return ReadFiles(tops);
        }
        if (Clipboard.ContainsText(TextDataFormat.UnicodeText)) return ReadText(Clipboard.GetText(TextDataFormat.UnicodeText));
        if (Clipboard.ContainsData("PNG") || Clipboard.ContainsImage()) return ReadImage();
        return null;
    }

    static Item ReadText(string text)
    {
        if (text.Length == 0) return Item.Skipped("empty", 0);
        byte[] b = new UTF8Encoding(false).GetBytes(text);
        if (b.Length > TEXT_MAX) return Item.Skipped("toolarge", b.Length);
        return Item.Of("text", b);
    }

    static Item ReadImage()
    {
        byte[] png = null;
        if (Clipboard.ContainsData("PNG"))
        {
            object o = Clipboard.GetData("PNG");
            Stream s = o as Stream;
            if (s != null)
            {
                using (MemoryStream ms = new MemoryStream())
                {
                    s.CopyTo(ms);
                    png = ms.ToArray();
                }
            }
            else if (o is byte[]) png = (byte[])o;
        }
        if (png == null)
        {
            using (Image img = Clipboard.GetImage())
            {
                if (img == null) return null;
                using (MemoryStream ms = new MemoryStream())
                {
                    img.Save(ms, ImageFormat.Png);
                    png = ms.ToArray();
                }
            }
        }
        if (png.Length == 0) return Item.Skipped("empty", 0);
        if (png.Length > maxBytes) return Item.Skipped("toolarge", png.Length);
        return Item.Of("image", png);
    }

    static Item ReadFiles(List<string> tops)
    {
        long total;
        List<ZipItem> items = CollectFiles(tops, out total);
        if (total > maxBytes) return Item.Skipped("toolarge", total);
        if (items.Count == 0) return Item.Skipped("empty", 0);
        return Item.Of("files", WriteZip(items));
    }

    static void Publish(Item it)
    {
        nextId++;
        int id = nextId;
        ClearOut();
        if (it.Skip != null)
        {
            WriteAtomic(Path.Combine(outDir, id + ".head"), id + " skip 0 " + it.Size + " " + it.Skip);
            Log("out " + id + " skip " + it.Skip + " bytes=" + it.Size);
            return;
        }
        int n = (it.Data.Length + chunkBytes - 1) / chunkBytes;
        for (int i = 0; i < n; i++)
        {
            int off = i * chunkBytes;
            int len = Math.Min(chunkBytes, it.Data.Length - off);
            byte[] part = new byte[len];
            Buffer.BlockCopy(it.Data, off, part, 0, len);
            WriteAtomicBytes(Path.Combine(outDir, id + "_" + i + ".bin"), part);
        }
        // La cabecera va al final: el remote no ve el elemento hasta que están todos los trozos.
        WriteAtomic(Path.Combine(outDir, id + ".head"), id + " " + it.Kind + " " + n + " " + it.Data.Length + " " + it.Hash);
        Log("out " + id + " " + it.Kind + " bytes=" + it.Data.Length + " n=" + n + " hash=" + Hash8(it.Hash));
    }

    static void ClearOut()
    {
        foreach (string f in Directory.GetFiles(outDir))
        {
            try { File.Delete(f); } catch (IOException) { }
        }
    }

    static void WriteAtomic(string path, string text)
    {
        WriteAtomicBytes(path, Encoding.ASCII.GetBytes(text));
    }

    static void WriteAtomicBytes(string path, byte[] bytes)
    {
        string tmp = path + ".tmp";
        File.WriteAllBytes(tmp, bytes);
        if (File.Exists(path)) File.Delete(path);
        File.Move(tmp, path);
    }

    // ---------------------------------------------------------------- ficheros <-> ZIP

    sealed class ZipItem
    {
        public string Name;   // ruta dentro del ZIP con «/»; las carpetas terminan en «/»
        public string Full;   // null si es una carpeta
        public long Size;
    }

    // Recoge recursivamente los elementos. Las tops ordenadas por nombre dan siempre el mismo ZIP.
    static List<ZipItem> CollectFiles(List<string> tops, out long total)
    {
        total = 0;
        var items = new List<ZipItem>();
        var ordenadas = new List<string>(tops);
        SortByName(ordenadas);
        foreach (string p in ordenadas)
        {
            string t = p.TrimEnd('\\');
            string nombre = Path.GetFileName(t);
            if (nombre.Length == 0 || t == Path.GetPathRoot(p).TrimEnd('\\')) continue; // sin raíces de unidad
            Walk(t, nombre, items, ref total);
        }
        return items;
    }

    static void Walk(string path, string name, List<ZipItem> items, ref long total)
    {
        FileAttributes at = File.GetAttributes(path);
        if ((at & FileAttributes.ReparsePoint) != 0) return; // no se siguen enlaces ni uniones
        if ((at & FileAttributes.Directory) != 0)
        {
            ZipItem carpeta = new ZipItem();
            carpeta.Name = name + "/";
            items.Add(carpeta);
            string[] dirs = Directory.GetDirectories(path);
            Array.Sort(dirs, (a, b) => string.CompareOrdinal(Path.GetFileName(a), Path.GetFileName(b)));
            foreach (string d in dirs) Walk(d, name + "/" + Path.GetFileName(d), items, ref total);
            string[] files = Directory.GetFiles(path);
            Array.Sort(files, (a, b) => string.CompareOrdinal(Path.GetFileName(a), Path.GetFileName(b)));
            foreach (string f in files) Walk(f, name + "/" + Path.GetFileName(f), items, ref total);
        }
        else
        {
            long len = new FileInfo(path).Length;
            total += len;
            ZipItem fichero = new ZipItem();
            fichero.Name = name;
            fichero.Full = path;
            fichero.Size = len;
            items.Add(fichero);
        }
    }

    // Las carpetas usan una fecha fija y los ficheros la suya (acotada al rango del ZIP): el mismo árbol da el mismo ZIP.
    static byte[] WriteZip(List<ZipItem> items)
    {
        using (MemoryStream ms = new MemoryStream())
        {
            using (ZipArchive za = new ZipArchive(ms, ZipArchiveMode.Create, true))
            {
                foreach (ZipItem it in items)
                {
                    if (it.Full == null)
                    {
                        ZipArchiveEntry de = za.CreateEntry(it.Name);
                        de.LastWriteTime = new DateTimeOffset(ZIP_MIN);
                        continue;
                    }
                    ZipArchiveEntry e = za.CreateEntry(it.Name, CompressionLevel.Optimal);
                    e.LastWriteTime = new DateTimeOffset(Clamp(File.GetLastWriteTime(it.Full)));
                    using (Stream src = File.OpenRead(it.Full))
                    using (Stream dst = e.Open())
                    {
                        src.CopyTo(dst);
                    }
                }
            }
            return ms.ToArray();
        }
    }

    static DateTime Clamp(DateTime d)
    {
        if (d < ZIP_MIN) return ZIP_MIN;
        if (d > ZIP_MAX) return ZIP_MAX;
        return d;
    }

    static void SortByName(List<string> lista)
    {
        lista.Sort((a, b) => string.CompareOrdinal(Path.GetFileName(a), Path.GetFileName(b)));
    }

    // ---------------------------------------------------------------- utilidades

    static void Remember(string hash)
    {
        recent.Add(hash);
        while (recent.Count > RECENT_MAX) recent.RemoveAt(0);
    }

    static void SetClipboard(DataObject d)
    {
        Clipboard.SetDataObject(d, true, 10, 100);
    }

    static void CleanTemp()
    {
        lastCleanup = DateTime.UtcNow;
        string baseDir = Path.Combine(Path.GetTempPath(), "URScreen", "clip");
        if (!Directory.Exists(baseDir)) return;
        foreach (string d in Directory.GetDirectories(baseDir))
        {
            try
            {
                if (Directory.GetLastWriteTime(d) < DateTime.Now.AddDays(-1)) Directory.Delete(d, true);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    static void TryDeleteDir(string dir)
    {
        try { if (Directory.Exists(dir)) Directory.Delete(dir, true); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    static string ReadTextOrNull(string path)
    {
        try { return File.ReadAllText(path, Encoding.UTF8); }
        catch (IOException) { return null; }
        catch (UnauthorizedAccessException) { return null; }
    }

    static string Sha256Hex(byte[] data)
    {
        using (SHA256 sha = SHA256.Create())
        {
            return BitConverter.ToString(sha.ComputeHash(data)).Replace("-", "").ToLowerInvariant();
        }
    }

    static string Hash8(string hash)
    {
        return hash.Length >= 8 ? hash.Substring(0, 8) : hash;
    }

    // Solo tamaños, tipos y hashes cortos: nunca el contenido ni nombres de fichero.
    static void Log(string msg)
    {
        try
        {
            File.AppendAllText(Path.Combine(sessionDir, "clip.log"),
                DateTime.Now.ToString("HH:mm:ss.fff") + " " + msg + "\r\n", Encoding.UTF8);
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
