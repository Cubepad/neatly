using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;

namespace Neatly.Core.Tests;

public sealed class NoteStoreTests : IDisposable
{
    /// <summary>Stands in for Windows' own protection: a key only opens for the "account" that made it.</summary>
    private sealed class Account(byte id) : IKeyProtector
    {
        public byte[] Protect(byte[] key) => [id, .. key];
        public byte[] Unprotect(byte[] data) => data[0] == id ? data[1..] : throw new CryptographicException("Not yours");
    }

    private readonly string _folder = Path.Combine(Path.GetTempPath(), "neatly-test-" + Guid.NewGuid());
    private string File_ => Path.Combine(_folder, "notes.db");
    public void Dispose() { if (Directory.Exists(_folder)) Directory.Delete(_folder, true); }

    private NoteStore Open(byte account = 1) => NoteStore.Open(_folder, new Account(account));
    private static Backup Sample => Backup.Load(Encoding.UTF8.GetBytes(File.ReadAllText(Path.Combine(FixtureTests.Dir, "backup.json")).Replace("\r\n", "\n")));
    private static Backup BackupOf(string notes, string labels = "[]") => Backup.Load(Encoding.UTF8.GetBytes($$"""{"app":"neatly","version":1,"labels":{{labels}},"notes":{{notes}}}"""));

    private static Note Write(NoteStore s, string title, string content = "")
    {
        var n = s.Create(); n.Title = title; n.Content = content; s.Save(n);
        return n;
    }

    private void Sql(string sql)
    {
        using var db = new SqliteConnection($"Data Source={File_};Pooling=False");
        db.Open();
        using var c = db.CreateCommand(); c.CommandText = sql; c.ExecuteNonQuery();
    }

    [Fact]
    public void NotesSurviveReopening()
    {
        string id, list;
        using (var s = Open())
        {
            id = Write(s, "Títle 😀", "one\r\ntwo").Id;
            var l = s.Create(checklist: true); l.Items[0].Text = "Milk"; l.Items[0].Checked = true; l.InsertItem(1, 1).Text = "Eggs"; s.Save(l); list = l.Id;
        }
        using (var s = Open())
        {
            Assert.Equal(2, s.Notes.Count);
            var n = s.Notes.Single(n => n.Id == id);
            Assert.Equal(("Títle 😀", "one\r\ntwo"), (n.Title, n.Content));
            Assert.Equal([("Milk", true, 0), ("Eggs", false, 1)], s.Notes.Single(n => n.Id == list).Items.Select(i => (i.Text, i.Checked, i.Indent)));
            Assert.All(s.Notes, n => Assert.Equal(n.Id, SyncId.Clean(n.Id)));
        }
    }

    [Fact]
    public void TickingAnItemTicksItsSubItems()
    {
        using var s = Open();
        var l = s.Create(checklist: true); l.Items[0].Text = "Paint";
        l.InsertItem(1, 1).Text = "Primer"; l.InsertItem(2, 1).Text = "Brush"; l.InsertItem(3).Text = "Tidy"; l.InsertItem(4, 1).Text = "Sweep";
        l.Tick(l.Items[0], true);
        Assert.Equal([true, true, true, false, false], l.Items.Select(i => i.Checked));
        l.Tick(l.Items[1], false);
        l.Tick(l.Items[0], false); // Unticking leaves them.
        Assert.Equal([false, false, true, false, false], l.Items.Select(i => i.Checked));
        l.Tick(l.Items[4], true);
        Assert.Equal([false, false, true, false, true], l.Items.Select(i => i.Checked));
    }

    [Fact]
    public void NothingReadableIsOnDisk()
    {
        using (var s = Open())
        {
            var n = Write(s, "Secret title", "Secret words");
            var before = NoteStore.Snapshot(n); n.Content = "Secret again"; s.Close(n, before);
            s.SetLabel(n, s.AddLabel("Secret label").Id, true);
            // The log file too, while the app is open.
            Assert.Empty(Leaks());
        }
        Assert.Empty(Leaks());

        IEnumerable<string> Leaks()
        {
            foreach (var f in Directory.GetFiles(_folder))
            {
                using var stream = new FileStream(f, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
                var bytes = new byte[stream.Length];
                try { stream.ReadExactly(bytes); } catch (IOException) when (f.EndsWith("-shm", StringComparison.Ordinal)) { continue; }
                foreach (var word in (string[])["Secret", "title", "content"])
                    if (bytes.AsSpan().IndexOf(Encoding.UTF8.GetBytes(word)) >= 0) yield return $"{word} in {Path.GetFileName(f)}";
            }
        }
    }

    [Fact]
    public void AnotherAccountCantOpenThemAndChangesNothing()
    {
        using (var s = Open()) Write(s, "Mine");
        var before = File.ReadAllBytes(File_);
        Assert.Throws<StoreException>(() => Open(account: 2));
        Assert.Equal(before, File.ReadAllBytes(File_));
        using var again = Open();
        Assert.Equal("Mine", Assert.Single(again.Notes).Title);
    }

    [Fact]
    public void AMissingOrWrongKeyNeverStartsAfresh()
    {
        using (var s = Open()) Write(s, "Mine");
        var key = Path.Combine(_folder, "notes.key"); var good = File.ReadAllBytes(key);
        File.Delete(key);
        Assert.Throws<StoreException>(() => Open());
        Assert.False(File.Exists(key));
        File.WriteAllBytes(key, new Account(1).Protect(new byte[32]));
        Assert.Throws<StoreException>(() => Open());
        File.WriteAllBytes(key, [1, 2, 3]);
        Assert.Throws<StoreException>(() => Open());
        File.WriteAllBytes(key, good);
        using var again = Open();
        Assert.Single(again.Notes);
    }

    [Fact]
    public void OnlyOneCopyOfTheAppCanOpenThem()
    {
        using var first = Open();
        Write(first, "A");
        Assert.Equal("Neatly is already open.", Assert.Throws<StoreException>(() => Open()).Message);
        Write(first, "B");
    }

    [Fact]
    public void DamagedOrSwappedNotesAreLeftAloneAndTheRestOpen()
    {
        string a, b, c;
        using (var s = Open()) (a, b, c) = (Write(s, "A").Id, Write(s, "B").Id, Write(s, "C").Id);
        // Put B's data in A's place: valid encryption, wrong note.
        Sql($"UPDATE items SET data=(SELECT data FROM items WHERE id='{b}') WHERE id='{a}'");
        using (var s = Open())
        {
            Assert.Equal(1, s.Unreadable);
            Assert.Equal(["B", "C"], s.Notes.Select(n => n.Title).Order());
        }
        using (var s = Open()) Assert.Equal(1, s.Unreadable);
    }

    [Fact]
    public void AFileThatIsntADatabaseIsntTouched()
    {
        using (Open()) { }
        File.WriteAllBytes(File_, Encoding.UTF8.GetBytes(new string('x', 5000)));
        Assert.Throws<StoreException>(() => Open());
        Assert.Equal(5000, new FileInfo(File_).Length);
    }

    [Fact]
    public void NewerFilesArentOpened()
    {
        using (Open()) { }
        Sql("PRAGMA user_version=2");
        Assert.Contains("newer version", Assert.Throws<StoreException>(() => Open()).Message);
    }

    [Fact]
    public void EmptyNotesArentKept()
    {
        using (var s = Open())
        {
            var blank = s.Create(); s.Save(blank);
            Assert.False(s.Close(blank, NoteStore.Snapshot(blank)));
            Assert.Empty(s.Notes);
            var list = s.Create(checklist: true);
            Assert.False(s.Close(list, NoteStore.Snapshot(list)));
            var cleared = Write(s, "x"); var opened = NoteStore.Snapshot(cleared);
            cleared.Title = "";
            Assert.False(s.Close(cleared, opened));
        }
        using (var s = Open()) Assert.Empty(s.Notes);
    }

    [Fact]
    public void HistoryKeepsWhatEachEditReplaced()
    {
        string id;
        using (var s = Open())
        {
            var n = Write(s, "T", "0"); id = n.Id;
            s.Close(n, NoteStore.Snapshot(n));
            Assert.Empty(s.Versions(n)); // Only looked at.
            for (var i = 1; i <= 30; i++) { var opened = NoteStore.Snapshot(n); n.Content = $"{i}"; s.Save(n); s.Close(n, opened); }
        }
        using (var s = Open())
        {
            var n = s.Notes.Single();
            var versions = s.Versions(n);
            Assert.Equal(Enumerable.Range(5, 25).Reverse().Select(i => $"{i}"), versions.Select(v => v.Content));
            var opened = NoteStore.Snapshot(n);
            n.Restore(versions[^1]);
            s.Close(n, opened);
            Assert.Equal("5", n.Content);
            Assert.Equal("30", s.Versions(n)[0].Content);
            s.DeleteForever([n]);
        }
        Sql($"CREATE TABLE proof AS SELECT count(*) AS n FROM versions WHERE note='{id}'");
        using var db = new SqliteConnection($"Data Source={File_};Pooling=False"); db.Open();
        using var c = db.CreateCommand(); c.CommandText = "SELECT n FROM proof";
        Assert.Equal(0L, c.ExecuteScalar());
    }

    [Fact]
    public void OnlyTextChangesMoveTheEditedTime()
    {
        using var s = Open();
        s.Import(BackupOf("""[{"title":"Old","content":"x","updatedAt":1000,"createdAt":1000}]"""));
        var n = s.Notes.Single(); var changed = n.ChangedAt;
        s.SetPinned(n, true); s.SetColor(n, "mint"); s.SetLabel(n, s.AddLabel("L").Id, true); s.SetArchived(n, true); s.Trash(n);
        Assert.Equal(1000, n.UpdatedAt);
        Assert.True(n.ChangedAt >= changed + 5);
        n.Content = "y";
        Assert.True(n.UpdatedAt > 1000);
    }

    [Fact]
    public void ArchiveTrashAndPutBack()
    {
        using var s = Open();
        var n = Write(s, "N");
        s.SetPinned(n, true); s.SetArchived(n, true);
        Assert.Equal((false, true), (n.IsPinned, n.IsArchived));
        s.PutBack(n, pinned: true, archived: false);
        Assert.Equal((true, false), (n.IsPinned, n.IsArchived));
        s.Trash(n);
        Assert.Equal((false, true), (n.IsPinned, n.IsTrashed));
        Assert.NotNull(n.TrashedAt);
        s.PutBack(n, pinned: true, archived: false);
        Assert.Equal((true, false, null), (n.IsPinned, n.IsTrashed, n.TrashedAt));
    }

    [Fact]
    public void OldTrashIsPurgedAndRememberedAsDeleted()
    {
        var day = (long)TimeSpan.FromDays(1).TotalMilliseconds; var now = NoteStore.Now;
        string old;
        using (var s = Open())
        {
            s.Import(BackupOf($$"""
                [{"title":"Old","trashed":true,"trashedAt":{{now - 31 * day}}},{"title":"Recent","trashed":true,"trashedAt":{{now - 29 * day}}},
                 {"title":"No date","trashed":true,"trashedAt":null},{"title":"Kept","trashedAt":{{now - 90 * day}}}]
                """));
            old = s.Notes.Single(n => n.Title == "Old").Id;
            s.PurgeTrash();
            Assert.Equal(["Kept", "No date", "Recent"], s.Notes.Select(n => n.Title).Order());
        }
        using (var s = Open())
        {
            Assert.Equal(3, s.Notes.Count);
            // A backup may bring a deleted note back on purpose. The change must beat the deletion.
            var before = NoteStore.Now;
            s.Import(BackupOf($$"""[{"syncId":"{{old}}","title":"Old","updatedAt":5}]"""));
            Assert.True(s.Notes.Single(n => n.Id == old).ChangedAt >= before);
        }
        using (var s = Open()) Assert.Contains(s.Notes, n => n.Id == old);
    }

    [Fact]
    public void Labels()
    {
        string id;
        using (var s = Open())
        {
            var work = s.AddLabel(" Work "); id = work.Id;
            Assert.Same(work, s.AddLabel("work"));
            var home = s.AddLabel("Home");
            Assert.False(s.RenameLabel(home, "WORK"));
            Assert.True(s.RenameLabel(work, "work"));
            Assert.True(s.RenameLabel(home, "House"));
            var n = Write(s, "N"); s.SetLabel(n, work.Id, true); s.SetLabel(n, work.Id, true); s.SetLabel(n, home.Id, true);
            Assert.Equal([work.Id, home.Id], n.LabelIds);
            s.DeleteLabel(home);
        }
        using (var s = Open())
        {
            Assert.Equal("work", Assert.Single(s.Labels).Name);
            Assert.Equal([id], s.Notes.Single().LabelIds);
        }
    }

    [Fact]
    public void SearchLooksWhereAndroidDoes()
    {
        using var s = Open();
        var n = Write(s, "Trip", "Book the **window** seat");
        var l = s.Create(checklist: true); l.Items[0].Text = "Passport"; s.Save(l);
        s.SetLabel(l, s.AddLabel("Travel").Id, true);
        string Find(string q) => string.Concat(s.Notes.Where(x => s.Matches(x, q)).Select(x => x == n ? "n" : "l").Order());
        Assert.Equal(("n", "n", "l", "l", "", "ln"), (Find("TRIP"), Find(" window "), Find("passp"), Find("trav"), Find("zebra"), Find(" ")));
    }

    [Fact]
    public void ImportingTwiceAddsNothingAndExportKeepsEverything()
    {
        Backup exported;
        using (var s = Open())
        {
            Assert.Equal(3, s.Import(Sample));
            Assert.Equal(0, s.Import(Sample));
            Assert.Equal(["Travel", "Work"], s.Labels.Select(l => l.Name));
            Assert.Equal("Travel", s.LabelById(s.Notes.Single(n => n.Title == "Packing").LabelIds.Single())!.Name);
            exported = Backup.Load(s.Export().Save("pw"), "pw");
            Assert.Equal(0, s.Import(exported));
            Assert.Equal(3, s.Notes.Count);
        }
        foreach (var (was, now) in Sample.Notes.Zip(exported.Notes))
        {
            var json = (JsonObject)now.Json.DeepClone();
            Assert.NotNull(SyncId.Clean((string?)json["syncId"]));
            json.Remove("syncId");
            Assert.True(JsonNode.DeepEquals(was.Json, json), $"{was.Json}\n{json}");
        }
    }

    [Fact]
    public void ImportUpdatesTheSameNoteAndKeepsBothWhenItsOlder()
    {
        using var s = Open();
        var n = Write(s, "Here", "mine"); var id = n.Id;
        Assert.Equal(1, s.Import(BackupOf($$"""[{"syncId":"{{id}}","title":"There","content":"older","updatedAt":5,"createdAt":5}]""")));
        Assert.Equal("Here", s.Notes.Single(x => x.Id == id).Title);
        Assert.Equal(2, s.Notes.Count);
        Assert.Equal(1, s.Import(BackupOf($$"""[{"syncId":"{{id.ToUpperInvariant()}}","title":"There","content":"newer","updatedAt":{{NoteStore.Now + 5000}},"createdAt":5}]""")));
        Assert.Equal(2, s.Notes.Count);
        var updated = s.Notes.Single(x => x.Id == id);
        Assert.Equal("newer", updated.Content);
        Assert.Equal("mine", Assert.Single(s.Versions(updated)).Content);
    }

    [Theory]
    [InlineData("""[{"syncId":"../../evil","title":"A"},{"syncId":5,"title":"B"},{"title":"C"}]""", 3)]
    [InlineData("""[{"title":7,"content":null,"items":"no"},{"title":"T","content":null,"items":"no","labels":[1],"trashed":"yes"},5,null]""", 1)]
    [InlineData("""[{"title":"D","labels":"1,x,,99"}]""", 1)]
    public void OddBackupsAreMadeSafe(string notes, int count)
    {
        using (var s = Open()) Assert.Equal(count, s.Import(BackupOf(notes, """[{"id":1,"name":"One"},{"id":2},{"name":"x"}]""")));
        using (var s = Open())
        {
            Assert.Equal((count, 0), (s.Notes.Count, s.Unreadable));
            Assert.All(s.Notes, n => { Assert.NotNull(SyncId.Clean(n.Id)); _ = n.Items; _ = n.LabelIds; });
        }
    }

    [Fact]
    public void AFailedSaveIsTriedAgain()
    {
        string id;
        using (var s = Open())
        {
            var n = Write(s, "Before"); id = n.Id; var opened = NoteStore.Snapshot(n);
            s.Raw("CREATE TRIGGER full BEFORE INSERT ON items BEGIN SELECT RAISE(ABORT, 'disk full'); END");
            n.Title = "After";
            Assert.Throws<SqliteException>(() => s.Close(n, opened));
            Assert.True(n.Dirty);
            Assert.Throws<SqliteException>(() => s.Import(Sample));
            Assert.Single(s.Notes); Assert.Empty(s.Labels);
            Assert.Empty(s.Versions(n));
            s.Raw("DROP TRIGGER full");
            Assert.True(s.Close(n, opened));
            Assert.False(n.Dirty);
        }
        using (var s = Open()) Assert.Equal("After", s.Notes.Single().Title);
    }

    [Fact]
    public void DuplicatesAreSeparateNotes()
    {
        using var s = Open();
        s.Import(Sample);
        var n = s.Notes.Single(x => x.Title == "Packing");
        var copy = s.Duplicate(n);
        copy.Items[0].Text = "Changed";
        Assert.Equal(("Packing (copy)", "Clothes", 3), (copy.Title, n.Items[0].Text, copy.Items.Count));
        Assert.NotEqual(n.Id, copy.Id);
    }
}
