using System.Runtime.ExceptionServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Sync;

/// <summary>The key that encrypts everything in the sync folder, and how it's locked with the sync password in key.json.</summary>
public sealed record SyncKey(string Id, byte[] Key)
{
    public const int MinPassword = 10;
    private const int Rounds = 600_000, IvLength = 12, TagLength = 16, Header = 25;
    private static ReadOnlySpan<byte> Magic => "NEATLYSN"u8;

    public sealed class WrongPasswordException() : Exception("That isn't the sync password");

    public static SyncKey New() => new(SyncId.New(), RandomNumberGenerator.GetBytes(32));

    // ---- key.json ------------------------------------------------------------------------------

    private static byte[] FromPassword(string password, byte[] salt, int rounds) =>
        Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes(password.Normalize(NormalizationForm.FormC)), salt, rounds, HashAlgorithmName.SHA256, 32);

    private static byte[] About(string id, int rounds) => Encoding.UTF8.GetBytes($"neatly-sync-key|1|{id}|{rounds}");

    /// <summary>The contents of key.json.</summary>
    public string Lock(string password)
    {
        if (password.Normalize(NormalizationForm.FormC).Length < MinPassword) throw new ArgumentException($"Use at least {MinPassword} characters");
        byte[] salt = RandomNumberGenerator.GetBytes(16), iv = RandomNumberGenerator.GetBytes(IvLength), sealedKey = new byte[Key.Length + TagLength];
        using var aes = new AesGcm(FromPassword(password, salt, Rounds), TagLength);
        aes.Encrypt(iv, Key, sealedKey.AsSpan(0, Key.Length), sealedKey.AsSpan(Key.Length), About(Id, Rounds));
        return new JsonObject
        {
            ["app"] = "neatly-sync", ["format"] = 1, ["keyId"] = Id, ["kdf"] = "PBKDF2-SHA256", ["rounds"] = Rounds,
            ["salt"] = Convert.ToBase64String(salt), ["iv"] = Convert.ToBase64String(iv), ["key"] = Convert.ToBase64String(sealedKey),
        }.ToJsonString();
    }

    /// <summary>Which key a key.json holds. Throws <see cref="InvalidDataException"/> if it isn't one.</summary>
    public static string IdIn(string keyJson) => Read(keyJson).Id;

    private static (string Id, int Rounds, byte[] Salt, byte[] Iv, byte[] Key) Read(string keyJson)
    {
        try
        {
            var o = SyncFile.ParseJson(Encoding.UTF8.GetBytes(keyJson));
            if (o["app"]!.GetValue<string>() != "neatly-sync") throw new InvalidDataException("This isn't a sync key");
            if (o["format"]!.GetValue<int>() != 1 || o["kdf"]!.GetValue<string>() != "PBKDF2-SHA256") throw new NewerFormatException();
            byte[] Bytes(string name, int length) => Convert.FromBase64String(o[name]!.GetValue<string>()) is { } b && b.Length == length ? b : throw new InvalidDataException("The sync key is damaged");
            // Bounds stop a crafted file from making us spin for minutes.
            var rounds = o["rounds"]!.GetValue<int>();
            if (rounds is < 100_000 or > 2_000_000 || SyncId.Clean(o["keyId"]!.GetValue<string>()) is not { } id) throw new InvalidDataException("The sync key is damaged");
            return (id, rounds, Bytes("salt", 16), Bytes("iv", IvLength), Bytes("key", 32 + TagLength));
        }
        catch (Exception e) when (e is FormatException or InvalidOperationException or NullReferenceException) { throw new InvalidDataException("The sync key is damaged", e); }
    }

    public static SyncKey Unlock(string keyJson, string password)
    {
        var k = Read(keyJson);
        var key = new byte[32];
        using var aes = new AesGcm(FromPassword(password, k.Salt, k.Rounds), TagLength);
        try { aes.Decrypt(k.Iv, k.Key.AsSpan(0, 32), k.Key.AsSpan(32), key, About(k.Id, k.Rounds)); }
        catch (AuthenticationTagMismatchException) { throw new WrongPasswordException(); }
        return new(k.Id, key);
    }

    // ---- .nsync files --------------------------------------------------------------------------

    /// <summary>Encrypts a file. <paramref name="path"/> is authenticated, so a moved or renamed file won't open.</summary>
    public byte[] Seal(string path, ReadOnlySpan<byte> plain)
    {
        var data = new byte[Header + IvLength + plain.Length + TagLength]; var span = data.AsSpan();
        Magic.CopyTo(span);
        span[8] = 1;
        Guid.Parse(Id).TryWriteBytes(span[9..], bigEndian: true, out _);
        RandomNumberGenerator.Fill(span.Slice(Header, IvLength));
        using var aes = new AesGcm(Key, TagLength);
        aes.Encrypt(span.Slice(Header, IvLength), plain, span.Slice(Header + IvLength, plain.Length), span[^TagLength..], [.. span[..Header], .. Encoding.UTF8.GetBytes(path)]);
        return data;
    }

    /// <summary>Throws <see cref="InvalidDataException"/> if the file isn't whole, isn't ours or isn't where it was written.</summary>
    public byte[] Open(string path, ReadOnlySpan<byte> data)
    {
        if (data.Length < Header + IvLength + TagLength || !data.StartsWith(Magic)) throw new InvalidDataException("Not a sync file");
        if (data[8] != 1) throw new NewerFormatException();
        if (new Guid(data.Slice(9, 16), bigEndian: true) != Guid.Parse(Id)) throw new InvalidDataException("Encrypted with another key");
        var body = data[(Header + IvLength)..^TagLength]; var plain = new byte[body.Length];
        using var aes = new AesGcm(Key, TagLength);
        try { aes.Decrypt(data.Slice(Header, IvLength), body, data[^TagLength..], plain, [.. data[..Header], .. Encoding.UTF8.GetBytes(path)]); }
        catch (AuthenticationTagMismatchException e) { throw new InvalidDataException("Damaged or half-copied", e); }
        return plain;
    }
}

internal static class SyncFile
{
    /// <summary>The largest JSON file to read or write.</summary>
    public const int MaxBytes = 8 * 1024 * 1024;

    public static JsonObject ParseJson(byte[] bytes)
    {
        try { return JsonNode.Parse(bytes, documentOptions: new() { AllowDuplicateProperties = false }) as JsonObject ?? throw new InvalidDataException("Not a sync file"); }
        catch (JsonException e) { throw new InvalidDataException("Not a sync file", e); }
    }
}

internal static class Together
{
    /// <summary>Does something to each of them, a few at a time. The first thing to go wrong is thrown as it is.</summary>
    public static void Each<T>(IReadOnlyCollection<T> items, int atOnce, Action<T> work, CancellationToken stop = default)
    {
        if (atOnce <= 1 || items.Count <= 1)
        {
            foreach (var i in items) { stop.ThrowIfCancellationRequested(); work(i); }
            return;
        }
        try { Parallel.ForEach(items, new ParallelOptions { MaxDegreeOfParallelism = atOnce, CancellationToken = stop }, work); }
        catch (AggregateException e) { ExceptionDispatchInfo.Throw(e.InnerExceptions.FirstOrDefault(x => x is SyncStoppedException) ?? e.InnerExceptions[0]); }
    }
}

public readonly record struct FileEntry(string Name, long Size, long Modified);

/// <summary>The sync folder can't be reached at all, so the whole sync has to wait. Not an <see cref="IOException"/>, which is about one file.</summary>
public sealed class UnreachableException(Exception? inner = null) : Exception("Google Drive can't be reached. Check your internet connection.", inner);

/// <summary>
/// The folder that's kept in step between devices. Paths use "/". Methods throw <see cref="IOException"/>, and
/// ones that need the internet can also throw <see cref="UnreachableException"/> or <see cref="SyncStoppedException"/>.
/// </summary>
public interface ISyncFolder
{
    /// <summary>How many files to read or write at the same time.</summary>
    int AtOnce => 1;
    /// <summary>These files are about to be read, for folders that are quicker if they know.</summary>
    void Expect(IReadOnlyCollection<string> paths) { }
    bool Exists { get; }
    IReadOnlyList<string> Folders();
    /// <summary>Empty if there's no such folder.</summary>
    IReadOnlyList<FileEntry> Files(string folder);
    /// <summary>Null if there's no such file, or it's bigger than <paramref name="max"/>.</summary>
    byte[]? Read(string path, int max);
    /// <summary>Replaces the file whole, or leaves it alone.</summary>
    void Write(string path, byte[] data);
    /// <summary>Deletes a file, or a folder and everything in it.</summary>
    void Delete(string path);
}

public sealed class DiskFolder(string root) : ISyncFolder
{
    private string At(string path) => Path.Combine(root, path.Replace('/', Path.DirectorySeparatorChar));

    public bool Exists => Directory.Exists(root);
    public IReadOnlyList<string> Folders() => [.. new DirectoryInfo(root).EnumerateDirectories().Select(d => d.Name)];
    public IReadOnlyList<FileEntry> Files(string folder) => new DirectoryInfo(At(folder)) is { Exists: true } d
        ? [.. d.EnumerateFiles().Select(f => new FileEntry(f.Name, f.Length, new DateTimeOffset(f.LastWriteTimeUtc).ToUnixTimeMilliseconds()))] : [];

    public byte[]? Read(string path, int max)
    {
        try
        {
            using var f = new FileStream(At(path), FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            if (f.Length > max) return null;
            var data = new byte[f.Length];
            f.ReadExactly(data);
            return data;
        }
        catch (Exception e) when (e is FileNotFoundException or DirectoryNotFoundException) { return null; }
    }

    public void Write(string path, byte[] data)
    {
        var file = At(path);
        if (!Exists) throw new DirectoryNotFoundException(); // Moved or deleted. Making it again would hide that.
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        var temp = file + ".tmp";
        using (var f = new FileStream(temp, FileMode.Create)) { f.Write(data); f.Flush(flushToDisk: true); }
        File.Move(temp, file, overwrite: true);
    }

    public void Delete(string path)
    {
        if (Directory.Exists(At(path))) { Directory.Delete(At(path), recursive: true); return; }
        try { File.Delete(At(path)); } catch (DirectoryNotFoundException) { }
    }
}
