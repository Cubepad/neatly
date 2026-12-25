using System.Text.Json.Nodes;
using Neatly.Core.Sync;

namespace Neatly.Core.Tests;

/// <summary>
/// spec/simulate.py for the real code: random devices change one note with wrong clocks and late files,
/// going through the same steps the app does. The scenarios for whole folders are in SyncerTests.
/// </summary>
public sealed partial class MergeTests
{
    internal static string Id(int n) => $"{n:x8}-0000-4000-8000-000000000000";
    private static readonly string NoteId = Id(0xabc);

    private sealed class Log
    {
        public readonly List<string> Texts = [];
        public readonly HashSet<string> Dropped = [];
        public int Cleared;
        public string Text() { Texts.Add($"t{Texts.Count}."); return Texts[^1]; }
    }

    /// <summary>A device with only what the app would have: the note on screen, the doc and its history.</summary>
    private sealed class Device(string id, long clockError, Log log)
    {
        public readonly string Id = id;
        public LocalNote? Note;
        public SyncDoc? Doc;
        public readonly HashSet<string> History = [];

        public static IEnumerable<string> TextsOf(LocalNote n) => n.IsChecklist ? n.Items.Select(i => i.Text).Append(n.Title) : [n.Title, n.Text];

        public void Save(long clock, LocalNote now)
        {
            if (Note != null) log.Dropped.UnionWith(TextsOf(Note).Except(TextsOf(now)));
            var at = Math.Max(clock + clockError, (Note?.ChangedAt ?? 0) + 1);
            Note = now with { ChangedAt = at, UpdatedAt = at };
            var before = Doc;
            Doc = LocalChanges.Absorb(Doc, NoteId, Note, Id, _ => true);
            var view = LocalChanges.View(Doc, _ => true);
            Assert.True((Note with { UpdatedAt = view.UpdatedAt, CreatedAt = view.CreatedAt }).Equals(view), $"SAVED {Show(Note)} SHOWS {Show(view)}");
            Assert.Same(Doc, LocalChanges.Absorb(Doc, NoteId, Note, Id, _ => true));
            Assert.True(before?.Content == null || before.Content.Seen.Within(Doc.Content!.Seen));
        }

        public void Delete(long clock)
        {
            log.Dropped.UnionWith(TextsOf(Note!));
            Doc = LocalChanges.Delete(Doc, NoteId, SyncDoc.NoteKind, clock + clockError, Id);
            Note = null;
            Assert.True(Doc.Gone);
        }

        public void Merge(SyncDoc other)
        {
            var lost = new List<Content>();
            if (Doc != null) Merges?.Add((Doc, other));
            Doc = Doc == null ? other : SyncDoc.Merge(Doc, other, lost);
            foreach (var c in lost) History.UnionWith(c.Shown().Keys);
            // Half the time it's stored and read back, as it would be.
            if (Doc.Changes().Count % 2 == 0) Doc = Reread(Doc);
            Note = Doc.Gone ? null : LocalChanges.View(Doc, _ => true);
        }

        private static string Show(LocalNote n) => string.Join("|", n.Title, n.Text, n.IsChecklist, n.Color, n.Pinned, n.PinOrder, n.Trashed, n.TrashedAt, n.ReminderAt, string.Join(",", n.Items), string.Join(",", n.Labels), string.Join(",", n.Photos));

        public string Look() => Doc == null ? "nothing" : Doc.Gone ? "deleted" : string.Join("|", Note!.Title, Note.Text, Note.IsChecklist, Note.Color, Note.Pinned, Note.Trashed, Note.ReminderAt,
            string.Join(",", Note.Items), string.Join(",", Note.Labels.Order()), string.Join(",", Note.Photos));
    }

    internal static SyncDoc Reread(SyncDoc d)
    {
        var json = d.ToJson().ToJsonString();
        var back = SyncDoc.Parse((JsonObject)JsonNode.Parse(json)!, d.Kind, d.Id, d.IsRecord);
        Assert.Equal(json, back.ToJson().ToJsonString());
        return back;
    }

    private static string Photo(int n) => (n % 2 == 0 ? "sk-" : "") + Id(0x5000 + n);

    private static void Act(Random r, Device d, long clock, Log log)
    {
        if (d.Note is not { } n)
        {
            // Undoing a deletion puts the note back as it was, over whatever is left of it.
            if (d.Doc is { Gone: true } && r.Next(8) == 0) d.Save(clock, new() { Title = log.Text(), Text = log.Text(), CreatedAt = 1, ChangedAt = clock });
            return;
        }
        var items = n.Items.ToList();
        LocalItem NewItem() => new(Id(0x10000 + log.Texts.Count), log.Text(), false, r.Next(2), null);
        var i = items.Count > 0 ? r.Next(items.Count) : -1;
        switch (r.Next(20))
        {
            case 0: d.Save(clock, n with { Title = log.Text() }); break;
            case 1 or 2 when !n.IsChecklist: d.Save(clock, n with { Text = log.Text() }); break;
            case 1 or 2 or 3 or 4 when n.IsChecklist: items.Insert(r.Next(items.Count + 1), NewItem()); d.Save(clock, n with { Items = items }); break;
            case 5 or 6 when i >= 0: items[i] = items[i] with { Text = log.Text() }; d.Save(clock, n with { Items = items }); break;
            case 7 or 8 or 9 when i >= 0: items[i] = items[i] with { Checked = !items[i].Checked }; d.Save(clock, n with { Items = items }); break;
            case 10 when i >= 0: { var x = items[i]; items.RemoveAt(i); items.Insert(r.Next(items.Count + 1), x); d.Save(clock, n with { Items = items }); break; }
            case 11 or 12 when i >= 0: items.RemoveAt(i); d.Save(clock, n with { Items = items }); break;
            case 13 when i >= 0: d.Save(clock, n with { Items = [.. items.Where(x => !x.Checked)] }); break;
            case 14: d.Save(clock, n.IsChecklist ? n with { IsChecklist = false, Items = [], Text = log.Text() } : n with { IsChecklist = true, Text = "", Items = [NewItem(), NewItem()] }); break;
            case 15: d.Save(clock, n with { Pinned = !n.Pinned, PinOrder = clock, Color = "c" + r.Next(5) }); break;
            case 16: { var l = Id(0x900 + r.Next(3)); d.Save(clock, n with { Labels = n.Labels.Contains(l) ? [.. n.Labels.Except([l])] : [.. n.Labels, l], ReminderAt = r.Next(2) == 0 ? null : clock }); break; }
            case 17: { var p = Photo(r.Next(4)); d.Save(clock, n with { Photos = n.Photos.Contains(p) ? [.. n.Photos.Except([p])] : r.Next(2) == 0 ? [p, .. n.Photos] : [.. n.Photos, p] }); break; }
            case 18: d.Save(clock, n with { Trashed = !n.Trashed, TrashedAt = n.Trashed ? null : clock }); break;
            case 19 when r.NextDouble() < 0.4: d.Delete(clock); break;
        }
    }

    [ThreadStatic] private static List<(SyncDoc, SyncDoc)>? Merges;
    [ThreadStatic] private static List<string>? Trace;
    [Fact] public void OneSeed() { if (Environment.GetEnvironmentVariable("NEATLY_SEED") is not { } n) return; Trace = []; var p = Run(int.Parse(n), new Log()); Assert.Fail(p + "\n" + string.Join("\n", Trace)); }
    private static string? Run(int seed, Log log)
    {
        var r = new Random(seed);
        var devices = Enumerable.Range(0, r.Next(4) switch { 0 or 1 => 2, 2 => 3, _ => 4 }).Select(i => new Device(Id(i + 1), new long[] { 0, 0, 0, -500, 500, 1_000_000 }[r.Next(6)], log)).ToList();
        long clock = 1_000_000_000;
        var files = new Dictionary<(string, string), SyncDoc?>();
        devices[0].Save(clock, new() { Title = log.Text(), IsChecklist = true, Items = [.. Enumerable.Range(0, 3).Select(i => new LocalItem(Id(0x100 + i), log.Text(), false, 0, null))], CreatedAt = clock });
        for (var step = r.Next(3, 60); step > 0; step--)
        {
            clock += r.Next(21);
            Trace?.Add($"{clock - 1_000_000_000}: " + string.Join("   ", devices.Select(x => x.Id[7] + " " + (x.Note == null ? x.Look() : string.Join(",", Device.TextsOf(x.Note)) + (x.Note.IsChecklist ? " L" : "")) + " H:" + string.Join(",", x.History))));
            var d = devices[r.Next(devices.Count)];
            var others = devices.Where(o => o != d).ToList();
            switch (r.NextDouble())
            {
                case < 0.55: if (d.Doc != null) Act(r, d, clock, log); break;
                case < 0.8: foreach (var o in others.Where(_ => r.NextDouble() < 0.6)) files[(o.Id, d.Id)] = o.Doc; break;
                default:
                    foreach (var o in others.OrderBy(_ => r.Next())) if (files.GetValueOrDefault((o.Id, d.Id)) is { } f) d.Merge(f);
                    if (d.Doc != null)
                    {
                        var look = d.Look();
                        var cleared = d.Doc.Clear([.. others.Select(o => files.GetValueOrDefault((o.Id, d.Id)))]);
                        if (cleared != d.Doc) log.Cleared++;
                        d.Doc = cleared;
                        if (!cleared.Gone) d.Note = LocalChanges.View(cleared, _ => true);
                        if (d.Look() != look) { Trace?.Add(look + "\n" + d.Look() + "\n" + d.Doc.ToJson().ToJsonString()); return "clearing changed the note"; }
                    }
                    break;
            }
        }
        void Tell() => Trace?.Add(string.Join("\n  ", devices.Select(x => x.Look() + " H:" + string.Join(",", x.History) + "\n" + x.Doc?.ToJson().ToJsonString())));
        Tell();
        for (var round = 0; ; round++)
        {
            if (round == 30) return "never settles";
            var before = devices.Select(d => d.Doc?.ToJson().ToJsonString()).ToList();
            foreach (var d in devices.OrderBy(_ => r.Next())) foreach (var o in devices.OrderBy(_ => r.Next())) if (o != d && o.Doc != null) d.Merge(o.Doc);
            if (before.SequenceEqual(devices.Select(d => d.Doc?.ToJson().ToJsonString()))) break;
        }
        Tell();
        if (devices.Any(d => d.Look() != devices[0].Look())) return "devices disagree";
        var saved = devices.SelectMany(d => d.History).ToHashSet();
        var lost = log.Texts.Except(log.Dropped).Except(devices[0].Doc!.Gone ? [] : Device.TextsOf(devices[0].Note!)).ToList();
        if (lost.Any(t => !saved.Contains(t))) return $"text lost {string.Join(",", lost.Where(t => !saved.Contains(t)))} gone={devices[0].Doc!.Gone} n={devices.Count}";
        return null;
    }

    [Fact]
    public void RandomHistoriesAgreeAndLoseNothing()
    {
        var problems = new System.Collections.Concurrent.ConcurrentBag<string>(); var cleared = 0;
        // NEATLY_RUNS="<first>,<count>" tries more.
        var runs = (Environment.GetEnvironmentVariable("NEATLY_RUNS") ?? "0,1000").Split(',').Select(int.Parse).ToArray();
        Parallel.For(runs[0], runs[0] + runs[1], new ParallelOptions { MaxDegreeOfParallelism = Math.Max(1, Environment.ProcessorCount / 2) }, seed =>
        {
            var log = new Log();
            try { if (Run(seed, log) is { } p) problems.Add($"{p} (seed {seed})"); }
            catch (Exception e) { problems.Add($"{e.GetType().Name}: {e.Message.ReplaceLineEndings(" ")} (seed {seed})"); }
            Interlocked.Add(ref cleared, log.Cleared);
        });
        Assert.True(problems.IsEmpty, $"{problems.Count} problems:\n" + string.Join("\n", problems.Take(8)));
        Assert.True(cleared > runs[1] / 20);
    }

    [Fact]
    public void MovingOneItemChangesOnlyItsPlace()
    {
        var was = Enumerable.Range(0, 50).Select(i => (Id: Id(i), Pos: (long?)(i + 1) * 1000)).ToList();
        var now = was.ToList(); var x = now[40]; now.RemoveAt(40); now.Insert(3, x);
        var places = LocalChanges.Places(now);
        Assert.Equal([x.Id], was.Where(w => places[w.Id] != w.Pos).Select(w => w.Id));
        Assert.Equal(now.Select(n => n.Id), places.OrderBy(p => p.Value).Select(p => p.Key));

        // Squeezed in until there's no room left: everything is spaced out again, still in order.
        var list = new List<(string Id, long? Pos)> { (Id(1), 1), (Id(2), 2), (Id(3), null) };
        list = [list[0], list[2], list[1]];
        places = LocalChanges.Places(list);
        Assert.Equal(list.Select(n => n.Id), places.OrderBy(p => p.Value).Select(p => p.Key));
    }

    [Fact]
    public void UnknownFieldsAreKept()
    {
        var doc = LocalChanges.Absorb(null, NoteId, new() { Title = "a", IsChecklist = true, Items = [new(Id(5), "x", false, 0, null)], ChangedAt = 5 }, Id(1), _ => true);
        var json = doc.ToJson();
        json["mood"] = "sunny"; json["contents"]![0]!["draft"] = new JsonObject { ["a"] = 1 }; json["contents"]![0]!["items"]![0]!["star"] = true; json["reminder"]!["place"] = "home";
        json["labels"]![Id(77)] = true; // A label that hasn't arrived.
        var read = SyncDoc.Parse((JsonObject)JsonNode.Parse(json.ToJsonString())!, SyncDoc.NoteKind, NoteId, false);
        var view = LocalChanges.View(read, _ => false);
        Assert.Empty(view.Labels);
        var after = LocalChanges.Absorb(read, NoteId, view with { Title = "b", ReminderAt = 9, ChangedAt = 10, Items = [view.Items[0] with { Checked = true }] }, Id(1), _ => false).ToJson();
        Assert.Equal("sunny", (string?)after["mood"]);
        Assert.Equal(1, (int?)after["contents"]![0]!["draft"]!["a"]);
        Assert.True((bool?)after["contents"]![0]!["items"]![0]!["star"]);
        Assert.Equal("home", (string?)after["reminder"]!["place"]);
        Assert.True((bool?)after["labels"]![Id(77)]);
        Assert.Equal((9L, "b"), ((long)after["reminder"]!["at"]!, (string)after["contents"]![0]!["title"]!));
    }

    [Fact]
    public void DamagedFilesAreRefused()
    {
        var good = LocalChanges.Absorb(null, NoteId, new() { Title = "a", IsChecklist = true, Items = [new(Id(5), "x", false, 0, null)], Labels = [Id(3)], ChangedAt = 5 }, Id(1), _ => true).ToJson().ToJsonString();
        SyncDoc Try(Action<JsonObject> change) { var o = (JsonObject)JsonNode.Parse(good)!; change(o); return SyncDoc.Parse(o, SyncDoc.NoteKind, NoteId, false); }
        Try(_ => { });
        foreach (var change in new Action<JsonObject>[]
        {
            o => o["syncId"] = Id(9), o => o.Remove("color"), o => o["pinned"] = "yes", o => o["devices"] = new JsonArray("x"), o => o["stamps"]![""] = new JsonArray(5, 7),
            o => o["stamps"] = new JsonObject(), o => o["stamps"]![""] = new JsonArray(-1, 0), o => o["labels"]!["../x"] = true, o => o["trash"] = new JsonObject(), o => o.Remove("trash"), o => o.Remove("reminder"),
            o => o["contents"]![0]!["items"]!.AsArray().Add(o["contents"]![0]!["items"]![0]!.DeepClone()), o => o["contents"]![0]!["title"] = null, o => o["contents"]![0]!["seen"] = 5, o => o["a/b"] = 1,
        }) Assert.Throws<InvalidDataException>(() => Try(change));
        Assert.Throws<NewerFormatException>(() => Try(o => o["format"] = 2L));
        Assert.Throws<NewerFormatException>(() => Try(o => o["locked"] = true));
    }

    [Fact]
    public void OnlyRealPhotoNamesReachTheApp()
    {
        var doc = LocalChanges.Absorb(null, NoteId, new() { Title = "a", Photos = [Photo(1), Photo(2), "../evil", Photo(1) + "\n"], ChangedAt = 5 }, Id(1), _ => true);
        doc.Parts["photos/../../evil"] = new(new(5, Id(1)), 5L);
        Assert.Equal([Photo(1), Photo(2)], LocalChanges.View(doc, _ => true).Photos);
        Assert.Same(doc, LocalChanges.Absorb(doc, NoteId, LocalChanges.View(doc, _ => true), Id(1), _ => true));
    }
}
