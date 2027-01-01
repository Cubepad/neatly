using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Neatly.Core;

/// <summary>Ids that are the same on every device. They'll become file names, so nothing else may pass.</summary>
public static partial class SyncId
{
    [GeneratedRegex(@"\A[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\z")]
    private static partial Regex Valid();

    public static string New() => Guid.NewGuid().ToString();
    public static string? Clean(string? raw) => raw?.ToLowerInvariant() is { } id && Valid().IsMatch(id) ? id : null;
}

/// <summary>
/// One note, reading and writing its JSON directly, so fields this version doesn't know about are kept.
/// Changing the text or list moves <see cref="UpdatedAt"/>. Pins, colours and labels don't, as on Android.
/// </summary>
public sealed class Note
{
    private JsonObject _json;
    private string _title, _content;

    public Note(JsonObject json) => (_json, _title, _content) = (json, Str(json, "title"), Str(json, "content"));

    internal JsonObject Json => _json;
    internal void Replace(JsonObject json) => (_json, _title, _content) = (json, Str(json, "title"), Str(json, "content"));
    /// <summary>Has changes that <see cref="NoteStore.Save"/> hasn't written yet.</summary>
    public bool Dirty { get; internal set; }

    public string Id => Str(_json, "syncId");
    public string Title { get => _title; set { if (_title != value) { _json["title"] = _title = value; Touch(); } } }
    public string Content { get => _content; set { if (_content != value) { _json["content"] = _content = value; Touch(); } } }
    public bool IsChecklist => Bool(_json, "isChecklist");
    public string Color { get => Str(_json, "color") is { Length: > 0 } c ? c : "default"; set => Set("color", value); }
    public bool IsPinned { get => Bool(_json, "pinned"); internal set => Set("pinned", value); }
    public long PinOrder { get => Long(_json, "pinOrder") ?? 0; internal set => Set("pinOrder", value); }
    public bool IsArchived { get => Bool(_json, "archived"); internal set => Set("archived", value); }
    public bool IsTrashed { get => Bool(_json, "trashed"); internal set => Set("trashed", value); }
    public long? TrashedAt { get => Long(_json, "trashedAt"); internal set => Set("trashedAt", value); }
    public long? ReminderAt => Long(_json, "reminderAt");
    public long CreatedAt => Long(_json, "createdAt") ?? 0;
    public long UpdatedAt => Long(_json, "updatedAt") ?? 0;
    /// <summary>Last change of any kind. Set by the store.</summary>
    public long ChangedAt { get => Long(_json, "changedAt") ?? 0; internal set => _json["changedAt"] = value; }

    /// <summary>Label ids. Only for notes in a store: backup files number their labels instead.</summary>
    public IReadOnlyList<string> LabelIds
    {
        get => (_json["labels"] as JsonArray ?? []).OfType<JsonValue>().Select(v => v.TryGetValue(out string? s) ? s : "").Where(s => s.Length > 0).ToList();
        internal set { _json["labels"] = new JsonArray([.. value.Distinct().Select(v => (JsonNode)v)]); Dirty = true; }
    }

    public IReadOnlyList<ChecklistItem> Items => (_json["items"] as JsonArray ?? []).OfType<JsonObject>().Select(i => new ChecklistItem(this, i)).ToList();

    public bool IsBlank => string.IsNullOrWhiteSpace(Title) && string.IsNullOrWhiteSpace(Content)
        && Items.All(i => string.IsNullOrWhiteSpace(i.Text)) && _json["images"] is not JsonArray { Count: > 0 } && Photos.Count == 0;

    /// <summary>The names of its photos, in order. See <see cref="PhotoStore"/>. One from another device may not have arrived yet.</summary>
    public IReadOnlyList<string> Photos => [.. (_json["photos"] as JsonArray ?? []).Select(p => p is JsonValue v && v.TryGetValue(out string? s) ? s : null).OfType<string>()];

    internal void SetPhotos(IReadOnlyList<string> names)
    {
        if (names.Count > 0) _json["photos"] = new JsonArray([.. names.Select(p => (JsonNode)p)]); else _json.Remove("photos");
        Touch();
    }

    /// <summary>What two copies of the same note have in common, to avoid restoring a note that's already here.</summary>
    internal string Fingerprint => $"{CreatedAt}|{Title}|{Content}|{IsChecklist}|{string.Join('\u0001', Items.Select(i => i.Text + i.Checked))}";

    private void Set(string key, JsonNode? value)
    {
        if (JsonNode.DeepEquals(_json[key], value)) return;
        _json[key] = value;
        Dirty = true;
    }

    internal void Touch()
    {
        _json["updatedAt"] = NoteStore.Now;
        Dirty = true;
    }

    public ChecklistItem InsertItem(int index, int indent = 0)
    {
        if (_json["items"] is not JsonArray items) _json["items"] = items = [];
        var item = new JsonObject { ["id"] = Guid.NewGuid().ToString(), ["text"] = "", ["checked"] = false };
        if (indent > 0) item["indent"] = indent;
        items.Insert(index, item);
        Touch();
        return new(this, item);
    }

    /// <summary>Ticks or unticks an item. Ticking one ticks its sub-items too; unticking leaves them, as on Android.</summary>
    public void Tick(ChecklistItem item, bool on)
    {
        item.Checked = on;
        if (!on || item.Indent > 0) return;
        foreach (var under in Items.SkipWhile(i => i.Id != item.Id).Skip(1).TakeWhile(i => i.Indent > 0)) under.Checked = true;
    }

    public void RemoveItem(ChecklistItem item)
    {
        if ((_json["items"] as JsonArray)?.Remove(item.Json) == true) Touch();
    }

    /// <summary>Puts back the text and list of an earlier version.</summary>
    public void Restore(NoteVersion version)
    {
        _json["title"] = _title = version.Title;
        _json["content"] = _content = version.Content;
        _json["isChecklist"] = version.IsChecklist;
        _json["items"] = version.Json["items"]?.DeepClone() ?? new JsonArray();
        Touch();
    }

    internal static string Str(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue(out string? s) ? s : "";
    internal static bool Bool(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue(out bool b) && b;
    internal static long? Long(JsonObject o, string key) => o[key] is JsonValue v ? v.TryGetValue(out long l) ? l : v.TryGetValue(out int i) ? i : null : null;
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

public sealed class Label(JsonObject json)
{
    internal JsonObject Json => json;
    public string Id => Note.Str(json, "syncId");
    public string Name { get => Note.Str(json, "name"); internal set => json["name"] = value; }
}

/// <summary>What a note said before an edit.</summary>
public sealed class NoteVersion(JsonObject json)
{
    internal JsonObject Json => json;
    public string Title => Note.Str(json, "title");
    public string Content => Note.Str(json, "content");
    public bool IsChecklist => Note.Bool(json, "isChecklist");
    public long SavedAt => Note.Long(json, "savedAt") ?? 0;
    /// <summary>Text that couldn't be merged with another device's, rather than an ordinary earlier version.</summary>
    public bool IsConflict => Note.Bool(json, "conflict");
    /// <summary>For those, the device it was written on.</summary>
    public string From => Note.Str(json, "from");
    public IEnumerable<string> ItemTexts => (json["items"] as JsonArray ?? []).OfType<JsonObject>().Select(i => Note.Str(i, "text"));

    internal static NoteVersion Of(Note n) => new(new JsonObject
    {
        ["title"] = n.Title, ["content"] = n.Content, ["isChecklist"] = n.IsChecklist, ["items"] = n.Json["items"]?.DeepClone(), ["savedAt"] = NoteStore.Now,
    });

    public bool SameTextAs(NoteVersion o) =>
        Title == o.Title && Content == o.Content && IsChecklist == o.IsChecklist && JsonNode.DeepEquals(json["items"], o.Json["items"]);
}
