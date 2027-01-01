using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Neatly.Core.Sync;

public sealed record LocalItem(string Id, string Text, bool Checked, int Indent, long? Due);

/// <summary>A label as it is on this device. Its colour and icon are null until they're chosen.</summary>
public sealed record LocalLabel(string Name, string? Color, string? Icon, long CreatedAt, long ChangedAt);

/// <summary>A note as an app stores and shows it, without any of the bookkeeping sync needs.</summary>
public sealed record LocalNote
{
    public string Title { get; init; } = "";
    public string Text { get; init; } = "";
    public bool IsChecklist { get; init; }
    public IReadOnlyList<LocalItem> Items { get; init; } = [];
    public string Color { get; init; } = "default";
    public bool Pinned { get; init; }
    public long PinOrder { get; init; }
    public bool Archived { get; init; }
    public bool Trashed { get; init; }
    public long? TrashedAt { get; init; }
    public long? ReminderAt { get; init; }
    public string Repeat { get; init; } = "none";
    public bool ShowLinkPreviews { get; init; } = true;
    /// <summary>The syncIds of its labels, leaving out any this device doesn't have.</summary>
    public IReadOnlyList<string> Labels { get; init; } = [];
    /// <summary>The names of its photos, in order.</summary>
    public IReadOnlyList<string> Photos { get; init; } = [];
    public long CreatedAt { get; init; }
    public long UpdatedAt { get; init; }
    /// <summary>When it last changed here in any way.</summary>
    public long ChangedAt { get; init; }

    public bool Equals(LocalNote? o) => o != null && Sameish(this, o) && Items.SequenceEqual(o.Items) && Photos.SequenceEqual(o.Photos) && Labels.ToHashSet().SetEquals(o.Labels);
    public override int GetHashCode() => HashCode.Combine(Title, Text);

    // Everything but ChangedAt, which is bookkeeping, and a pin's place while it isn't pinned.
    private static bool Sameish(LocalNote a, LocalNote b) =>
        (a.Title, a.Text, a.IsChecklist, a.Color, a.Pinned, a.Archived, a.Trashed) == (b.Title, b.Text, b.IsChecklist, b.Color, b.Pinned, b.Archived, b.Trashed)
        && (!a.Pinned || a.PinOrder == b.PinOrder) && (!a.Trashed || a.TrashedAt == b.TrashedAt)
        && (a.ReminderAt, a.Repeat, a.ShowLinkPreviews, a.CreatedAt, a.UpdatedAt) == (b.ReminderAt, b.Repeat, b.ShowLinkPreviews, b.CreatedAt, b.UpdatedAt);
}

/// <summary>
/// Finds what changed in a note since it was last in step with its <see cref="SyncDoc"/>, and stamps
/// only that. So nothing else in the app has to keep track of changes.
/// </summary>
public static partial class LocalChanges
{
    private const long Gap = 1 << 20;

    [GeneratedRegex("^((sk|cam)-)?[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\z")]
    private static partial Regex PhotoName();
    /// <summary>Photo names become file names, so nothing else may get through.</summary>
    public static bool IsPhotoName(string name) => PhotoName().IsMatch(name);

    private static List<string> PhotosIn(SyncDoc doc) => [.. doc.Parts.Where(p => p.Key.StartsWith("photos/", StringComparison.Ordinal) && doc.Parts.Number(p.Key) != null && IsPhotoName(p.Key["photos/".Length..]))
        .OrderBy(p => doc.Parts.Number(p.Key)).ThenBy(p => p.Key, StringComparer.Ordinal).Select(p => p.Key["photos/".Length..])];

    /// <summary>How the note looks to the app.</summary>
    public static LocalNote View(SyncDoc doc, Func<string, bool> hasLabel)
    {
        var c = doc.Content!; var pin = doc.Parts["pinned"].Value!; var reminder = doc.Parts["reminder"].Value!;
        return new()
        {
            Title = c.Title, Text = c.Text, IsChecklist = c.IsChecklist,
            // Another device may have changed the list while this became text. Its items stay in the doc, out of sight.
            Items = !c.IsChecklist ? [] : [.. c.Items.Select(i => (Id: i, X: c.AllItems[i])).Select(i => new LocalItem(i.Id, i.X.Text("text"), i.X.Flag("checked"), i.X.Number("indent") > 0 ? 1 : 0, i.X.Number("due")))],
            Color = doc.Parts.Text("color"), Pinned = pin["pinned"]!.GetValue<bool>(), PinOrder = pin["pinOrder"]!.GetValue<long>(), Archived = doc.Parts.Flag("archived"),
            Trashed = doc.InTrash, TrashedAt = doc.InTrash ? doc.Parts["trash"].Value!["at"]!.GetValue<long>() : null,
            ReminderAt = reminder["at"]?.GetValue<long>(), Repeat = reminder["repeat"]!.GetValue<string>(),
            ShowLinkPreviews = !doc.Parts.ContainsKey("showLinkPreviews") || doc.Parts.Flag("showLinkPreviews"),
            Labels = [.. doc.Parts.Where(p => p.Key.StartsWith("labels/", StringComparison.Ordinal) && doc.Parts.Flag(p.Key)).Select(p => p.Key["labels/".Length..]).Where(hasLabel)],
            Photos = PhotosIn(doc), CreatedAt = doc.CreatedAt ?? 0, UpdatedAt = doc.UpdatedAt, ChangedAt = doc.Everything().Values.DefaultIfEmpty(0).Max(),
        };
    }

    /// <summary>Half of an emoji can't be written as UTF-8.</summary>
    private static string Clean(string s)
    {
        if (!s.Any(char.IsSurrogate)) return s;
        var b = new StringBuilder(s.Length);
        foreach (var r in s.EnumerateRunes()) b.Append(r.ToString()); // Halves come out as U+FFFD.
        return b.ToString();
    }

    /// <summary>
    /// The doc brought up to date with the note, or the same object if nothing changed. Pass null for a
    /// note that has never synced. A note that was deleted and put back is stamped all over again.
    /// <paramref name="knowsLabel"/> says whether a label has ever reached this device, even if it's been deleted.
    /// </summary>
    public static SyncDoc Absorb(SyncDoc? was, string id, LocalNote n, string me, Func<string, bool> knowsLabel)
    {
        var fresh = was == null || was.Gone;
        var doc = was?.Copy() ?? new SyncDoc { Id = id, Kind = SyncDoc.NoteKind };
        var stamp = new Stamp(doc.NextTime(n.ChangedAt), me);
        var changed = fresh;
        void Set(Parts parts, string key, JsonNode? value, bool force = false)
        {
            if (!force && !fresh && parts.TryGetValue(key, out var p) && JsonNode.DeepEquals(p.Value, value)) return;
            parts[key] = new(stamp, value);
            changed = true;
        }
        // Keeps any fields inside the value that this version doesn't know.
        static JsonObject With(Parts parts, string key, params (string, JsonNode?)[] values)
        {
            var o = parts.TryGetValue(key, out var p) && p.Value is JsonObject old ? (JsonObject)old.DeepClone() : [];
            foreach (var (k, v) in values) o[k] = v;
            return o;
        }

        var c = doc.Content ??= new();
        var known = fresh ? doc.Everything() : null;
        var shown = fresh ? [] : c.Items;
        var stillText = !fresh && !n.IsChecklist && !c.IsChecklist;
        Set(c.Parts, "title", Clean(n.Title));
        Set(c.Parts, "body", With(c.Parts, "body", ("isChecklist", n.IsChecklist), ("text", Clean(n.Text))));

        // Items need ids of their own, which a hand-made backup may not have given them.
        var ids = new HashSet<string>();
        var items = (n.IsChecklist ? n.Items : []).Select(i => ids.Add(i.Id) && i.Id.Length > 0 && Clean(i.Id) == i.Id ? i : i with { Id = SyncId.New() }).ToList();
        ids = [.. items.Select(i => i.Id)];
        var places = Places(items.Select(i => (i.Id, Pos: shown.Contains(i.Id) ? c.AllItems[i.Id].Number("pos") : null)).ToList());
        foreach (var i in items)
        {
            if (!c.AllItems.TryGetValue(i.Id, out var x)) c.AllItems[i.Id] = x = [];
            var before = x.Values.ToList();
            Set(x, "text", Clean(i.Text)); Set(x, "checked", i.Checked); Set(x, "due", i.Due); Set(x, "pos", places[i.Id]);
            if (x.Number("indent") is not { } indent || (indent > 0 ? 1 : 0) != i.Indent) Set(x, "indent", (long)i.Indent);
            // It came back: count its text as new too, or a tick would hide it again.
            if (c.Removed.ContainsKey(i.Id) && (!c.Shows(i.Id) || !x.Values.SequenceEqual(before))) Set(x, "text", Clean(i.Text), force: true);
        }
        var removed = stillText ? [] : (fresh ? c.AllItems.Keys.ToList() : shown).Where(i => !ids.Contains(i)).ToList();
        if (removed.Count > 0) changed = true;
        if (changed)
        {
            if (known != null) c.Seen.Add(known);
            c.Seen.Add(stamp);
        }
        foreach (var i in removed) c.Removed[i] = new(c.Seen);

        Set(doc.Parts, "color", Clean(n.Color));
        Set(doc.Parts, "archived", n.Archived);
        Set(doc.Parts, "locked", false);
        Set(doc.Parts, "showLinkPreviews", n.ShowLinkPreviews);
        var pin = doc.Parts.TryGetValue("pinned", out var p) ? p.Value : null;
        if (pin == null || n.Pinned || pin["pinned"]!.GetValue<bool>()) Set(doc.Parts, "pinned", With(doc.Parts, "pinned", ("pinned", n.Pinned), ("pinOrder", n.PinOrder)));
        else Set(doc.Parts, "pinned", pin.DeepClone());
        Set(doc.Parts, "reminder", With(doc.Parts, "reminder", ("at", n.ReminderAt), ("repeat", Clean(n.Repeat))));
        foreach (var l in n.Labels) Set(doc.Parts, "labels/" + l, true);
        foreach (var l in doc.Parts.Keys.Where(k => k.StartsWith("labels/", StringComparison.Ordinal)).ToList())
        {
            var on = n.Labels.Contains(l["labels/".Length..]);
            // A label that hasn't arrived here isn't one that was taken off.
            if (!on && (fresh || doc.Parts.Flag(l) && knowsLabel(l["labels/".Length..]))) Set(doc.Parts, l, false);
        }
        var had = PhotosIn(doc);
        var photos = n.Photos.Where(IsPhotoName).Distinct().ToList();
        foreach (var (name, pos) in Places([.. photos.Select(x => (x, had.Contains(x) ? doc.Parts.Number("photos/" + x) : null))])) Set(doc.Parts, "photos/" + name, pos);
        foreach (var name in had.Except(photos)) Set(doc.Parts, "photos/" + name, null);
        if (n.Trashed != doc.InTrash || n.Trashed && doc.Parts["trash"].Value!["at"]!.GetValue<long>() != (n.TrashedAt ?? n.UpdatedAt) || !doc.Parts.ContainsKey("trash") || fresh)
            Set(doc.Parts, "trash", n.Trashed ? new JsonObject { ["at"] = n.TrashedAt ?? n.UpdatedAt, ["seen"] = SyncDoc.WriteSeen(c.Seen) } : null);
        if (fresh) foreach (var k in doc.Parts.Keys.ToList()) Set(doc.Parts, k, doc.Parts[k].Value, force: true);

        if (!changed) return was!;
        doc.CreatedAt ??= n.CreatedAt;
        doc.UpdatedAt = Math.Max(doc.UpdatedAt, n.UpdatedAt);
        return doc;
    }

    /// <summary>The same for a label.</summary>
    public static SyncDoc AbsorbLabel(SyncDoc? was, string id, LocalLabel label, string me)
    {
        // A colour or icon never chosen here isn't a change: another device may have chosen one.
        var changed = ((IEnumerable<(string Key, string? Value)>)[("name", label.Name), ("color", label.Color), ("icon", label.Icon)])
            .Where(p => p.Value != null).Select(p => (p.Key, Value: Clean(p.Value!))).Where(p => was?.Parts.TextOrNull(p.Key) != p.Value).ToList();
        if (was is { Gone: false } && changed.Count == 0) return was;
        var doc = was?.Copy() ?? new SyncDoc { Id = id, Kind = SyncDoc.LabelKind };
        var stamp = new Stamp(doc.NextTime(label.ChangedAt), me);
        foreach (var k in was is { Gone: true } ? doc.Parts.Keys.ToList() : []) doc.Parts[k] = doc.Parts[k] with { Stamp = stamp };
        foreach (var (k, v) in changed) doc.Parts[k] = new(stamp, v);
        doc.CreatedAt ??= label.CreatedAt;
        return doc;
    }

    /// <summary>The doc once its note or label has been deleted for good here.</summary>
    public static SyncDoc Delete(SyncDoc? was, string id, string kind, long at, string me)
    {
        if (was == null) return new() { Id = id, Kind = kind, DeletedAt = at, Deleted = new Seen().Add(new Stamp(at, me)) };
        if (was.Gone) return was;
        var doc = was.Copy();
        doc.Deleted = doc.Everything();
        doc.DeletedAt = Math.Max(at, was.DeletedAt ?? 0);
        return doc;
    }

    /// <summary>
    /// A place for every item, moving as few as possible: the longest run already in order keeps its
    /// places, and the rest go between. Only if there's no room does everything get a new place.
    /// </summary>
    internal static Dictionary<string, long> Places(IReadOnlyList<(string Id, long? Pos)> items)
    {
        // Longest increasing run by (pos, id).
        var tails = new List<int>(); var before = new int[items.Count];
        int Compare(int a, int b) => items[a].Pos!.Value.CompareTo(items[b].Pos!.Value) is not 0 and var c ? c : string.CompareOrdinal(items[a].Id, items[b].Id);
        for (var i = 0; i < items.Count; i++)
        {
            if (items[i].Pos == null) continue;
            int lo = 0, hi = tails.Count;
            while (lo < hi) { var mid = (lo + hi) / 2; if (Compare(tails[mid], i) < 0) lo = mid + 1; else hi = mid; }
            before[i] = lo > 0 ? tails[lo - 1] : -1;
            if (lo == tails.Count) tails.Add(i); else tails[lo] = i;
        }
        var kept = new HashSet<int>();
        for (var i = tails.Count > 0 ? tails[^1] : -1; i >= 0; i = before[i]) kept.Add(i);

        var places = new Dictionary<string, long>();
        for (var i = 0; i < items.Count;)
        {
            if (kept.Contains(i)) { places[items[i].Id] = items[i].Pos!.Value; i++; continue; }
            var end = i; while (end < items.Count && !kept.Contains(end)) end++;
            var count = end - i;
            long? low = i > 0 ? places[items[i - 1].Id] : null, high = end < items.Count ? items[end].Pos : null;
            var step = low != null && high != null ? (high.Value - low.Value) / (count + 1) : Gap;
            if (step < 1) return items.Select((x, n) => (x.Id, Pos: (n + 1) * Gap)).ToDictionary(x => x.Id, x => x.Pos);
            var from = low ?? (high ?? Gap * (count + 1)) - step * (count + 1);
            for (var n = 1; i < end; i++, n++) places[items[i].Id] = from + step * n;
        }
        return places;
    }
}
