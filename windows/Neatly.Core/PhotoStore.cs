using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;
using Neatly.Core.Sync;

namespace Neatly.Core;

/// <summary>
/// This PC's photos, each in its own file, sealed with the notes' key. A photo never changes once it's
/// saved, and each belongs to one note. Safe to use from any thread.
/// </summary>
public sealed class PhotoStore
{
    public const int MaxBytes = 32 * 1024 * 1024, MaxSide = 4096;
    private const string Extension = ".photo";
    private const int Iv = 12, Tag = 16;

    private readonly string _folder;
    // A copy, because the store wipes its own when it closes and a photo may still be arriving.
    private readonly byte[] _key;

    private volatile bool _wiped;
    /// <summary>Where locked notes' photos are, while those can be read. Names are never the same in both.</summary>
    internal volatile PhotoStore? Locked;

    internal PhotoStore(string folder, byte[] key) => (_folder, _key) = (folder, [.. key]);

    internal void Wipe() { _wiped = true; CryptographicOperations.ZeroMemory(_key); }
    internal void Delete(string name) { try { File.Delete(At(name)); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* CleanUp gets it. */ } }

    private string At(string name) => LocalChanges.IsPhotoName(name) ? Path.Combine(_folder, name + Extension) : throw new ArgumentException("Bad photo name");

    /// <summary>The names of the photos that are here.</summary>
    public HashSet<string> Names() => !Directory.Exists(_folder) ? []
        : [.. Directory.EnumerateFiles(_folder, "*" + Extension).Select(f => Path.GetFileNameWithoutExtension(f)).Where(LocalChanges.IsPhotoName)];

    public bool Has(string name) => File.Exists(At(name)) || Locked?.Has(name) == true;

    /// <summary>The JPEG or PNG, or null if it isn't here or is damaged.</summary>
    public byte[]? Read(string name)
    {
        if (Locked is { } locked && !File.Exists(At(name)) && locked.Has(name)) return locked.Read(name);
        try
        {
            var data = File.ReadAllBytes(At(name));
            if (data.Length < Iv + Tag) return null;
            var plain = new byte[data.Length - Iv - Tag];
            using var aes = new AesGcm(_key, Tag);
            aes.Decrypt(data.AsSpan(0, Iv), data.AsSpan(Iv, plain.Length), data.AsSpan(^Tag..), plain, Encoding.UTF8.GetBytes("photo/" + name));
            return plain;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or CryptographicException) { return null; }
    }

    public void Save(string name, byte[] image)
    {
        if (!IsPhoto(image)) throw new InvalidDataException("This isn't a photo Neatly can keep");
        var file = At(name);
        var data = new byte[Iv + image.Length + Tag];
        RandomNumberGenerator.Fill(data.AsSpan(0, Iv));
        using (var aes = new AesGcm(_key, Tag))
        {
            if (_wiped) throw new StoreException("Locked notes are locked"); // Checked once the key's been copied, so it can't be half gone.
            aes.Encrypt(data.AsSpan(0, Iv), image, data.AsSpan(Iv, image.Length), data.AsSpan(^Tag..), Encoding.UTF8.GetBytes("photo/" + name));
        }
        Directory.CreateDirectory(_folder);
        var temp = file + ".tmp";
        using (var f = new FileStream(temp, FileMode.Create)) { f.Write(data); f.Flush(flushToDisk: true); }
        File.Move(temp, file, overwrite: true);
    }

    /// <summary>Saves a new photo and returns its name.</summary>
    public string Add(byte[] image, bool sketch = false)
    {
        var name = (sketch ? "sk-" : "") + SyncId.New(); // As Android names them.
        Save(name, image);
        return name;
    }

    /// <summary>Copies a photo for another note. Null if it isn't here.</summary>
    internal string? Copy(string name)
    {
        if (Read(name) is not { } image) return null;
        var copy = name[..^36] + SyncId.New(); // Keeps sk- or cam-.
        Save(copy, image);
        return copy;
    }

    /// <summary>Deletes photos no note has any more, once they're a day old, so undo still works.</summary>
    public void CleanUp(IReadOnlySet<string> used)
    {
        if (!Directory.Exists(_folder)) return;
        foreach (var f in new DirectoryInfo(_folder).EnumerateFiles())
        {
            var keep = f.Extension == Extension && used.Contains(Path.GetFileNameWithoutExtension(f.Name));
            if (keep || f.Extension is not (Extension or ".tmp") || f.LastWriteTimeUtc > DateTime.UtcNow.AddDays(-1)) continue;
            try { f.Delete(); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
        }
    }

    /// <summary>A JPEG or PNG of a sensible size, going by its first bytes. Checked before anything tries to decode it.</summary>
    public static bool IsPhoto(ReadOnlySpan<byte> d) => SizeOf(d) != null;

    private readonly ConcurrentDictionary<string, double> _ratios = [];
    /// <summary>A photo's width divided by its height, remembered because a photo never changes. Null if it isn't here.</summary>
    public double? Ratio(string name)
    {
        if (_ratios.TryGetValue(name, out var known)) return known;
        return Has(name) && Read(name) is { } image && SizeOf(image) is var (width, height) ? _ratios[name] = (double)width / height : null;
    }

    /// <summary>How large a photo is, or null if it isn't one.</summary>
    public static (int Width, int Height)? SizeOf(ReadOnlySpan<byte> d)
    {
        static (int, int)? Fits(int w, int h) => w is > 0 and <= MaxSide && h is > 0 and <= MaxSide ? (w, h) : null;
        if (d.Length > MaxBytes) return null;
        if (d.Length > 24 && d.StartsWith((ReadOnlySpan<byte>)[0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]))
            return d.Slice(12, 4).SequenceEqual("IHDR"u8) ? Fits(BinaryPrimitives.ReadInt32BigEndian(d[16..]), BinaryPrimitives.ReadInt32BigEndian(d[20..])) : null;
        if (d.Length < 4 || d[0] != 0xFF || d[1] != 0xD8) return null;
        for (var i = 2; i + 9 < d.Length;)
        {
            if (d[i] != 0xFF) return null;
            var marker = d[i + 1];
            if (marker == 0xFF) { i++; continue; } // Padding.
            if (marker is >= 0xC0 and <= 0xCF and not (0xC4 or 0xC8 or 0xCC)) return Fits(BinaryPrimitives.ReadUInt16BigEndian(d[(i + 7)..]), BinaryPrimitives.ReadUInt16BigEndian(d[(i + 5)..]));
            var length = BinaryPrimitives.ReadUInt16BigEndian(d[(i + 2)..]);
            if (length < 2 || marker is 0xD9 or 0xDA) return null;
            i += 2 + length;
        }
        return null;
    }
}
