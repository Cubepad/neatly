using System.Text.Json;
using System.Text.Json.Nodes;
using System.Globalization;
using System.Text;

namespace Neatly.Core.Tests;

/// <summary>Finding, linking, merging and starting notes, compared with what Android recorded (FindingTest.kt).</summary>
public sealed class FindingTests : IDisposable
{
    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }
    private readonly string _root = Path.Combine(Path.GetTempPath(), "neatly-finding-" + Guid.NewGuid());
    private readonly NoteStore _store;
    public FindingTests() => _store = NoteStore.Open(_root, new NoProtection());
    public void Dispose() { _store.Dispose(); Directory.Delete(_root, true); }

    private static readonly JsonElement Android = JsonDocument.Parse(File.ReadAllText(Path.Combine(FixtureTests.Dir, "finding.json"))).RootElement;
    private static IEnumerable<JsonElement> All(string key) => Android.GetProperty(key).EnumerateArray();
    private static TextValue Value(JsonElement e) => new(e[0].GetString()!, e[1].GetInt32(), e[2].GetInt32());

    [Fact]
    public void LinksMatchAndroid()
    {
        foreach (var c in All("links"))
        {
            var t = c.GetProperty("text").GetString()!;
            Assert.Equal(c.GetProperty("links").EnumerateArray().Select(l => l.GetString()!), NoteLinks.In(t));
            for (var pos = 0; pos <= t.Length; pos++)
            {
                var at = c.GetProperty("at")[pos]; var v = new TextValue(t, pos);
                (int, string)? query = at[0].ValueKind == JsonValueKind.Null ? null : (at[0][0].GetInt32(), at[0][1].GetString()!);
                (int, int, string)? title = at[1].ValueKind == JsonValueKind.Null ? null : (at[1][0].GetInt32(), at[1][1].GetInt32(), at[1][2].GetString()!);
                Assert.Equal(query, NoteLinks.QueryAt(v)); Assert.Equal(title, NoteLinks.TitleAt(v)); Assert.Equal(Value(at[2]), NoteLinks.Complete(v, "Done"));
            }
            foreach (var s in c.GetProperty("start").EnumerateArray()) Assert.Equal(Value(s[2]), NoteLinks.Start(new(t, s[0].GetInt32(), s[1].GetInt32())));
        }
    }

    [Fact]
    public void MatchesMatchAndroid()
    {
        foreach (var c in All("matches")) Assert.Equal(c[2].EnumerateArray().Select(n => n.GetInt32()), Finding.Matches(c[0].GetString()!, c[1].GetString()!));
        Assert.Equal("tea TEATEA", Finding.ReplaceAll("oat TEAOAT", Finding.Matches("oat TEAOAT", "Oat"), 3, "TEA").Replace("TEA ", "tea "));
        Assert.Equal("b", Finding.ReplaceAll("aaaab", Finding.Matches("aaaab", "aa"), 2, ""));
    }

    /// <summary>Puts Android's sample notes and labels in the store, and returns them by its numbers.</summary>
    private Dictionary<long, Note> Samples()
    {
        var root = new JsonObject
        {
            ["app"] = "neatly", ["version"] = 1, ["labels"] = new JsonArray(new JsonObject { ["id"] = 1, ["name"] = "Home" }, new JsonObject { ["id"] = 2, ["name"] = "Work" }),
            ["notes"] = new JsonArray([.. All("notes").Select(n =>
            {
                var o = (JsonObject)JsonNode.Parse(n.GetRawText())!;
                o["labels"] = string.Join(",", n.GetProperty("labels").EnumerateArray());
                o["items"] = new JsonArray([.. n.GetProperty("items").EnumerateArray().Select((i, at) => new JsonObject { ["id"] = at.ToString(), ["text"] = i[0].GetString(), ["checked"] = i[1].GetBoolean(), ["indent"] = i[2].GetInt32() })]);
                o["trashedAt"] = n.GetProperty("trashed").GetBoolean() ? 7 : null; o["reminderAt"] = n.GetProperty("reminder").GetBoolean() ? 99 : null;
                if (n.GetProperty("photos").GetInt32() > 0 && n.GetProperty("title").GetString() == "") o["title"] = "Only a photo"; // Backups leave out notes with nothing but photos.
                return o;
            })]),
        };
        _store.Import(Backup.Load(Encoding.UTF8.GetBytes(root.ToJsonString())));
        var found = new Dictionary<long, Note>();
        foreach (var n in All("notes"))
        {
            var note = _store.Notes.Single(x => x.CreatedAt == n.GetProperty("createdAt").GetInt64());
            found[n.GetProperty("id").GetInt64()] = note;
            if (n.GetProperty("photos").GetInt32() == 0) continue;
            note.Json["photos"] = new JsonArray("x"); note.Json["title"] = n.GetProperty("title").GetString();
            note.Replace(note.Json); // Reads the title again.
        }
        return found;
    }

    private string Label(long number) => _store.FindLabel(number == 1 ? "Home" : "Work")!.Id;

    [Fact]
    public void SearchesMatchAndroid()
    {
        var notes = Samples();
        foreach (var c in All("searches"))
        {
            IEnumerable<JsonElement> List(string key) => c.GetProperty(key).EnumerateArray();
            var filters = new SearchFilters
            {
                Scope = Enum.Parse<SearchScope>(c.GetProperty("scope").GetString()!), Type = Enum.Parse<NoteType>(c.GetProperty("type").GetString()!),
                Labels = List("labels").Select(l => Label(l.GetInt64())).ToHashSet(), Colors = List("colors").Select(l => l.GetString()!).ToHashSet(),
                Pinned = c.GetProperty("pinned").GetBoolean(), Reminders = c.GetProperty("reminders").GetBoolean(), Links = c.GetProperty("links").GetBoolean(),
            };
            Assert.Equal(List("found").Select(n => n.GetInt64()), _store.Find(c.GetProperty("query").GetString()!, filters).Select(n => notes.Single(x => x.Value == n).Key));
        }
    }

    private static void Same(JsonElement android, Note mine, Func<long, string> label)
    {
        Assert.Equal((android.GetProperty("title").GetString(), android.GetProperty("content").GetString(), android.GetProperty("isChecklist").GetBoolean(), android.GetProperty("color").GetString(), android.GetProperty("pinned").GetBoolean(), android.GetProperty("pinOrder").GetInt64()),
            (mine.Title, mine.Content, mine.IsChecklist, mine.Color, mine.IsPinned, mine.PinOrder));
        Assert.Equal(android.GetProperty("items").EnumerateArray().Select(i => (i[0].GetString(), i[1].GetBoolean(), i[2].GetInt32())), mine.Items.Select(i => ((string?)i.Text, i.Checked, i.Indent)));
        Assert.Equal(android.GetProperty("labels").EnumerateArray().Select(l => label(l.GetInt64())), mine.LabelIds);
    }

    [Fact]
    public void MergesMatchAndroid()
    {
        var notes = Samples();
        foreach (var c in All("merges"))
        {
            var merged = NoteStore.Merged([.. c[0].EnumerateArray().Select(n => notes[n.GetInt64()])]);
            Same(c[1], merged, Label);
            Assert.Equal(merged.Items.Count, merged.Items.Select(i => i.Id).Distinct().Count());
        }
    }

    [Fact]
    public void TemplatesAndChoicesMatchAndroid()
    {
        var was = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
        try
        {
            Assert.Equal(All("templates").Count(), Template.BuiltIn.Count);
            foreach (var (android, mine) in All("templates").Zip(Template.BuiltIn))
            {
                Assert.Equal((android[0].GetString(), android[1].GetString()), (mine.Name, mine.Blurb));
                var title = android[2].GetProperty("title").GetString()!.Replace("{EEEE, d MMMM}", $"{DateTime.Now:dddd, d MMMM}").Replace("{MMM d}", $"{DateTime.Now:MMM d}");
                var note = (JsonObject)JsonNode.Parse(android[2].GetRawText())!; note["title"] = title;
                Same(JsonDocument.Parse(note.ToJsonString()).RootElement, _store.Create(mine), Label);
            }
        }
        finally { CultureInfo.CurrentCulture = was; }
        Assert.Equal(All("labelIcons").Select(i => i.GetString()!), LabelIcons.All);
    }

    private Note Write(string title, string text = "") { var n = _store.Create(); n.Title = title; n.Content = text; _store.Save(n); return n; }

    [Fact]
    public void LinksLeadToNotes()
    {
        var trip = Write("Trip"); var a = Write("A", "see [[trip ]]"); var b = Write("B"); Write("C", "Trip, but no link");
        var list = _store.Create(checklist: true); list.Title = "L"; list.Items[0].Text = "[[TRIP]]"; _store.Save(list);
        Assert.Equal([a, list], _store.LinkedFrom(trip).OrderBy(n => n.Title)); Assert.Empty(_store.LinkedFrom(b));
        Assert.Same(trip, _store.NoteTitled(" tRIP ")); Assert.Null(_store.NoteTitled("Nothing")); Assert.Null(_store.NoteTitled(" "));
        _store.Trash(trip); Assert.Null(_store.NoteTitled("Trip")); _store.Untrash(trip);
        _store.Trash(a); Assert.Equal([list], _store.LinkedFrom(trip));
        Write("My trip"); Write("Trip [old]"); Write("trip");
        Assert.Equal(["trip", "My trip"], _store.Linkable(b, "TRIP", 6).Select(n => n.Title)); // Two with one title look the same in a link.
        Assert.DoesNotContain(b, _store.Linkable(b, "", 99)); Assert.Single(_store.Linkable(b, "", 1));
    }

    [Fact]
    public void SeveralNotesChangeTogether()
    {
        var a = Write("A"); var b = Write("B"); var c = Write("C"); _store.SetPinned(a, true); _store.SetArchived(b, true);
        Note[] all = [a, b, c]; var was = NoteStore.Places(all); var order = a.PinOrder;
        _store.Trash(all); Assert.All(all, n => Assert.True(n.IsTrashed));
        _store.PutBack(was);
        Assert.Equal([(true, false, false), (false, true, false), (false, false, false)], all.Select(n => (n.IsPinned, n.IsArchived, n.IsTrashed))); Assert.Equal(order, a.PinOrder); Assert.Null(a.TrashedAt);
        _store.SetPinned(all, true); Assert.All(all, n => Assert.True(n is { IsPinned: true, IsArchived: false })); Assert.Equal(order, a.PinOrder);
        var l = _store.AddLabel("L").Id; _store.SetLabel(a, l, true); _store.SetLabel(all, l, true); _store.SetColor(all, "sky");
        Assert.All(all, n => Assert.Equal(("sky", l), (n.Color, Assert.Single(n.LabelIds))));
        // One deleted for good meanwhile stays deleted.
        was = NoteStore.Places(all); _store.SetArchived(all, true); _store.DeleteForever([c]); _store.PutBack(was);
        Assert.Equal(2, _store.Notes.Count); Assert.All(_store.Notes, n => Assert.True(n.IsPinned));
    }

    [Fact]
    public void MergingCanBeUndone()
    {
        var a = Write("A", "one"); var b = Write("B", "two"); _store.SetPinned(b, true);
        var was = NoteStore.Places([a, b]);
        var (merged, missed) = _store.Merge([a, b]);
        Assert.Equal((0, 3, true), (missed, _store.Notes.Count, merged.IsPinned)); Assert.True(a.IsTrashed && b.IsTrashed); Assert.Contains("one", merged.Content); Assert.Contains("two", merged.Content);
        Assert.Same(merged, _store.Notes.Single(n => !n.IsTrashed)); Assert.False(merged.Dirty);
        _store.Unmerge(merged, was);
        Assert.Equal(2, _store.Notes.Count); Assert.All(_store.Notes, n => Assert.False(n.IsTrashed)); Assert.True(b.IsPinned);
    }

    [Fact]
    public void TemplatesAreKeptAndStartNotes()
    {
        var label = _store.AddLabel("Home"); var gone = _store.AddLabel("Gone");
        var list = _store.Create(checklist: true); list.Title = "Pack"; list.Items[0].Text = "Socks"; list.Items[0].Checked = true; list.InsertItem(1, 1).Text = "Wool ones"; _store.Save(list);
        _store.SetColor(list, "mint"); _store.SetLabel(list, label.Id, true); _store.SetLabel(list, gone.Id, true); _store.SetPinned(list, true);
        Assert.NotNull(_store.SaveTemplate(list, "  Packing ")); Assert.NotNull(_store.SaveTemplate(Write("T", "x"), " "));
        _store.DeleteLabel(gone);
        _store.Dispose();
        using (var s = NoteStore.Open(_root, new NoProtection()))
        {
            Assert.Equal([("My template", "T"), ("Packing", "2 items")], s.Templates.Select(t => (t.Name, t.Blurb)));
            var t = s.Templates[1]; var n = s.Create(t); var m = s.Create(t, label.Id);
            Assert.Equal(("Pack", "mint", true, false, false), (n.Title, n.Color, n.IsChecklist, n.IsPinned, s.IsStored(n.Id)));
            Assert.Equal([("Socks", false, 0), ("Wool ones", false, 1)], n.Items.Select(i => (i.Text, i.Checked, i.Indent)));
            Assert.Equal([label.Id], n.LabelIds); Assert.Equal([label.Id], m.LabelIds); Assert.Empty(n.Items.Select(i => i.Id).Intersect(m.Items.Select(i => i.Id)));
            s.Save(n); Assert.True(s.IsStored(n.Id));
            var back = s.DeleteTemplate(t); Assert.Single(s.Templates); back(); Assert.Equal("Packing", s.Templates[1].Name);
            for (var i = 2; i < NoteStore.MaxTemplates; i++) Assert.NotNull(s.SaveTemplate(n, "T" + i));
            Assert.Null(s.SaveTemplate(n, "One more"));
        }
        // Nothing in a template can be read from the file.
        var bytes = File.ReadAllBytes(Path.Combine(_root, "notes.db")); Assert.DoesNotContain("Packing", Encoding.UTF8.GetString(bytes));
    }

    [Fact]
    public void BackupsCarryLabelLooks()
    {
        var n = Write("N"); _store.SetLabel(n, _store.AddLabel("Home", "mint", "home").Id, true); _store.AddLabel("Plain");
        using var s = NoteStore.Open(Path.Combine(_root, "other"), new NoProtection());
        s.Import(_store.Export());
        Assert.Equal([("Home", "mint", "home"), ("Plain", null, null)], s.Labels.Select(l => (l.Name, l.Color, l.Icon)));
    }
}
