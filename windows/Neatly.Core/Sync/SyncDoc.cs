using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Sync;

/// <summary>When something changed, and on which device. The higher one wins.</summary>
public readonly record struct Stamp(long Time, string Device) : IComparable<Stamp>
{
    public int CompareTo(Stamp o) => Time != o.Time ? Time.CompareTo(o.Time) : string.CompareOrdinal(Device, o.Device);
}

/// <summary>How much something includes: for each device, the time of its latest change in there.</summary>
public sealed class Seen : SortedDictionary<string, long>
{
    public Seen() : base(StringComparer.Ordinal) { }
    public Seen(IDictionary<string, long> o) : base(o, StringComparer.Ordinal) { }

    public bool Covers(Stamp s) => TryGetValue(s.Device, out var t) && t >= s.Time;
    public bool Within(Seen o) => this.All(e => o.Covers(new(e.Value, e.Key)));

    public Seen Add(Stamp s)
    {
        if (!Covers(s)) this[s.Device] = s.Time;
        return this;
    }

    public Seen Add(Seen o)
    {
        foreach (var (d, t) in o) Add(new Stamp(t, d));
        return this;
    }

    public static Seen Join(Seen a, Seen b) => new Seen(a).Add(b);
}

/// <summary>One separately stamped value. Never change <see cref="Value"/>; make a new part.</summary>
public sealed record Part(Stamp Stamp, JsonNode? Value)
{
    /// <summary>The newer of the two. Equal stamps should mean equal values; if not, every device must still pick the same.</summary>
    public static Part Newest(Part a, Part b) => a.Stamp.CompareTo(b.Stamp) is not 0 and var c ? c > 0 ? a : b
        : string.CompareOrdinal(Plain(a.Value), Plain(b.Value)) >= 0 ? a : b;

    /// <summary>A value as text, the same on Android. Only for choosing between two, so nothing needs escaping.</summary>
    private static string Plain(JsonNode? n) => n switch
    {
        null => "null",
        JsonObject o => "{" + string.Join(",", o.OrderBy(e => e.Key, StringComparer.Ordinal).Select(e => e.Key + ":" + Plain(e.Value))) + "}",
        JsonArray a => "[" + string.Join(",", a.Select(Plain)) + "]",
        JsonValue v when v.TryGetValue(out string? s) => s,
        _ => n.ToJsonString(),
    };
}

public sealed class Parts : SortedDictionary<string, Part>
{
    public Parts() : base(StringComparer.Ordinal) { }
    public Parts(IDictionary<string, Part> o) : base(o, StringComparer.Ordinal) { }

    public static Parts Join(Parts a, Parts b)
    {
        var all = new Parts(a);
        foreach (var (k, p) in b) all[k] = all.TryGetValue(k, out var mine) ? Part.Newest(mine, p) : p;
        return all;
    }

    public string Text(string key) => this[key].Value!.GetValue<string>();
    public string? TextOrNull(string key) => TryGetValue(key, out var p) && p.Value is JsonValue v && v.TryGetValue(out string? s) ? s : null;
    public bool Flag(string key) => TryGetValue(key, out var p) && p.Value is JsonValue v && v.TryGetValue(out bool b) && b;
    public long? Number(string key) => TryGetValue(key, out var p) && p.Value is JsonValue v && v.TryGetValue(out long n) ? n : null;
}

/// <summary>A note's title, text and checklist.</summary>
public sealed class Content
{
    public Parts Parts = [];
    /// <summary>Every item, including removed ones, which stay hidden until every device has the removal.</summary>
    public SortedDictionary<string, Parts> AllItems = new(StringComparer.Ordinal);
    public SortedDictionary<string, Seen> Removed = new(StringComparer.Ordinal);
    public Seen Seen = [];

    public string Title => Parts.Text("title");
    public bool IsChecklist => Parts["body"].Value!["isChecklist"]!.GetValue<bool>();
    public string Text => Parts["body"].Value!["text"]!.GetValue<string>();

    public Content Copy() => new()
    {
        Parts = new(Parts), Seen = new(Seen),
        AllItems = new(AllItems.ToDictionary(i => i.Key, i => new Parts(i.Value)), StringComparer.Ordinal),
        Removed = new(Removed.ToDictionary(i => i.Key, i => new Seen(i.Value)), StringComparer.Ordinal),
    };

    /// <summary>Whether an item shows. New text, or an untick, that the removal didn't know about brings it back.</summary>
    public bool Shows(string id) => AllItems.TryGetValue(id, out var x)
        && (!Removed.TryGetValue(id, out var gone) || !gone.Covers(x["text"].Stamp) || (!x.Flag("checked") && !gone.Covers(x["checked"].Stamp)));

    /// <summary>The items that show, in order.</summary>
    public List<string> Items => [.. AllItems.Keys.Where(Shows).OrderBy(i => AllItems[i].Number("pos")).ThenBy(i => i, StringComparer.Ordinal)];

    /// <summary>The text on screen, with the newest stamp of each.</summary>
    public Dictionary<string, Stamp> Shown()
    {
        var all = new Dictionary<string, Stamp>();
        void Add(string text, Stamp s) { if (text.Trim().Length > 0 && (!all.TryGetValue(text, out var was) || s.CompareTo(was) > 0)) all[text] = s; }
        Add(Title, Parts["title"].Stamp);
        if (IsChecklist) foreach (var i in Items) Add(AllItems[i].Text("text"), AllItems[i]["text"].Stamp);
        else Add(Text, Parts["body"].Stamp);
        return all;
    }

    public static Content Join(Content a, Content b)
    {
        var all = new Content { Parts = Parts.Join(a.Parts, b.Parts), Seen = Seen.Join(a.Seen, b.Seen) };
        foreach (var id in a.AllItems.Keys.Union(b.AllItems.Keys))
        {
            var (x, y) = (a.AllItems.GetValueOrDefault(id), b.AllItems.GetValueOrDefault(id));
            if (x != null && y != null) all.AllItems[id] = Parts.Join(x, y);
            else if (!(x ?? y)!.Values.All(p => (x != null ? b : a).Seen.Covers(p.Stamp))) all.AllItems[id] = (x ?? y)!; // Otherwise it was removed there and cleared.
            if (!all.AllItems.ContainsKey(id)) continue;
            var gone = Seen.Join(a.Removed.GetValueOrDefault(id) ?? [], b.Removed.GetValueOrDefault(id) ?? []);
            if (gone.Count > 0) all.Removed[id] = gone;
        }
        return all;
    }
}

/// <summary>The file was written by a newer version of Neatly, or uses something this version can't sync yet.</summary>
public sealed class NewerFormatException() : Exception("Update Neatly to sync this note");

/// <summary>
/// One note or label as it is in the sync folder, with everything needed to merge it. See spec/sync.md;
/// Android has the same in SyncDoc.kt, and both are checked against fixtures/sync-merges.json.
/// </summary>
public sealed class SyncDoc
{
    public const string NoteKind = "note", LabelKind = "label";
    private const long MaxTime = 1L << 53;
    private static readonly string[] NotParts = ["format", "syncId", "devices", "createdAt", "updatedAt", "deletedAt", "kind", "labels", "photos", "pinOrder", "stamps", "deleted", "contents"];

    public required string Id { get; init; }
    public required string Kind { get; init; }
    /// <summary>Everything outside the contents: colour, pin, labels ("labels/&lt;id&gt;"), a label's name, and fields this version doesn't know.</summary>
    public Parts Parts = [];
    public Seen Deleted = [];
    public long? CreatedAt, DeletedAt;
    public long UpdatedAt;
    /// <summary>Null for labels, and for a deleted note once it's cleared.</summary>
    public Content? Content;

    /// <summary>Only a record that this was deleted, with nothing left of it.</summary>
    public bool IsRecord => Parts.Count == 0 && Content == null;

    /// <summary>Deleted for good, with nothing here that the deletion didn't know about.</summary>
    public bool Gone => Changes().Within(Deleted);

    public SyncDoc Copy() => new() { Id = Id, Kind = Kind, Parts = new(Parts), Deleted = new(Deleted), CreatedAt = CreatedAt, DeletedAt = DeletedAt, UpdatedAt = UpdatedAt, Content = Content?.Copy() };

    public Seen Changes()
    {
        var all = new Seen();
        foreach (var p in Parts.Values) all.Add(p.Stamp);
        if (Content is not { } c) return all;
        all.Add(c.Seen);
        foreach (var p in c.Parts.Values.Concat(c.AllItems.Values.SelectMany(i => i.Values))) all.Add(p.Stamp);
        return all;
    }

    public Seen Everything() => Changes().Add(Deleted);

    /// <summary>The time for a change made here at <paramref name="at"/>. It's always later than what it was based on, even if a clock is wrong.</summary>
    public long NextTime(long at) => Math.Max(at, Everything().Values.DefaultIfEmpty(-1).Max() + 1);

    /// <summary>In the trash, unless someone edited the note without knowing it was.</summary>
    public bool InTrash => Parts.TryGetValue("trash", out var p) && p.Value is JsonObject t && Content != null && Content.Seen.Within(ReadSeen(t["seen"]));

    // ---- Merging -----------------------------------------------------------------------------

    /// <summary>
    /// Both versions as one. The order doesn't matter. <paramref name="lost"/> gets any version with text
    /// that the result doesn't show and the other side never saw, to keep in Version history.
    /// </summary>
    public static SyncDoc Merge(SyncDoc a, SyncDoc b, List<Content>? lost = null)
    {
        if (a.Id != b.Id || a.Kind != b.Kind) throw new InvalidDataException("Not the same note");
        var all = new SyncDoc
        {
            Id = a.Id, Kind = a.Kind, Parts = Parts.Join(a.Parts, b.Parts), Deleted = Seen.Join(a.Deleted, b.Deleted),
            CreatedAt = a.CreatedAt is { } x && b.CreatedAt is { } y ? Math.Min(x, y) : a.CreatedAt ?? b.CreatedAt,
            DeletedAt = a.DeletedAt is { } p && b.DeletedAt is { } q ? Math.Max(p, q) : a.DeletedAt ?? b.DeletedAt,
            UpdatedAt = Math.Max(a.UpdatedAt, b.UpdatedAt),
            Content = a.Content != null && b.Content != null ? Content.Join(a.Content, b.Content) : a.Content ?? b.Content,
        };
        if (lost != null && a.Content != null && b.Content != null)
        {
            var shown = all.Content!.Shown();
            foreach (var (side, other) in new[] { (a.Content, b.Content), (b.Content, a.Content) })
                if (side.Shown().Any(t => !shown.ContainsKey(t.Key) && !other.Seen.Covers(t.Value))) lost.Add(side);
        }
        return all;
    }

    /// <summary>
    /// Lets go of what's been removed, once every other device's file includes the removal and everything
    /// it removes. Pass null for a device whose file is missing or can't be read: then nothing is cleared.
    /// </summary>
    public SyncDoc Clear(IReadOnlyList<SyncDoc?> others)
    {
        if (IsRecord || others.Any(o => o == null)) return this;
        if (Gone)
        {
            var changes = Changes();
            return others.All(o => o!.Gone && changes.Within(o.Deleted)) ? new() { Id = Id, Kind = Kind, Deleted = Deleted, DeletedAt = DeletedAt ?? Deleted.Values.DefaultIfEmpty(0).Max() } : this;
        }
        if (Content is not { } c || others.Any(o => o!.Content == null)) return this;
        var done = c.Removed.Where(r => !c.Shows(r.Key) && others.All(o => r.Value.Within(o!.Content!.Seen) && c.AllItems[r.Key].Values.All(p => o.Content.Seen.Covers(p.Stamp)))).Select(r => r.Key).ToList();
        if (done.Count == 0) return this;
        var copy = Copy();
        foreach (var id in done) { copy.Content!.Removed.Remove(id); copy.Content.AllItems.Remove(id); }
        return copy;
    }

    /// <summary>Whether <see cref="Clear"/> might have something to do.</summary>
    public bool HasLeftovers => !IsRecord && (Gone || Content is { } c && c.Removed.Keys.Any(i => !c.Shows(i)));

    // ---- Reading -----------------------------------------------------------------------------

    private static InvalidDataException Bad(string what) => new("Not a valid sync file: " + what);
    private static T Need<T>(JsonNode? n, string what) => n is JsonValue v && v.TryGetValue(out T? x) ? x : throw Bad(what);
    private static JsonObject Obj(JsonNode? n, string what) => n as JsonObject ?? throw Bad(what);
    private static long Time(JsonNode? n) => Need<long>(n, "time") is >= 0 and <= MaxTime and var t ? t : throw Bad("time");

    /// <summary>A "seen" that names devices in full, as this class keeps them.</summary>
    internal static Seen ReadSeen(JsonNode? n) => new(Obj(n, "seen").ToDictionary(e => e.Key, e => Time(e.Value)));
    internal static JsonObject WriteSeen(Seen s) => new(s.Select(e => KeyValuePair.Create(e.Key, (JsonNode?)e.Value)));

    /// <summary>Reads a file's JSON. Files are untrusted even once they open, so everything is checked.</summary>
    public static SyncDoc Parse(JsonObject o, string kind, string id, bool record)
    {
        if (Need<long>(o["format"], "format") > 1) throw new NewerFormatException();
        if (Need<string>(o["syncId"], "syncId") != id) throw Bad("syncId");
        var devices = (o["devices"] as JsonArray ?? throw Bad("devices")).Select(d => SyncId.Clean(Need<string>(d, "device")) ?? throw Bad("device")).ToArray();
        string Device(long n) => n >= 0 && n < devices.Length ? devices[n] : throw Bad("device");
        Seen SeenIn(JsonNode? n) => new(Obj(n, "seen").ToDictionary(e => Device(int.TryParse(e.Key, out var i) ? i : -1), e => Time(e.Value)));
        Stamp StampIn(JsonNode? n) => n is JsonArray { Count: 2 } a ? new(Time(a[0]), Device(Need<long>(a[1], "device"))) : throw Bad("stamp");
        Parts PartsIn(IEnumerable<(string Key, JsonNode? Value)> values, JsonNode? stamps)
        {
            var s = Obj(stamps, "stamps");
            return new(values.ToDictionary(v => v.Key, v => new Part(StampIn(s[v.Key] ?? s[""]), v.Value?.DeepClone())));
        }

        var doc = new SyncDoc { Id = id, Kind = kind, Deleted = SeenIn(o["deleted"]) };
        if (record)
        {
            if (Need<string>(o["kind"], "kind") != kind) throw Bad("kind");
            doc.DeletedAt = Time(o["deletedAt"]);
            return doc;
        }
        doc.CreatedAt = Time(o["createdAt"]);
        if (o["deletedAt"] is { } deletedAt) doc.DeletedAt = Time(deletedAt);
        var parts = o.Where(e => !NotParts.Contains(e.Key)).Select(e => e.Key.Contains('/') ? throw Bad(e.Key) : (e.Key, e.Value)).ToList();
        if (kind == LabelKind)
        {
            doc.Parts = PartsIn(parts, o["stamps"]);
            if (string.IsNullOrWhiteSpace(Need<string>(o["name"], "name"))) throw Bad("name");
            return doc;
        }

        doc.UpdatedAt = Time(o["updatedAt"]);
        foreach (var (l, v) in Obj(o["labels"], "labels")) parts.Add(($"labels/{SyncId.Clean(l) ?? throw Bad("label")}", Need<bool>(v, "label")));
        foreach (var (p, v) in Obj(o["photos"], "photos")) parts.Add(($"photos/{p}", v == null ? null : Need<long>(v, "photo")));
        parts.RemoveAll(p => p.Item1 == "pinned");
        parts.Add(("pinned", new JsonObject { ["pinned"] = Need<bool>(o["pinned"], "pinned"), ["pinOrder"] = Need<long>(o["pinOrder"], "pinOrder") }));
        _ = Need<string>(o["color"], "color"); _ = Need<bool>(o["archived"], "archived");
        _ = Need<string>(Obj(o["reminder"], "reminder")["repeat"], "repeat");
        if (o["reminder"]!["at"] is { } at) _ = Time(at);
        if (!o.ContainsKey("trash")) throw Bad("trash");
        if (o["trash"] is { } trash)
        {
            parts.RemoveAll(p => p.Item1 == "trash");
            parts.Add(("trash", new JsonObject { ["at"] = Time(Obj(trash, "trash")["at"]), ["seen"] = WriteSeen(SeenIn(trash["seen"])) }));
        }
        doc.Parts = PartsIn(parts.Select(p => (p.Item1, p.Item2)), o["stamps"]);

        // Locked notes come in part 4. Until then, leave them alone.
        if (Need<bool>(o["locked"], "locked") || o["contents"] is not JsonArray { Count: 1 } contents || Obj(contents[0], "contents")["sealed"] != null) throw new NewerFormatException();
        var c = (JsonObject)contents[0]!;
        doc.Content = new()
        {
            Seen = SeenIn(c["seen"]),
            Parts = PartsIn(c.Where(e => e.Key is not ("seen" or "items" or "removed" or "stamps")).Select(e => (e.Key, e.Value)), c["stamps"]),
        };
        _ = Need<string>(c["title"], "title"); _ = Need<bool>(Obj(c["body"], "body")["isChecklist"], "isChecklist"); _ = Need<string>(c["body"]!["text"], "text");
        foreach (var n in c["items"] as JsonArray ?? throw Bad("items"))
        {
            var i = Obj(n, "item");
            _ = Need<string>(i["text"], "text"); _ = Need<bool>(i["checked"], "checked"); _ = Need<long>(i["indent"], "indent");
            if (Math.Abs(Need<long>(i["pos"], "pos") / 2) > MaxTime) throw Bad("pos");
            if (i["due"] is { } due) _ = Need<long>(due, "due");
            if (!doc.Content.AllItems.TryAdd(Need<string>(i["id"], "id"), PartsIn(i.Where(e => e.Key is not ("id" or "stamps")).Select(e => (e.Key, e.Value)), i["stamps"]))) throw Bad("item id");
        }
        foreach (var (i, s) in Obj(c["removed"], "removed")) if (doc.Content.AllItems.ContainsKey(i)) doc.Content.Removed[i] = SeenIn(s);
        return doc;
    }

    // ---- Writing -----------------------------------------------------------------------------

    /// <summary>The same doc always gives the same JSON, on both apps, so it can be compared as text.</summary>
    public JsonObject ToJson()
    {
        var trash = Parts.TryGetValue("trash", out var t) && t.Value is JsonObject to ? ReadSeen(to["seen"]) : null;
        var named = Everything();
        if (trash != null) named.Add(trash);
        if (Content != null) foreach (var s in Content.Removed.Values) named.Add(s);
        var devices = named.Keys.ToList();
        JsonObject SeenOut(Seen s) => new(s.Select(e => KeyValuePair.Create(devices.IndexOf(e.Key).ToString(), (JsonNode?)e.Value)));
        JsonArray StampOut(Stamp s) => new(s.Time, devices.IndexOf(s.Device));
        JsonObject StampsOut(Parts parts)
        {
            // The commonest stamp goes in once, under "".
            var usual = parts.Values.GroupBy(p => p.Stamp).OrderByDescending(g => g.Count()).ThenByDescending(g => g.Key).First().Key;
            var o = new JsonObject { [""] = StampOut(usual) };
            foreach (var (k, p) in parts) if (p.Stamp != usual) o[k] = StampOut(p.Stamp);
            return o;
        }
        static void Put(JsonObject o, Parts parts, Func<string, bool>? which = null)
        {
            foreach (var (k, p) in parts) if (which == null || which(k)) o[k] = p.Value?.DeepClone();
        }

        var json = new JsonObject { ["format"] = 1, ["syncId"] = Id, ["devices"] = new JsonArray([.. devices.Select(d => (JsonNode)d)]) };
        if (IsRecord)
        {
            json["kind"] = Kind; json["deletedAt"] = DeletedAt ?? 0; json["deleted"] = SeenOut(Deleted);
            return json;
        }
        json["createdAt"] = CreatedAt ?? 0;
        if (DeletedAt != null) json["deletedAt"] = DeletedAt;
        Put(json, Parts, k => k is not ("pinned" or "trash") && !k.Contains('/'));
        if (Kind == NoteKind)
        {
            json["updatedAt"] = UpdatedAt;
            foreach (var (k, v) in (JsonObject)Parts["pinned"].Value!) json[k] = v!.DeepClone();
            json["trash"] = trash == null ? null : new JsonObject { ["at"] = Parts["trash"].Value!["at"]!.DeepClone(), ["seen"] = SeenOut(trash) };
            foreach (var map in (string[])["labels", "photos"])
                json[map] = new JsonObject(Parts.Where(p => p.Key.StartsWith(map + "/", StringComparison.Ordinal)).Select(p => KeyValuePair.Create(p.Key[(map.Length + 1)..], p.Value.Value?.DeepClone())));
        }
        json["stamps"] = StampsOut(Parts);
        json["deleted"] = SeenOut(Deleted);
        if (Content is not { } c) return json;
        var content = new JsonObject { ["seen"] = SeenOut(c.Seen) };
        Put(content, c.Parts);
        content["items"] = new JsonArray([.. c.AllItems.OrderBy(i => i.Value.Number("pos")).ThenBy(i => i.Key, StringComparer.Ordinal).Select(i =>
        {
            var item = new JsonObject { ["id"] = i.Key };
            Put(item, i.Value);
            item["stamps"] = StampsOut(i.Value);
            return (JsonNode)item;
        })]);
        content["removed"] = new JsonObject(c.Removed.Select(r => KeyValuePair.Create(r.Key, (JsonNode?)SeenOut(r.Value))));
        content["stamps"] = StampsOut(c.Parts);
        json["contents"] = new JsonArray(content);
        return json;
    }
}
