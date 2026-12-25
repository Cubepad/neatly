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
    public IReadOnlyList<Note> Notes { get; }

    private Backup(JsonObject root)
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

/// <summary>One note, reading and writing its JSON directly.</summary>
public sealed class Note(JsonObject json)
{
    public string Title { get => Str(json, "title"); set => Set("title", value); }
    public string Content { get => Str(json, "content"); set => Set("content", value); }
    public bool IsChecklist => Bool(json, "isChecklist");
    public bool IsTrashed => Bool(json, "trashed");

    public IReadOnlyList<ChecklistItem> Items => (json["items"] as JsonArray ?? []).OfType<JsonObject>().Select(i => new ChecklistItem(this, i)).ToList();

    private void Set(string key, string value)
    {
        if (Str(json, key) == value) return;
        json[key] = value;
        Touch();
    }

    internal void Touch() => json["updatedAt"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    public ChecklistItem InsertItem(int index, int indent = 0)
    {
        if (json["items"] is not JsonArray items) json["items"] = items = [];
        var item = new JsonObject { ["id"] = Guid.NewGuid().ToString(), ["text"] = "", ["checked"] = false };
        if (indent > 0) item["indent"] = indent;
        items.Insert(index, item);
        Touch();
        return new(this, item);
    }

    public void RemoveItem(ChecklistItem item)
    {
        if ((json["items"] as JsonArray)?.Remove(item.Json) == true) Touch();
    }

    internal static string Str(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue(out string? s) ? s : "";
    internal static bool Bool(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue(out bool b) && b;
}

public sealed class ChecklistItem(Note note, JsonObject json)
{
    internal JsonObject Json => json;
    public string Id => Note.Str(json, "id");
    public int Indent => json["indent"] is JsonValue v && v.TryGetValue(out int i) ? Math.Clamp(i, 0, 1) : 0;

    public string Text
    {
        get => Note.Str(json, "text");
        set { if (Text != value) { json["text"] = value; note.Touch(); } }
    }

    public bool Checked
    {
        get => Note.Bool(json, "checked");
        set { if (Checked != value) { json["checked"] = value; note.Touch(); } }
    }
}
