// Captura el audio que suena en el PC (WASAPI en modo «loopback») y lo deja en ficheros pequeños que lee el remote
// URScreen.Audio. Se compila con el csc.exe que trae Windows (C# 5): ver Install.ps1.
//
//   UrAudioCapture.exe <carpeta> [factor=2] [chunkMs=20]
//
// Salida en <carpeta>:
//   format.txt        «<frecuencia> <canales> <bits>» del audio que sale (PCM de 16 bits, little-endian); se escribe al
//                     empezar, cuando ya se conoce el formato del dispositivo.
//   c<seq>.bin        un fichero por trozo: [seq u32][bytes u16][PCM]. Se crea con otro nombre y se renombra, así que
//                     nunca se lee a medias. Se borran los que tengan más de ~2 s.
//   alive             lo toca el remote cada segundo: si pasan más de 6 s sin tocarlo, o aparece `stop`, o desaparece la
//                     carpeta, este proceso termina solo (el cliente se fue sin avisar). Cada emisión usa carpeta propia.
//
// El factor divide la frecuencia del dispositivo promediando muestras (48 kHz / 2 = 24 kHz): la mitad de ancho de
// banda a cambio de cortar los agudos por encima de 12 kHz.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

static class Program
{
    const int AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
    const int AUDCLNT_BUFFERFLAGS_SILENT = 0x2;

    static int Main(string[] args)
    {
        if (args.Length < 1) return 2;
        string dir = args[0];
        int factor = args.Length > 1 ? Math.Max(1, int.Parse(args[1])) : 2;
        int chunkMs = args.Length > 2 ? Math.Max(5, int.Parse(args[2])) : 20;
        Directory.CreateDirectory(dir);
        string log = Path.Combine(dir, "capture.log");
        try
        {
            Run(dir, factor, chunkMs);
            return 0;
        }
        catch (Exception e)
        {
            try { File.AppendAllText(log, DateTime.Now.ToString("HH:mm:ss.fff") + " " + e + "\r\n"); } catch { }
            return 1;
        }
    }

    static void Run(string dir, int factor, int chunkMs)
    {
        var enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorComObject();
        IMMDevice device;
        Check(enumerator.GetDefaultAudioEndpoint(0 /* eRender */, 0 /* eConsole */, out device));
        Guid iidClient = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
        object o;
        Check(device.Activate(ref iidClient, 23 /* CLSCTX_ALL */, IntPtr.Zero, out o));
        var client = (IAudioClient)o;

        IntPtr pFormat;
        Check(client.GetMixFormat(out pFormat));
        int tag = Marshal.ReadInt16(pFormat, 0) & 0xFFFF;
        int channels = Marshal.ReadInt16(pFormat, 2);
        int rate = Marshal.ReadInt32(pFormat, 4);
        int bits = Marshal.ReadInt16(pFormat, 14);
        bool isFloat = tag == 3;
        if (tag == 0xFFFE) isFloat = (Marshal.ReadInt16(pFormat, 24) & 0xFFFF) == 3; // WAVEFORMATEXTENSIBLE: SubFormat
        int bytesPerFrame = channels * bits / 8;

        Guid none = Guid.Empty;
        // Búfer de 200 ms; en loopback el sistema entrega paquetes sueltos mientras suena algo.
        Check(client.Initialize(0 /* SHARED */, AUDCLNT_STREAMFLAGS_LOOPBACK, 2000000L, 0L, pFormat, ref none));
        Guid iidCapture = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");
        Check(client.GetService(ref iidCapture, out o));
        var capture = (IAudioCaptureClient)o;

        int outRate = rate / factor;
        File.WriteAllText(Path.Combine(dir, "format.txt"), outRate + " 2 16");
        Check(client.Start());

        int chunkFrames = Math.Max(1, outRate * chunkMs / 1000);
        var pending = new List<short>(chunkFrames * 4); // intercalado L,R ya reducido
        double accL = 0, accR = 0; int accN = 0;
        uint seq = 0;
        string alive = Path.Combine(dir, "alive");
        string stop = Path.Combine(dir, "stop");
        var clock = Stopwatch.StartNew();
        long nextCheck = 0;
        var written = new Queue<KeyValuePair<long, string>>();

        while (true)
        {
            if (clock.ElapsedMilliseconds >= nextCheck)
            {
                nextCheck = clock.ElapsedMilliseconds + 500;
                if (!Directory.Exists(dir) || File.Exists(stop)) break;
                if (!File.Exists(alive)) { if (clock.ElapsedMilliseconds > 10000) break; }
                else if ((DateTime.UtcNow - File.GetLastWriteTimeUtc(alive)).TotalSeconds > 6) break;
            }

            uint packet;
            Check(capture.GetNextPacketSize(out packet));
            if (packet == 0) { Thread.Sleep(5); continue; }

            while (packet != 0)
            {
                IntPtr data; uint frames, flags; ulong dpos, qpos;
                Check(capture.GetBuffer(out data, out frames, out flags, out dpos, out qpos));
                bool silent = (flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0;
                for (uint i = 0; i < frames; i++)
                {
                    double l = 0, r = 0;
                    if (!silent)
                    {
                        long off = (long)i * bytesPerFrame;
                        l = Sample(data, off, isFloat, bits);
                        r = channels > 1 ? Sample(data, off + bits / 8, isFloat, bits) : l;
                    }
                    accL += l; accR += r; accN++;
                    if (accN == factor)
                    {
                        pending.Add(ToShort(accL / factor));
                        pending.Add(ToShort(accR / factor));
                        accL = 0; accR = 0; accN = 0;
                    }
                }
                Check(capture.ReleaseBuffer(frames));
                Check(capture.GetNextPacketSize(out packet));
            }

            while (pending.Count >= chunkFrames * 2)
            {
                var bytes = new byte[6 + chunkFrames * 4];
                bytes[0] = (byte)seq; bytes[1] = (byte)(seq >> 8); bytes[2] = (byte)(seq >> 16); bytes[3] = (byte)(seq >> 24);
                int pcm = chunkFrames * 4;
                bytes[4] = (byte)pcm; bytes[5] = (byte)(pcm >> 8);
                for (int k = 0; k < chunkFrames * 2; k++)
                {
                    short v = pending[k];
                    bytes[6 + k * 2] = (byte)v; bytes[7 + k * 2] = (byte)(v >> 8);
                }
                pending.RemoveRange(0, chunkFrames * 2);
                string name = Path.Combine(dir, "c" + seq + ".bin");
                string tmp = name + ".tmp";
                File.WriteAllBytes(tmp, bytes);
                File.Move(tmp, name);
                written.Enqueue(new KeyValuePair<long, string>(clock.ElapsedMilliseconds, name));
                seq++;
                while (written.Count > 0 && clock.ElapsedMilliseconds - written.Peek().Key > 2000)
                {
                    try { File.Delete(written.Dequeue().Value); } catch { }
                }
            }
        }
        client.Stop();
        foreach (var w in written) { try { File.Delete(w.Value); } catch { } }
    }

    static double Sample(IntPtr data, long off, bool isFloat, int bits)
    {
        if (isFloat) return BitConverter.ToSingle(BitConverter.GetBytes(Marshal.ReadInt32(data, (int)off)), 0);
        if (bits == 16) return Marshal.ReadInt16(data, (int)off) / 32768.0;
        if (bits == 32) return Marshal.ReadInt32(data, (int)off) / 2147483648.0;
        if (bits == 24)
        {
            int v = (Marshal.ReadByte(data, (int)off) << 8) | (Marshal.ReadByte(data, (int)off + 1) << 16) | (Marshal.ReadByte(data, (int)off + 2) << 24);
            return v / 2147483648.0;
        }
        return 0;
    }

    static short ToShort(double v)
    {
        if (v > 1) v = 1; else if (v < -1) v = -1;
        return (short)(v * 32767);
    }

    static void Check(int hr)
    {
        if (hr < 0) throw new COMException("WASAPI 0x" + hr.ToString("X8"), hr);
    }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    class MMDeviceEnumeratorComObject { }

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        [PreserveSig] int EnumAudioEndpoints(int dataFlow, int stateMask, out IntPtr devices);
        [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        [PreserveSig] int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
    }

    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioClient
    {
        [PreserveSig] int Initialize(int shareMode, int streamFlags, long bufferDuration, long periodicity, IntPtr format, ref Guid sessionGuid);
        [PreserveSig] int GetBufferSize(out uint frames);
        [PreserveSig] int GetStreamLatency(out long latency);
        [PreserveSig] int GetCurrentPadding(out uint padding);
        [PreserveSig] int IsFormatSupported(int shareMode, IntPtr format, out IntPtr closest);
        [PreserveSig] int GetMixFormat(out IntPtr format);
        [PreserveSig] int GetDevicePeriod(out long defaultPeriod, out long minimumPeriod);
        [PreserveSig] int Start();
        [PreserveSig] int Stop();
        [PreserveSig] int Reset();
        [PreserveSig] int SetEventHandle(IntPtr handle);
        [PreserveSig] int GetService(ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object service);
    }

    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioCaptureClient
    {
        [PreserveSig] int GetBuffer(out IntPtr data, out uint frames, out uint flags, out ulong devicePosition, out ulong qpcPosition);
        [PreserveSig] int ReleaseBuffer(uint frames);
        [PreserveSig] int GetNextPacketSize(out uint frames);
    }
}
