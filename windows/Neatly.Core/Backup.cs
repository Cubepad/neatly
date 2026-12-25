using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core;

/// <summary>
/// A Neatly backup file. Edits are made to the parsed JSON itself, so fields this version doesn't
/// know about are written back exactly as they came.
/// </summary>
public sealed class Backup
{
    private const int MaxBytes = 20 * 1024 * 1024;
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private readonly JsonObject _root;
    internal JsonObject Root => _root;
    public IReadOnlyList<Note> Notes { get; }

    internal Backup(JsonObject root)
    {
        _root = root;
        Notes = (root["notes"] as JsonArray ?? []).OfType<JsonObject>().Select(n => new Note(n)).ToList();
    }

    public static Backup Load(byte[] bytes, string? password = null)
    {
        if (bytes.Length > MaxBytes) throw new InvalidDataException("Backup file is too large");
        if (BackupCrypto.IsEncrypted(bytes)) bytes = BackupCrypto.Decrypt(bytes, password ?? throw new InvalidOperationException("This backup is protected with a password"));
        JsonNode? root;
        try { root = JsonNode.Parse(bytes); }
        catch (JsonException) { throw new InvalidDataException("This isn't a Neatly backup"); }
        if (root is not JsonObject o || o["app"] is not JsonValue app || !app.TryGetValue(out string? name) || name != "neatly")
            throw new InvalidDataException("This isn't a Neatly backup");
        return new(o);
    }

    public byte[] Save(string? password = null)
    {
        var bytes = Encoding.UTF8.GetBytes(_root.ToJsonString(Json));
        return string.IsNullOrEmpty(password) ? bytes : BackupCrypto.Encrypt(bytes, password);
    }
}
