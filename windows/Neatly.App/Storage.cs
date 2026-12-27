using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>Has Windows lock the notes' key to the signed-in account.</summary>
internal sealed class WindowsKeyProtector : IKeyProtector
{
    public byte[] Protect(byte[] key) => ProtectedData.Protect(key, null, DataProtectionScope.CurrentUser);
    public byte[] Unprotect(byte[] data) => ProtectedData.Unprotect(data, null, DataProtectionScope.CurrentUser);
}

/// <summary>Small choices about the window. Nothing from the notes goes in here.</summary>
internal sealed class Preferences(string folder)
{
    private readonly string _file = Path.Combine(folder, "preferences.json");
    private JsonObject? _json;
    private JsonObject Json => _json ??= Load();

    private JsonObject Load()
    {
        try { return JsonNode.Parse(File.ReadAllBytes(_file)) as JsonObject ?? []; }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException) { return []; }
    }

    public int this[string key]
    {
        get => Json[key] is JsonValue v && v.TryGetValue(out int i) ? i : 0;
        set => Json[key] = value;
    }

    public int Number(string key, int normal) => Json[key] is JsonValue v && v.TryGetValue(out int i) ? i : normal;

    public string? Text(string key) => Json[key] is JsonValue v && v.TryGetValue(out string? s) ? s : null;
    public void SetText(string key, string? text) { if (text == null) Json.Remove(key); else Json[key] = text; }

    public void Save()
    {
        try { File.WriteAllText(_file, Json.ToJsonString()); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Not worth interrupting anyone for. */ }
    }
}
