using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Neatly.Core.Sync;

namespace Neatly.Core.Tests;

/// <summary>Whole devices: real stores syncing through folders, with something like Syncthing in between.</summary>
public sealed class SyncerTests : IDisposable
{
    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }

    /// <summary>A folder in memory, that can be made to fail.</summary>
    private sealed class Folder : ISyncFolder
    {
        public readonly SortedDictionary<string, (byte[] Data, long Modified)> Files = new(StringComparer.Ordinal);
        public bool Exists { get; set; } = true;
        public int FailAfter = int.MaxValue;
        public static long Clock = 1;
        public IReadOnlyList<string> Folders() => [.. Files.Keys.Select(k => k.Split('/')[0]).Distinct()];
        public IReadOnlyList<FileEntry> Files_(string f) => [.. Files.Where(k => k.Key.StartsWith(f + "/") && k.Key.LastIndexOf('/') == f.Length).Select(k => new FileEntry(k.Key[(f.Length + 1)..], k.Value.Data.Length, k.Value.Modified))];
        IReadOnlyList<FileEntry> ISyncFolder.Files(string f) => Files_(f);
        public byte[]? Read(string p, int max) => Files.TryGetValue(p, out var f) && f.Data.Length <= max ? f.Data : null;
        public void Write(string p, byte[] d) { if (FailAfter-- <= 0) throw new IOException("Disk full"); Files[p] = (d, ++Clock); }
        public void Delete(string p) => Files.Remove(p);

        /// <summary>Copies another device's own files here, as Syncthing would: exactly, deletions included.</summary>
        public void CopyFrom(Folder o, string device, Func<string, bool>? only = null)
        {
            foreach (var k in Files.Keys.Where(k => k.StartsWith(device) && !o.Files.ContainsKey(k) && only?.Invoke(k) != false).ToList()) Files.Remove(k);
            foreach (var (k, v) in o.Files.Where(k => k.Key.StartsWith(device) && only?.Invoke(k.Key) != false)) Files[k] = v;
        }
    }

    private sealed class Pc
    {
        public string Name = "", Path = "";
        public NoteStore Store = null!;
        public Folder Folder = new();
        public Syncer Sync = null!;
        public long Skew;
        public long Now() => NoteStore.Now + Skew;
        public Note Note(string id) => Store.Notes.Single(n => n.Id == id);
        public Note Only => Store.Notes.Single();
        public void Edit(Note n, Action<Note> change) { var was = NoteStore.Snapshot(n); change(n); Store.Close(n, was); }
        public string Look() => string.Join("\n", Store.Notes.Where(n => Store.IsStored(n.Id)).OrderBy(n => n.Id).Select(n => NoteStore.Local(n)).Select(n => string.Join("|", n.Title, n.Text, n.IsChecklist, n.Color, n.Pinned, n.Archived, n.Trashed, string.Join(",", n.Items), string.Join(",", n.Labels.Order()))))
            + "\n" + string.Join(",", Store.Labels.Select(l => l.Id + l.Name));
    }

    private const string Password = "correct horse";
    private readonly string _root = Path.Combine(Path.GetTempPath(), "neatly-sync-" + Guid.NewGuid());
    private readonly List<Pc> _pcs = [];
    public void Dispose() { foreach (var p in _pcs) p.Store.Dispose(); if (Directory.Exists(_root)) Directory.Delete(_root, true); }

    private Pc Make(string name)
    {
        var p = new Pc { Name = name, Path = Path.Combine(_root, name) };
        p.Store = NoteStore.Open(p.Path, new NoProtection());
        _pcs.Add(p);
        return p;
    }

    private static void Reopen(Pc p)
    {
        p.Store.Dispose();
        p.Store = NoteStore.Open(p.Path, new NoProtection());
        p.Sync = Syncer.Resume(p.Store, p.Folder, "1.0", p.Now)!;
    }

    /// <summary>Two or more that are already in step.</summary>
    private Pc[] Pair(int count = 2, Action<Pc>? before = null)
    {
        var all = Enumerable.Range(0, count).Select(i => Make(((string[])["Laptop", "Desktop", "Phone", "Tablet"])[i])).ToArray();
        foreach (var p in all) before?.Invoke(p);
        all[0].Sync = Syncer.Start(all[0].Store, all[0].Folder, Password, all[0].Name, "1.0", all[0].Now);
        all[0].Sync.Sync();
        foreach (var p in all.Skip(1))
        {
            Copy(all[0], p);
            p.Sync = Syncer.Join(p.Store, p.Folder, Password, p.Name, "1.0", p.Now)!;
        }
        Settle(all);
        return all;
    }

    private (Pc, Pc) Two() { var p = Pair(); return (p[0], p[1]); }

    private static void Copy(Pc from, Pc to) => to.Folder.CopyFrom(from.Folder, from.Sync.DeviceId);

    private static void Settle(params Pc[] all)
    {
        for (var i = 0; i < 12; i++)
        {
            var wrote = 0;
            foreach (var p in all)
            {
                foreach (var o in all) if (o != p) Copy(o, p);
                wrote += p.Sync.Sync().Written;
            }
            if (wrote > 0) continue;
            foreach (var p in all) Assert.Equal(all[0].Look(), p.Look());
            return;
        }
        Assert.Fail("Never settles");
    }

    private static Note Write(Pc p, string title, string text = "")
    {
        var n = p.Store.Create(); n.Title = title; n.Content = text; p.Store.Save(n);
        return n;
    }

    private static Note WriteList(Pc p, string title, params string[] items)
    {
        var n = p.Store.Create(checklist: true); n.Title = title; n.Items[0].Text = items[0];
        for (var i = 1; i < items.Length; i++) n.InsertItem(i).Text = items[i];
        p.Store.Save(n);
        return n;
    }

    [Fact]
    public void NotesListsAndLabelsArrive()
    {
        var (a, b) = Two();
        var n = Write(a, "Trip 😀", "Pack\r\n**bold**"); var l = WriteList(a, "Shopping", "Milk", "Eggs");
        a.Store.SetLabel(l, a.Store.AddLabel("Home").Id, true); a.Store.SetPinned(n, true); a.Store.SetColor(l, "mint");
        Settle(a, b);
        Assert.Equal(("Trip 😀", "Pack\r\n**bold**", true), (b.Note(n.Id).Title, b.Note(n.Id).Content, b.Note(n.Id).IsPinned));
        Assert.Equal("Home", b.Store.LabelById(b.Note(l.Id).LabelIds.Single())!.Name);
        Assert.Equal(["Milk", "Eggs"], b.Note(l.Id).Items.Select(i => i.Text));
        // It's all still there after a restart, and syncing again has nothing to do.
        Reopen(b);
        Assert.Equal(a.Look(), b.Look());
        Assert.Equal(0, b.Sync.Sync().Written);
    }

    [Fact]
    public void DifferentChangesToOneListMerge()
    {
        var (a, b) = Two();
        var n = WriteList(a, "Shopping", "Milk", "Eggs", "Bread"); Settle(a, b);
        a.Edit(n, x => { x.Items[0].Checked = true; x.InsertItem(1).Text = "Tea"; });
        b.Edit(b.Only, x => { x.Items[2].Checked = true; x.Title = "Shopping for Friday"; x.RemoveItem(x.Items[1]); });
        b.Store.SetPinned(b.Only, true);
        Settle(a, b);
        Assert.Equal([("Milk", true), ("Tea", false), ("Bread", true)], a.Only.Items.Select(i => (i.Text, i.Checked)));
        Assert.Equal(("Shopping for Friday", true), (a.Only.Title, a.Only.IsPinned));
        Assert.DoesNotContain(a.Store.Versions(a.Only), v => v.IsConflict);
    }

    [Fact]
    public void ClashingTextIsKeptInHistory()
    {
        var (a, b) = Two();
        var n = Write(a, "Plan", "start"); Settle(a, b);
        a.Edit(n, x => x.Content = "from the laptop"); Thread.Sleep(2);
        b.Edit(b.Only, x => x.Content = "from the desktop");
        Copy(a, b); a.Sync.Sync(); Copy(a, b);
        var report = b.Sync.Sync();
        Assert.Equal([(n.Id, "Laptop")], report.Conflicts);
        Settle(a, b);
        Assert.Equal("from the desktop", a.Only.Content);
        var kept = Assert.Single(b.Store.Versions(b.Only), v => v.IsConflict);
        Assert.Equal(("from the laptop", "Laptop"), (kept.Content, kept.From));
        Assert.Equal(["from the laptop", "start"], a.Store.Versions(a.Only).Select(v => v.Content)); // Where it was written, too.
        // A lot of ordinary versions don't push it out.
        for (var i = 0; i < 40; i++) b.Edit(b.Only, x => x.Content += i);
        Assert.Equal(NoteStore.MaxVersions, b.Store.Versions(b.Only).Count);
        Assert.Single(b.Store.Versions(b.Only), v => v.IsConflict);
    }

    [Fact]
    public void UpdatesFromElsewhereKeepOneVersionAtATime()
    {
        var (a, b) = Two();
        var n = Write(a, "Diary", "one"); Settle(a, b);
        foreach (var t in (string[])["one two", "one two three", "one two three four"]) { a.Edit(n, x => x.Content = t); Settle(a, b); }
        Assert.Equal("one", Assert.Single(b.Store.Versions(b.Only)).Content);
    }

    [Fact]
    public void DeletingSticksAndIsClearedOnceEveryoneKnows()
    {
        var all = Pair(3); var (a, b, c) = (all[0], all[1], all[2]);
        var n = Write(a, "Old", "secret"); var l = a.Store.AddLabel("Gone"); a.Store.SetLabel(n, l.Id, true); Settle(all);
        a.Store.DeleteForever([n]); a.Store.DeleteLabel(l);
        Settle(a, b);
        Assert.Empty(b.Store.Notes); Assert.Empty(b.Store.Labels);
        // C hasn't heard, so the others still keep what they need to merge anything it might have done.
        var path = $"/notes/{n.Id}.nsync";
        Assert.Contains(a.Folder.Files.Keys, k => k.EndsWith(path) && k.StartsWith(a.Sync.DeviceId));
        Settle(all);
        foreach (var p in all)
        {
            Assert.DoesNotContain(p.Folder.Files.Keys, k => k.StartsWith(p.Sync.DeviceId) && (k.EndsWith(path) || k.Contains("/labels/")));
            Assert.Equal(2, p.Folder.Files_(p.Sync.DeviceId + "/deleted").Count);
        }
    }

    [Fact]
    public void AnEditBeatsADeletionItDidntKnowAbout()
    {
        var (a, b) = Two();
        var n = Write(a, "Keep?", "x"); Settle(a, b);
        a.Store.DeleteForever([n]);
        b.Edit(b.Only, x => x.Content = "still needed");
        Settle(a, b);
        Assert.Equal("still needed", a.Only.Content);
        // And a trashed note comes out of the trash for the same reason.
        a.Store.Trash(a.Only);
        b.Edit(b.Only, x => x.Content = "again");
        Settle(a, b);
        Assert.False(a.Only.IsTrashed);
        a.Store.Trash(a.Only); Settle(a, b);
        Assert.True(b.Only.IsTrashed);
    }

    [Fact]
    public void MissingAndDamagedFilesNeverDelete()
    {
        var (a, b) = Two();
        var n = Write(a, "One"); Write(a, "Two"); Settle(a, b);
        foreach (var k in b.Folder.Files.Keys.Where(k => k.StartsWith(a.Sync.DeviceId)).ToList()) b.Folder.Files.Remove(k);
        b.Sync.Sync(everything: true);
        Assert.Equal(2, b.Store.Notes.Count);
        a.Edit(a.Note(n.Id), x => x.Title = "One!"); a.Sync.Sync(); Copy(a, b);
        var file = $"{a.Sync.DeviceId}/notes/{n.Id}.nsync"; var whole = b.Folder.Files[file];
        b.Folder.Files[file] = (whole.Data[..^20], 5);
        Assert.Empty(b.Sync.Sync().Unreadable);
        Assert.Equal("One", b.Note(n.Id).Title);
        b.Skew = 25 * 3600_000;
        Assert.Single(b.Sync.Sync().Unreadable);
        b.Folder.Files[file] = whole;
        Assert.Empty(b.Sync.Sync().Unreadable);
        Assert.Equal("One!", b.Note(n.Id).Title);
    }

    [Fact]
    public void ItStopsWhenSomethingIsWrongWithTheFolder()
    {
        var (a, b) = Two();
        Write(a, "Note"); Settle(a, b);
        void Stops(SyncProblem problem) { var before = a.Folder.Files.Count; Assert.Equal(problem, Assert.Throws<SyncStoppedException>(() => a.Sync.Sync()).Problem); Assert.Equal(before, a.Folder.Files.Count); }
        a.Folder.Exists = false; Stops(SyncProblem.FolderMissing); a.Folder.Exists = true;
        var other = new Folder();
        var c = Make("Other"); Syncer.Start(c.Store, other, "another password", "Other", "1.0").Sync();
        var key = other.Files.Single(f => f.Key.EndsWith("key.json"));
        a.Folder.Files[key.Key] = key.Value; Stops(SyncProblem.TwoKeys);
        a.Folder.Files.Remove(key.Key);
        foreach (var k in a.Folder.Files.Keys.Where(k => k.StartsWith(a.Sync.DeviceId)).ToList()) a.Folder.Files.Remove(k);
        Stops(SyncProblem.OwnFilesMissing);
        a.Sync.WriteAllAgain();
        Assert.Equal(1, a.Sync.Sync().Written);
        Assert.Single(a.Folder.Files_(a.Sync.DeviceId + "/notes"));
        Settle(a, b);
    }

    [Fact]
    public void AFailedWriteIsTriedAgain()
    {
        var (a, b) = Two();
        for (var i = 0; i < 5; i++) Write(a, "Note " + i);
        a.Folder.FailAfter = 3; // The device file and two notes.
        Assert.Equal(2, a.Sync.Sync().Written);
        a.Folder.FailAfter = 0;
        Assert.Throws<IOException>(() => a.Sync.Sync());
        a.Folder.FailAfter = int.MaxValue;
        Reopen(a);
        Assert.Equal(3, a.Sync.Sync().Written);
        Settle(a, b);
        Assert.Equal(5, b.Store.Notes.Count);
    }

    [Fact]
    public void ACopyOfTheAppTakesItsOwnId()
    {
        var (a, b) = Two();
        var n = Write(a, "Note", "x"); Settle(a, b);
        a.Store.Dispose();
        var c = new Pc { Name = "Copy", Path = Path.Combine(_root, "Copy") };
        Directory.CreateDirectory(c.Path);
        foreach (var f in Directory.GetFiles(a.Path)) File.Copy(f, Path.Combine(c.Path, Path.GetFileName(f)));
        a.Store = NoteStore.Open(a.Path, new NoProtection()); a.Sync = Syncer.Resume(a.Store, a.Folder, "1.0")!;
        c.Folder.CopyFrom(a.Folder, ""); c.Store = NoteStore.Open(c.Path, new NoProtection()); _pcs.Add(c); c.Sync = Syncer.Resume(c.Store, c.Folder, "1.0")!;
        a.Edit(a.Only, x => x.Title = "From the first"); a.Sync.Sync();
        c.Edit(c.Only, x => x.Content = "from the copy");
        var old = a.Sync.DeviceId;
        c.Folder.CopyFrom(a.Folder, old);
        c.Sync.Sync();
        Assert.NotEqual(old, c.Sync.DeviceId);
        Settle(a, b, c);
        Assert.Equal(("From the first", "from the copy"), (b.Only.Title, b.Only.Content));
    }

    [Fact]
    public void LabelsWithTheSameNameBecomeOne()
    {
        var (a, b) = Two();
        var x = Write(a, "On A"); a.Store.SetLabel(x, a.Store.AddLabel("Work").Id, true);
        var y = Write(b, "On B"); b.Store.SetLabel(y, b.Store.AddLabel("work ").Id, true);
        var keep = new[] { a.Store.Labels.Single().Id, b.Store.Labels.Single().Id }.Min(StringComparer.Ordinal);
        Settle(a, b);
        foreach (var pc in new[] { a, b })
        {
            Assert.Equal(keep, pc.Store.Labels.Single().Id);
            Assert.All(pc.Store.Notes, n => Assert.Equal([keep], n.LabelIds));
        }
        // Deleting a label by hand and making it again doesn't bring it back onto old notes.
        a.Store.DeleteLabel(a.Store.Labels.Single()); a.Store.AddLabel("Work");
        Settle(a, b);
        Assert.Single(b.Store.Labels);
        Assert.All(b.Store.Notes, n => Assert.Empty(n.LabelIds));
    }

    [Fact]
    public void ANoteBeingEditedWaits()
    {
        var (a, b) = Two();
        var n = Write(a, "Title", "text"); Settle(a, b);
        a.Edit(n, x => x.Title = "New title"); a.Sync.Sync(); Copy(a, b);
        var open = b.Only; open.Content = "typing";
        b.Sync.Sync();
        Assert.Equal(("Title", "typing"), (open.Title, open.Content));
        b.Store.Save(open); b.Sync.IsHeld = x => x == open;
        b.Sync.Sync();
        Assert.Equal("Title", open.Title);
        b.Sync.IsHeld = _ => false;
        Assert.Contains(n.Id, b.Sync.Sync().ChangedNotes);
        Assert.Equal(("New title", "typing"), (open.Title, open.Content)); // The same object, so the window stays right.
        Settle(a, b);
    }

    [Fact]
    public void BlankNotesStayHereAndPhotoNotesArentBlank()
    {
        var (a, b) = Two();
        a.Store.Create();
        Assert.Equal(0, a.Sync.Sync().Written);
        // A photo-only note from Android, which Windows can't show yet.
        var photo = SyncId.New(); var id = SyncId.New();
        var doc = LocalChanges.Absorb(null, id, new() { Photos = [photo], ChangedAt = 5 }, a.Sync.DeviceId, _ => true);
        var note = a.Store.ApplySynced(id, LocalChanges.View(doc, _ => true));
        Settle(a, b);
        var there = b.Note(id);
        Assert.False(there.IsBlank);
        Assert.True(b.Store.Close(there, NoteStore.Snapshot(there)));
        b.Edit(there, x => x.Title = "Beach");
        Settle(a, b);
        Assert.Equal(("Beach", photo), (note.Title, note.Photos.Single()));
        Assert.Empty(b.Store.Duplicate(there).Photos);
    }

    [Fact]
    public void TheSameBackupOnTwoDevicesDoesntDouble()
    {
        var text = File.ReadAllText(Path.Combine(FixtureTests.Dir, "backup.json"));
        var all = Pair(2, p => p.Store.Import(Backup.Load(Encoding.UTF8.GetBytes(text))));
        var fresh = Make("Fresh"); fresh.Store.Import(Backup.Load(Encoding.UTF8.GetBytes(text)));
        // Notes without ids in the backup get different ones on each device.
        Assert.Equal(fresh.Store.Notes.Select(n => n.Fingerprint).Order(), all[0].Store.Notes.Select(n => n.Fingerprint).Order());
        Assert.Equal(all[0].Store.Labels.Select(l => l.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count(), all[0].Store.Labels.Count());
    }

    [Fact]
    public void AFailedMergeLeavesMemoryAndDiskAsTheyWere()
    {
        var (a, b) = Two();
        for (var i = 0; i < 4; i++) Write(a, "Note " + i, "x");
        a.Store.AddLabel("L"); Settle(a, b);
        foreach (var n in a.Store.Notes.ToList()) a.Edit(n, x => x.Title += "!");
        a.Store.DeleteForever([a.Store.Notes.First()]); a.Store.AddLabel("M"); Write(a, "New");
        a.Sync.Sync(); Copy(a, b);
        var before = b.Look();
        var scan = b.Sync.Read();
        // The disk fails partway through.
        b.Store.Raw("CREATE TRIGGER fail BEFORE INSERT ON items WHEN NEW.kind='sync-state' BEGIN SELECT RAISE(ABORT, 'disk full'); END");
        Assert.Throws<Microsoft.Data.Sqlite.SqliteException>(() => b.Sync.Merge(scan));
        Assert.Equal(before, b.Look());
        b.Store.Raw("DROP TRIGGER fail");
        Settle(a, b);
        Assert.NotEqual(before, b.Look());
    }

    [Fact]
    public void TrashWaitsForTheLongestTimeAndEveryDevice()
    {
        var (a, b) = Two();
        var n = Write(a, "Old"); a.Store.Trash(n); Settle(a, b);
        a.Edit(n, x => x.TrashedAt = NoteStore.Now - 40L * 24 * 3600_000); n.Dirty = true; a.Store.Save(n);
        void Days(long days) { var path = b.Sync.DeviceId + "/device"; a.Folder.Files[path + ".nsync"] = (KeyOf(a).Seal(path, Encoding.UTF8.GetBytes($$"""{"format":1,"name":"B","trashDays":{{days}},"writes":1}""")), 9); }
        Days(60); a.Sync.Sync(); Assert.Single(a.Store.Notes);
        a.Folder.Files.Remove(b.Sync.DeviceId + "/device.nsync"); a.Sync.Sync(); Assert.Single(a.Store.Notes);
        Days(7); Assert.Contains(n.Id, a.Sync.Sync().ChangedNotes); Assert.Empty(a.Store.Notes);
    }
    private static SyncKey KeyOf(Pc p) => SyncKey.Unlock(Syncer.KeysIn(p.Folder).Values.First(), Password);

    [Fact]
    public void PasswordsAndKeys()
    {
        var a = Make("A"); var f = a.Folder;
        Assert.Null(Syncer.Join(a.Store, f, Password, "A", "1.0"));
        Assert.Throws<ArgumentException>(() => Syncer.Start(a.Store, f, "too short", "A", "1.0"));
        a.Sync = Syncer.Start(a.Store, f, "pa\u030Assword 12", "A", "1.0"); a.Sync.Sync();
        var b = Make("B"); b.Folder.CopyFrom(f, "");
        Assert.Throws<InvalidOperationException>(() => Syncer.Start(b.Store, b.Folder, Password, "B", "1.0"));
        Assert.Throws<SyncKey.WrongPasswordException>(() => Syncer.Join(b.Store, b.Folder, Password, "B", "1.0"));
        b.Sync = Syncer.Join(b.Store, b.Folder, "p\u00E5ssword 12", "B", "1.0")!; // The same word, typed on another keyboard.
        Write(b, "Hi"); Settle(a, b);
        a.Sync.ChangePassword("a new password"); a.Sync.Sync();
        Assert.Equal(a.Sync.KeyId, SyncKey.Unlock(Syncer.KeysIn(f)[a.Sync.DeviceId], "a new password").Id);
        Settle(a, b);

        // Started twice: one takes the other's key, and nothing is lost.
        var c = Make("C"); Write(c, "Mine"); c.Sync = Syncer.Start(c.Store, c.Folder, "third password", "C", "1.0"); c.Sync.Sync();
        Copy(a, c);
        Assert.Throws<SyncStoppedException>(() => c.Sync.Sync());
        c.Sync.UseKeyOf(a.Sync.DeviceId, "a new password"); c.Sync.Sync();
        Settle(a, b, c);
        Assert.Equal(2, a.Store.Notes.Count);
    }

    [Fact]
    public void FilesCantBeReadMovedOrChanged()
    {
        var key = SyncKey.New(); var plain = "hello there"u8.ToArray();
        var data = key.Seal("a/notes/b", plain);
        Assert.Equal(plain, key.Open("a/notes/b", data));
        Assert.Equal(key.Id.Replace("-", ""), Convert.ToHexStringLower(data.AsSpan(9, 16)));
        Assert.DoesNotContain("hello", Encoding.UTF8.GetString(data));
        Assert.Throws<InvalidDataException>(() => key.Open("a/notes/c", data));
        Assert.Throws<InvalidDataException>(() => SyncKey.New().Open("a/notes/b", data));
        foreach (var i in new[] { 0, 10, 30, 45, data.Length - 1 }) { var bad = data.ToArray(); bad[i] ^= 1; Assert.Throws<InvalidDataException>(() => key.Open("a/notes/b", bad)); }
        var newer = data.ToArray(); newer[8] = 2;
        Assert.Throws<NewerFormatException>(() => key.Open("a/notes/b", newer));
        for (var n = 0; n < data.Length; n += 7) Assert.Throws<InvalidDataException>(() => key.Open("a/notes/b", data[..n]));
        var slow = JsonNode.Parse(key.Lock(Password))!; slow["rounds"] = 50_000_000;
        Assert.Throws<InvalidDataException>(() => SyncKey.Unlock(slow.ToJsonString(), Password));
        foreach (var junk in (string[])["", "{}", "[]", "{\"app\":\"neatly-sync\"}", "\0\0"]) Assert.Throws<InvalidDataException>(() => SyncKey.IdIn(junk));
    }

    [Fact]
    public void OnARealFolder()
    {
        var dir = Directory.CreateDirectory(Path.Combine(_root, "shared")).FullName;
        Directory.CreateDirectory(Path.Combine(dir, ".stfolder"));
        var (a, b) = (Make("A"), Make("B"));
        a.Sync = Syncer.Start(a.Store, new DiskFolder(dir), Password, "A", "1.0"); var n = Write(a, "Hello"); a.Sync.Sync();
        File.Copy(Path.Combine(dir, a.Sync.DeviceId, "notes", n.Id + ".nsync"), Path.Combine(dir, a.Sync.DeviceId, "notes", n.Id + ".sync-conflict-20261224-101010-ABCDEFG.nsync"));
        b.Sync = Syncer.Join(b.Store, new DiskFolder(dir), Password, "B", "1.0")!; b.Sync.Sync();
        Assert.Equal("Hello", b.Only.Title);
        b.Store.DeleteForever([b.Only]); b.Sync.Sync(); a.Sync.Sync(); b.Sync.Sync(); a.Sync.Sync();
        Assert.Empty(a.Store.Notes);
        Assert.Empty(Directory.GetFiles(Path.Combine(dir, b.Sync.DeviceId, "notes")));
        Assert.Empty(Directory.GetFiles(dir, "*.tmp", SearchOption.AllDirectories));
        Assert.Throws<SyncStoppedException>(() => Syncer.Resume(a.Store, new DiskFolder(dir + "x"), "1.0")!.Sync());
    }

    /// <summary>NEATLY_SEEDS="<first>,<count>" tries more.</summary>
    public static IEnumerable<object[]> Seeds() { var s = (Environment.GetEnvironmentVariable("NEATLY_SEEDS") ?? "1,6").Split(','); return Enumerable.Range(int.Parse(s[0]), int.Parse(s[1])).Select(i => new object[] { i }); }

    /// <summary>Set NEATLY_TIMES=1 to see how long syncing 5,000 notes takes.</summary>
    [Fact]
    public void Times()
    {
        if (Environment.GetEnvironmentVariable("NEATLY_TIMES") != "1") return;
        var (a, b) = Two();
        a.Store.Together(() => { for (var i = 0; i < 5000; i++) if (i % 3 == 0) WriteList(a, "List " + i, [.. Enumerable.Range(0, 20).Select(x => $"Item {x} of {i}")]); else Write(a, "Note " + i, string.Concat(Enumerable.Repeat("Some words. ", 60))); });
        var said = new List<string>(); var clock = System.Diagnostics.Stopwatch.StartNew();
        void Step(string name, Pc p) { clock.Restart(); var scan = p.Sync.Read(); var t1 = clock.ElapsedMilliseconds; clock.Restart(); var c = p.Sync.Merge(scan); var t2 = clock.ElapsedMilliseconds; clock.Restart(); p.Sync.Write(c); var t3 = clock.ElapsedMilliseconds; clock.Restart(); p.Sync.Finish(c); said.Add($"{name}: read {t1}, merge {t2}, write {t3}, finish {clock.ElapsedMilliseconds} ms"); }
        Step("first, sending", a); Copy(a, b); Step("first, receiving", b); Copy(b, a); Step("back", a); Step("nothing new", a);
        a.Edit(a.Store.Notes.First(), n => n.Title += "!"); Step("one note", a); Copy(a, b); Step("one note, receiving", b);
        Reopen(a); clock.Restart(); Reopen(a); said.Add($"reopen {clock.ElapsedMilliseconds} ms");
        Assert.Fail(string.Join("\n", said));
    }

    [Theory]
    [MemberData(nameof(Seeds))]
    public void RandomDevicesAgree(int seed)
    {
        var r = new Random(seed); var texts = 0;
        var all = Pair(r.Next(2, 5));
        foreach (var p in all) p.Skew = r.Next(4) == 0 ? r.Next(-5000, 5000) : 0;
        string Text() => $"t{texts++}.";
        for (var step = 0; step < 150; step++)
        {
            var p = all[r.Next(all.Length)];
            var notes = p.Store.Notes.Where(n => p.Store.IsStored(n.Id)).ToList();
            var n = notes.Count > 0 ? notes[r.Next(notes.Count)] : null;
            switch (r.Next(20))
            {
                case 0 or 1: if (r.Next(2) == 0) Write(p, Text(), Text()); else WriteList(p, Text(), Text(), Text(), Text()); break;
                case 2 when n != null: p.Edit(n, x => x.Title = Text()); break;
                case 3 when n is { IsChecklist: false }: p.Edit(n, x => x.Content = Text()); break;
                case 4 or 5 when n is { IsChecklist: true, Items.Count: > 0 }: p.Edit(n, x => { var i = x.Items[r.Next(x.Items.Count)]; if (r.Next(2) == 0) i.Checked = !i.Checked; else i.Text = Text(); }); break;
                case 6 when n is { IsChecklist: true }: p.Edit(n, x => { if (x.Items.Count > 1 && r.Next(2) == 0) x.RemoveItem(x.Items[r.Next(x.Items.Count)]); else x.InsertItem(r.Next(x.Items.Count + 1)).Text = Text(); }); break;
                case 7 when n != null: p.Store.SetPinned(n, !n.IsPinned); break;
                case 8 when n != null: p.Store.SetLabel(n, p.Store.AddLabel("L" + r.Next(3)).Id, true); break;
                case 9 when p.Store.Labels.Any() && r.Next(3) == 0: p.Store.DeleteLabel(p.Store.Labels.First()); break;
                case 10 when n != null: if (n.IsTrashed) p.Store.Untrash(n); else p.Store.Trash(n); break;
                case 11 when n != null && r.Next(2) == 0: p.Store.DeleteForever([n]); break;
                case 12 when r.Next(4) == 0: Reopen(p); break;
                case 13 or 14 or 15 or 16: foreach (var o in all) if (o != p && r.Next(2) == 0) p.Folder.CopyFrom(o.Folder, o.Sync.DeviceId, _ => r.Next(5) > 0); break;
                case 17 when r.Next(3) == 0: p.Folder.FailAfter = r.Next(6); try { p.Sync.Sync(); } catch (IOException) { } p.Folder.FailAfter = int.MaxValue; break;
                default: p.Sync.Sync(); break;
            }
        }
        Settle(all);
        foreach (var p in all) { var was = p.Look(); Reopen(p); Assert.Equal(was, p.Look()); }
        Settle(all);
    }
}
