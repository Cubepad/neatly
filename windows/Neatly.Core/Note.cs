using System.Globalization;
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
public sealed partial class Note
{
    private JsonObject _json;
    private string _title, _content;

    public Note(JsonObject json) => (_json, _title, _content) = (json, Str(json, "title"), Str(json, "content"));

    internal JsonObject Json => _json;
    internal void Replace(JsonObject json) => (_json, _title, _content) = (json, Str(json, "title"), Str(json, "content"));
    /// <summary>Has changes that <see cref="NoteStore.Save"/> hasn't written yet.</summary>
    public bool Dirty { get; internal set; }

    /// <summary>A locked note whose text can't be read now. See NoteStore.Locked.cs.</summary>
    public bool IsSealed => _json.ContainsKey("sealed");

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
    public long? ReminderAt { get => Long(_json, "reminderAt"); internal set => Set("reminderAt", value); }
    /// <summary>One of <see cref="Repeats.All"/>.</summary>
    public string Repeat { get => Repeats.Clean(Str(_json, "repeat")); internal set => Set("repeat", value); }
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

    /// <summary>Whether this note shows previews of its links.</summary>
    public bool ShowLinkPreviews { get => !_json.ContainsKey("showLinkPreviews") || Bool(_json, "showLinkPreviews"); internal set => Set("showLinkPreviews", value); }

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

    /// <summary>
    /// Adds an item after another, or after the last unfinished one. After a sub-item it's one too, and so it is after an
    /// item that has some: as a normal item, it would take them over.
    /// </summary>
    public ChecklistItem AddItem(ChecklistItem? after = null)
    {
        var items = Items;
        if (after == null)
        {
            var last = Groups.LastOrDefault(g => !g[0].Checked)?[^1].Id;
            return InsertItem(last == null ? items.Count : items.TakeWhile(i => i.Id != last).Count() + 1);
        }
        var at = items.TakeWhile(i => i.Id != after.Id).Count() + 1;
        return InsertItem(Math.Min(at, items.Count), Math.Max(after.Indent, items.ElementAtOrDefault(at)?.Indent ?? 0));
    }

    /// <summary>Ticks or unticks an item. Ticking one ticks its sub-items too; unticking leaves them, as on Android.</summary>
    public void Tick(ChecklistItem item, bool on)
    {
        item.Checked = on;
        if (on) foreach (var under in Groups.FirstOrDefault(g => g[0].Id == item.Id)?.Skip(1) ?? []) under.Checked = true;
    }

    /// <summary>The items, each with the sub-items under it. A sub-item at the very top has no parent, so it acts as one.</summary>
    public IReadOnlyList<IReadOnlyList<ChecklistItem>> Groups
    {
        get
        {
            var all = new List<List<ChecklistItem>>();
            foreach (var i in Items) if (i.Indent == 0 || all.Count == 0) all.Add([i]); else all[^1].Add(i);
            return all;
        }
    }

    /// <summary>Takes an item out. Its sub-items become normal items, rather than joining the one above.</summary>
    public void RemoveItem(ChecklistItem item) => RemoveItems(i => i.Id == item.Id);

    /// <summary>Takes out everything that's ticked.</summary>
    public void RemoveTicked() => RemoveItems(i => i.Checked);

    private void RemoveItems(Func<ChecklistItem, bool> gone)
    {
        var keep = new List<ChecklistItem>();
        foreach (var g in Groups)
        {
            var left = g.Where(i => !gone(i)).ToList();
            if (gone(g[0])) foreach (var i in left) i.Indent = 0;
            keep.AddRange(left);
        }
        Arrange(keep);
    }

    public void UntickAll() { foreach (var i in Items) i.Checked = false; }

    /// <summary>Sorts the unfinished items by name. Sub-items stay with their item, and finished ones go last.</summary>
    public void SortItems() => Arrange(Groups.Where(g => !g[0].Checked).OrderBy(g => g[0].Text, StringComparer.CurrentCultureIgnoreCase).Concat(Groups.Where(g => g[0].Checked)).SelectMany(g => g));

    /// <summary>
    /// Moves an unfinished item past this many of those shown next to it: down, or up if it's negative. An item with
    /// sub-items takes them along and passes whole groups. Finished groups are shown further down, so they're passed
    /// over and stay where they are. It stops where it can't go further. Returns how far it went.
    /// </summary>
    public int Move(ChecklistItem item, int by)
    {
        var went = 0;
        while (went != by && MoveOne(item.Id, by > 0)) went += Math.Sign(by);
        return went;
    }

    private bool MoveOne(string id, bool down)
    {
        var open = Groups.Where(g => !g[0].Checked).ToList();
        var at = open.FindIndex(g => g[0].Id == id);
        if (at >= 0)
        {
            if (open.ElementAtOrDefault(down ? at + 1 : at - 1) is not { } next) return false;
            open[at][0].Indent = next[0].Indent = 0;
            var rest = Items.Where(i => open[at].All(b => b.Id != i.Id)).ToList();
            rest.InsertRange(down ? rest.FindIndex(i => i.Id == next[^1].Id) + 1 : rest.FindIndex(i => i.Id == next[0].Id), open[at]);
            Arrange(rest);
            return true;
        }
        var shown = open.SelectMany(g => g).ToList();
        var from = shown.FindIndex(i => i.Id == id);
        // Nothing can be a sub-item above the first item.
        if (from < 0 || shown.ElementAtOrDefault(down ? from + 1 : from - 2) is not { } before) return false;
        var others = Items.Where(i => i.Id != id).ToList();
        others.Insert(others.FindIndex(i => i.Id == before.Id) + 1, shown[from]);
        Arrange(others);
        return true;
    }

    /// <summary>Makes an item a sub-item of the one above it, or a normal item again. False if it can't be: the first has none above.</summary>
    public bool SetIndent(ChecklistItem item, int indent)
    {
        if (item.Indent == indent || indent > 0 && Items.FirstOrDefault()?.Id == item.Id) return false;
        item.Indent = indent;
        return true;
    }

    /// <summary>Makes these the note's items, in this order.</summary>
    private void Arrange(IEnumerable<ChecklistItem> items)
    {
        var order = items.Select(i => i.Json).ToList();
        if (_json["items"] is not JsonArray all || all.SequenceEqual(order)) return;
        all.Clear();
        foreach (var i in order) all.Add((JsonNode)i);
        Touch();
    }

    [GeneratedRegex(@"\s*\(due (\d{4}-\d{2}-\d{2})\)$", RegexOptions.CultureInvariant)] private static partial Regex DueInText();
    [GeneratedRegex(@"^(?:[-*•]\s+)?(?:(☑|\[[xX]])|(☐|\[ ]))\s*|^[-*•]\s+", RegexOptions.CultureInvariant)] private static partial Regex MarkInText();

    /// <summary>Makes a list of its text, one item per line. The same rules as itemsFromText on Android.</summary>
    public void TurnIntoList()
    {
        if (IsChecklist) return;
        var items = new JsonArray();
        foreach (var l in RichText.Strip(Content).ReplaceLineEndings("\n").Split('\n'))
        {
            var line = l.StartsWith("▍ ", StringComparison.Ordinal) ? l[2..] : l; // That's how a quote is shown.
            var inner = line.Trim();
            var mark = MarkInText().Match(inner);
            var words = inner[mark.Length..];
            var due = DueInText().Match(words);
            DateOnly? day = due.Success && DateOnly.TryParseExact(due.Groups[1].Value, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d : null;
            if (day != null) words = words[..due.Index];
            if (string.IsNullOrWhiteSpace(words)) continue;
            var json = new JsonObject { ["id"] = Guid.NewGuid().ToString(), ["text"] = words.Trim(), ["checked"] = mark.Groups[1].Success };
            if (items.Count > 0 && (line.StartsWith("  ", StringComparison.Ordinal) || line.StartsWith('\t'))) json["indent"] = 1;
            items.Add((JsonNode)json);
            if (day != null) new ChecklistItem(this, json).Due = day;
        }
        _json["items"] = items;
        _json["isChecklist"] = true;
        _json["content"] = _content = "";
        if (items.Count == 0) InsertItem(0);
        Touch();
    }

    /// <summary>Writes its list out as text. Ticks, due dates and sub-items are kept, so turning it back loses nothing.</summary>
    public void TurnIntoText()
    {
        if (!IsChecklist) return;
        var written = Items.Where(i => !string.IsNullOrWhiteSpace(i.Text)).ToList();
        var ticks = written.Any(i => i.Checked);
        var text = string.Join('\n', written.Select(i => new string(' ', 4 * i.Indent) + (!ticks ? "" : i.Checked ? "☑ " : "☐ ") + i.Text
            + (i.Due is { } due ? $" (due {due.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)})" : "")));
        _json["items"] = new JsonArray();
        _json["isChecklist"] = false;
        _json["content"] = _content = text;
        Touch();
    }

    /// <summary>Puts back only the list of an earlier version.</summary>
    public void RestoreItems(NoteVersion version)
    {
        _json["items"] = version.Json["items"]?.DeepClone() ?? new JsonArray();
        Touch();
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

    /// <summary>1 for a sub-item of the item above it, otherwise 0.</summary>
    public int Indent
    {
        get => (int)Math.Clamp(Note.Long(json, "indent") ?? 0, 0, 1);
        internal set { if (Indent != value) { if (value > 0) json["indent"] = value; else json.Remove("indent"); note.Touch(); } }
    }

    /// <summary>The day it's due, if it has one. Stored as that day's midnight in UTC, as on Android.</summary>
    public DateOnly? Due
    {
        get => Note.Long(json, "due") is { } ms && ms is > -62135596800000 and < 253402300800000 ? DateOnly.FromDateTime(DateTimeOffset.FromUnixTimeMilliseconds(ms).UtcDateTime) : null;
        set
        {
            if (Due == value) return;
            if (value is { } day) json["due"] = new DateTimeOffset(day.ToDateTime(TimeOnly.MinValue), TimeSpan.Zero).ToUnixTimeMilliseconds(); else json.Remove("due");
            note.Touch();
        }
    }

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
    /// <summary>One of the note colours. Null until one is chosen, which isn't the same as choosing none: see spec/sync.md.</summary>
    public string? Color { get => Note.Str(json, "color") is { Length: > 0 } c ? c : null; internal set => json["color"] = value; }
    /// <summary>One of <see cref="LabelIcons"/>. Null until one is chosen.</summary>
    public string? Icon { get => Note.Str(json, "icon") is { Length: > 0 } i ? i : null; internal set => json["icon"] = value; }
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
