using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Neatly.Core.Sync;

namespace Neatly.Core.Tests;

/// <summary>
/// Keeps syncing the same on both apps. fixtures/sync-merges.json records what this app does with a
/// few hundred merges and edits, and fixtures/sync-windows and sync-android are folders written by
/// each app. SyncTest.kt on Android checks the same files.
///
/// If you change the rules on purpose, run with NEATLY_UPDATE_FIXTURES=1, then change the Android
/// app until its tests pass.
/// </summary>
public sealed partial class MergeTests
{
    private static bool Update => Environment.GetEnvironmentVariable("NEATLY_UPDATE_FIXTURES") == "1";
    private const string MergesFile = "sync-merges.json";
    /// <summary>Every sample id ends like this, so the file has ~ instead.</summary>
    private const string IdEnd = "-0000-4000-8000-000000000000";

    private static JsonObject Write(LocalNote n) => new()
    {
        ["title"] = n.Title, ["text"] = n.Text, ["isChecklist"] = n.IsChecklist, ["color"] = n.Color, ["pinned"] = n.Pinned, ["pinOrder"] = n.PinOrder, ["archived"] = n.Archived,
        ["items"] = new JsonArray([.. n.Items.Select(i => new JsonObject { ["id"] = i.Id, ["text"] = i.Text, ["checked"] = i.Checked, ["indent"] = i.Indent, ["due"] = i.Due })]),
        ["trashed"] = n.Trashed, ["trashedAt"] = n.TrashedAt, ["reminderAt"] = n.ReminderAt, ["repeat"] = n.Repeat, ["showLinkPreviews"] = n.ShowLinkPreviews,
        ["labels"] = new JsonArray([.. n.Labels.Select(l => (JsonNode)l)]), ["photos"] = new JsonArray([.. n.Photos.Select(l => (JsonNode)l)]),
        ["createdAt"] = n.CreatedAt, ["updatedAt"] = n.UpdatedAt, ["changedAt"] = n.ChangedAt,
    };

    private static LocalNote ReadNote(JsonNode n) => new()
    {
        Title = (string)n["title"]!, Text = (string)n["text"]!, IsChecklist = (bool)n["isChecklist"]!, Color = (string)n["color"]!, Pinned = (bool)n["pinned"]!, PinOrder = (long)n["pinOrder"]!, Archived = (bool)n["archived"]!,
        Items = [.. n["items"]!.AsArray().Select(i => new LocalItem((string)i!["id"]!, (string)i["text"]!, (bool)i["checked"]!, (int)i["indent"]!, (long?)i["due"]))],
        Trashed = (bool)n["trashed"]!, TrashedAt = (long?)n["trashedAt"], ReminderAt = (long?)n["reminderAt"], Repeat = (string)n["repeat"]!, ShowLinkPreviews = (bool)n["showLinkPreviews"]!,
        Labels = [.. n["labels"]!.AsArray().Select(l => (string)l!)], Photos = [.. n["photos"]!.AsArray().Select(l => (string)l!)],
        CreatedAt = (long)n["createdAt"]!, UpdatedAt = (long)n["updatedAt"]!, ChangedAt = (long)n["changedAt"]!,
    };

    private static JsonObject Pack(SyncDoc d) => new() { ["record"] = d.IsRecord, ["doc"] = d.ToJson() };
    private static SyncDoc Unpack(JsonNode n) => SyncDoc.Parse((JsonObject)n["doc"]!, (string?)n["doc"]!["kind"] ?? SyncDoc.NoteKind, NoteId, (bool)n["record"]!);

    /// <summary>What this app makes of a case's inputs: a, b, edit and me.</summary>
    private static JsonObject Answer(JsonNode c)
    {
        var (a, b, me) = (Unpack(c["a"]!), Unpack(c["b"]!), (string)c["me"]!);
        var lost = new List<Content>();
        var merged = SyncDoc.Merge(a, b, lost);
        var cleared = merged.Clear([b, merged]);
        var o = new JsonObject
        {
            ["a"] = c["a"]!.DeepClone(), ["b"] = c["b"]!.DeepClone(), ["me"] = me, ["edit"] = c["edit"]!.DeepClone(),
            ["merged"] = Pack(merged), ["lost"] = new JsonArray([.. lost.Select(l => (JsonNode)new JsonArray([.. l.Shown().Keys.Order(StringComparer.Ordinal).Select(k => (JsonNode)k)]))]),
            ["cleared"] = Pack(cleared), ["everyoneCleared"] = Pack(merged.Clear([merged])), ["view"] = merged.Gone ? null : Write(LocalChanges.View(merged, l => l != Id(0x901))),
            ["edited"] = Pack(LocalChanges.Absorb(merged, NoteId, ReadNote(c["edit"]!), me, l => l != Id(0x901))),
            ["deleted"] = Pack(LocalChanges.Delete(merged, NoteId, SyncDoc.NoteKind, 5, me)),
        };
        return o;
    }

    private static IEnumerable<JsonObject> NewCases()
    {
        for (var seed = 0; seed < 60; seed++)
        {
            Merges = [];
            Assert.Null(Run(seed, new Log()));
            var r = new Random(seed);
            foreach (var (a, b) in Merges.Where(m => !JsonNode.DeepEquals(m.Item1.ToJson(), m.Item2.ToJson())).OrderBy(_ => r.Next()).Take(3))
            {
                var merged = SyncDoc.Merge(a, b);
                var n = merged.Gone ? new LocalNote { Title = "Back 😀", IsChecklist = true, Items = [new(Id(0x100), "again", false, 0, null)], ChangedAt = 7 } : LocalChanges.View(merged, _ => true);
                var items = n.Items.ToList();
                if (items.Count > 1) { (items[0], items[^1]) = (items[^1], items[0]); items[0] = items[0] with { Checked = !items[0].Checked, Due = 86_400_000 }; }
                if (r.Next(2) == 0) items.Insert(r.Next(items.Count + 1), new(Id(0x7000 + seed), "é \"new\" \\ \n\t<&>\uD83D", false, 1, null));
                if (r.Next(4) == 0 && items.Count > 0) items.RemoveAt(0);
                n = n with { Items = n.IsChecklist ? items : [], Text = n.IsChecklist ? "" : n.Text + "日本", Repeat = "weekly", ReminderAt = 99, Labels = [.. n.Labels.Skip(1), Id(0x902)], ChangedAt = r.Next(2) == 0 ? n.ChangedAt + 5 : 3 };
                if (r.Next(5) == 0) n = n with { IsChecklist = !n.IsChecklist, Items = [], Trashed = true, TrashedAt = 44 };
                yield return new() { ["a"] = Pack(a), ["b"] = Pack(b), ["me"] = Id(r.Next(1, 6)), ["edit"] = Write(n) };
            }
            Merges = null;
        }
    }

    [Fact]
    public void MergesMatchTheFixture()
    {
        var file = Path.Combine(FixtureTests.Dir, MergesFile);
        if (Update) File.WriteAllText(file, "[\n" + string.Join(",\n", NewCases().Select(c => Answer(JsonNode.Parse(c.ToJsonString())!).ToJsonString().Replace(IdEnd, "~"))) + "\n]\n");
        var cases = JsonNode.Parse(File.ReadAllText(file).Replace("~", IdEnd))!.AsArray();
        Assert.True(cases.Count > 60);
        foreach (var c in cases) Assert.Equal(c!.ToJsonString(), Answer(c!).ToJsonString());
    }

    private const string FolderPassword = "sample-påssword"; // Protects sample data only.

    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }

    /// <summary>Each app must be able to join a folder the other one started.</summary>
    [Theory]
    [InlineData("sync-windows")] [InlineData("sync-android")]
    public void FoldersFromBothAppsOpen(string name)
    {
        var temp = Path.Combine(Path.GetTempPath(), "neatly-folder-" + Guid.NewGuid());
        var folder = Path.Combine(FixtureTests.Dir, name);
        try
        {
            if (Update && name == "sync-windows")
            {
                if (Directory.Exists(folder)) Directory.Delete(folder, true); // Made here, and only here.
                Directory.CreateDirectory(folder);
                using var s = NoteStore.Open(Path.Combine(temp, "from"), new NoProtection());
                var sync = Syncer.Start(s, new DiskFolder(folder), FolderPassword, "Sample PC", "1.0");
                var trip = s.Create(); trip.Title = "Trip 😀"; trip.Content = "**Lisbon**\n日本語 \"quotes\" \\ / <b>"; s.Save(trip); s.SetColor(trip, "mint"); s.SetPinned(trip, true);
                var list = s.Create(checklist: true); list.Title = "Shopping"; list.Items[0].Text = "Milk"; list.Items[0].Checked = true; list.InsertItem(1, 1).Text = "Oat milk"; list.InsertItem(2).Text = "Bread"; s.Save(list);
                s.SetLabel(list, s.AddLabel("Home", "mint", "home").Id, true);
                var gone = s.Create(); gone.Title = "Deleted"; s.Save(gone); s.DeleteForever([gone]);
                sync.Sync();
            }
            // Work on a copy, since joining writes to the folder.
            var copy = Path.Combine(temp, "shared");
            foreach (var f in Directory.GetFiles(folder, "*", SearchOption.AllDirectories)) { var to = Path.Combine(copy, Path.GetRelativePath(folder, f)); Directory.CreateDirectory(Path.GetDirectoryName(to)!); File.Copy(f, to); }
            using var store = NoteStore.Open(Path.Combine(temp, "to"), new NoProtection());
            var report = Syncer.Join(store, new DiskFolder(copy), FolderPassword, "Test", "1.0")!.Sync();
            Assert.Empty(report.Unreadable); Assert.False(report.NeedsUpdate); Assert.NotNull(Assert.Single(report.Devices).Name);
            Assert.Equal(["Shopping", "Trip 😀"], store.Notes.Select(n => n.Title).Order(StringComparer.Ordinal));
            var t = store.Notes.Single(n => n.Title != "Shopping"); var l = store.Notes.Single(n => n.Title == "Shopping");
            Assert.Equal(("**Lisbon**\n日本語 \"quotes\" \\ / <b>", "mint", true), (t.Content, t.Color, t.IsPinned));
            Assert.Equal([("Milk", true, 0), ("Oat milk", false, 1), ("Bread", false, 0)], l.Items.Select(i => (i.Text, i.Checked, i.Indent)));
            var home = store.LabelById(l.LabelIds.Single())!;
            Assert.Equal(("Home", "mint", "home"), (home.Name, home.Color, home.Icon));
        }
        finally { if (Directory.Exists(temp)) Directory.Delete(temp, true); }
    }
}
