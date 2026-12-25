using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace Neatly.Core;

/// <summary>
/// Password-protected backups, byte-compatible with BackupCrypto.kt on Android.
/// Layout: "NEATLYBK" | version (1) | rounds (4, big-endian) | salt (16) | iv (12) | ciphertext + tag (16)
/// The first 29 bytes are authenticated too.
/// </summary>
public static class BackupCrypto
{
    private static ReadOnlySpan<byte> Magic => "NEATLYBK"u8;
    private const byte Version = 1;
    private const int Rounds = 310_000, SaltLength = 16, IvLength = 12, TagLength = 16;
    private const int Header = 8 + 1 + 4 + SaltLength;

    public sealed class WrongPasswordException() : Exception("Wrong password, or the backup file is damaged");

    public static bool IsEncrypted(ReadOnlySpan<byte> data) => data.Length > Header + IvLength && data.StartsWith(Magic);

    private static byte[] Key(string password, ReadOnlySpan<byte> salt, int rounds) =>
        Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes(password), salt, rounds, HashAlgorithmName.SHA256, 32);

    public static byte[] Encrypt(ReadOnlySpan<byte> plain, string password)
    {
        ArgumentException.ThrowIfNullOrEmpty(password);
        var data = new byte[Header + IvLength + plain.Length + TagLength];
        var span = data.AsSpan();
        Magic.CopyTo(span);
        span[8] = Version;
        BinaryPrimitives.WriteInt32BigEndian(span[9..], Rounds);
        var salt = span.Slice(13, SaltLength);
        var iv = span.Slice(Header, IvLength);
        RandomNumberGenerator.Fill(salt);
        RandomNumberGenerator.Fill(iv);
        using var aes = new AesGcm(Key(password, salt, Rounds), TagLength);
        aes.Encrypt(iv, plain, span.Slice(Header + IvLength, plain.Length), span[^TagLength..], span[..Header]);
        return data;
    }

    public static byte[] Decrypt(ReadOnlySpan<byte> data, string password)
    {
        if (!IsEncrypted(data)) throw new InvalidDataException("This isn't an encrypted Neatly backup");
        if (data[8] != Version) throw new InvalidDataException("This backup was made by a newer version of Neatly");
        var rounds = BinaryPrimitives.ReadInt32BigEndian(data[9..]);
        // Bounds stop a crafted file from making us spin for minutes.
        if (rounds is < 100_000 or > 2_000_000 || data.Length < Header + IvLength + TagLength) throw new InvalidDataException("Backup file is damaged");
        var body = data[(Header + IvLength)..^TagLength];
        var plain = new byte[body.Length];
        using var aes = new AesGcm(Key(password, data.Slice(13, SaltLength), rounds), TagLength);
        try { aes.Decrypt(data.Slice(Header, IvLength), body, data[^TagLength..], plain, data[..Header]); }
        catch (AuthenticationTagMismatchException) { throw new WrongPasswordException(); }
        return plain;
    }
}
