using System.Text;

namespace Neatly.Core.Tests;

public sealed class LockedNoteTests : IDisposable
{
    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }

    private readonly string _folder = Path.Combine(Path.GetTempPath(), "neatly-locked-" + Guid.NewGuid());
    public void Dispose() { if (Directory.Exists(_folder)) Directory.Delete(_folder, true); }
    private NoteStore Open() => NoteStore.Open(_folder, new NoProtection());

    private static readonly byte[] Hello = Encoding.UTF8.GetBytes("what Windows Hello signs"), Other = Encoding.UTF8.GetBytes("someone else");
    private static readonly byte[] Image = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, .. "IHDR"u8, 0, 0, 0, 9, 0, 0, 0, 7, 8, 6, 0, 0, 0];

    private static Note Write(NoteStore s, string title, string content = "")
    {
        var n = s.Create(); n.Title = title; n.Content = content; s.Save(n);
        return n;
    }

    [Fact]
    public void ALockedNoteIsOnlyThereWhileItsOpen()
    {
        string id;
        using (var s = Open())
        {
            var n = Write(s, "Diary", "Dear [[Friend]]"); var friend = Write(s, "Friend");
            id = n.Id;
            s.SetPinned(n, true); s.SetLabel(n, s.AddLabel("Home").Id, true); s.SetColor(n, "mint");
            var was = NoteStore.Snapshot(n); n.Content += "!"; s.Close(n, was);
            Assert.Single(s.Versions(n));
            s.MakeVault(Hello);
            Assert.True(s.Lock(n, syncing: false));
            Assert.Equal([friend], s.Notes);
            Assert.Equal([n], s.LockedNotes);
            Assert.True(s.Has(n) && s.IsLocked(n) && !n.IsPinned);
            Assert.Empty(s.Versions(n));
            Assert.Empty(s.Find("Diary", new())); Assert.Empty(s.LinkedFrom(friend)); Assert.Null(s.NoteTitled("Diary"));
            Assert.Single(s.Export().Notes);
            // Changes are saved like any other note's, but no earlier version is kept.
            was = NoteStore.Snapshot(n); n.Title = "Secret diary"; Assert.True(s.Close(n, was));
            Assert.Empty(s.Versions(n));
            n.Content = "Not saved yet";
            s.ShutVault();
            Assert.Empty(s.LockedNotes);
            Assert.Equal((1, "", "", "default", 0), (s.LockedCount, n.Title, n.Content, n.Color, n.LabelIds.Count));
            Assert.False(s.Has(n));
            Assert.True(s.Close(n, was)); // Leaving it late changes nothing.
        }
        using (var s = Open())
        {
            Assert.Empty(s.LockedNotes);
            Assert.False(s.OpenVault(Other));
            Assert.True(s.OpenVault(Hello));
            var n = s.LockedNotes.Single();
            Assert.Equal((id, "Secret diary", "Not saved yet", "mint"), (n.Id, n.Title, n.Content, n.Color));
            Assert.True(s.Unlock(n));
            Assert.Contains(n, s.Notes);
            Assert.Equal("Home", s.LabelById(n.LabelIds.Single())!.Name);
        }
        using (var s = Open()) Assert.Equal((0, "Secret diary"), (s.LockedCount, s.NoteById(id)!.Title));
    }

    [Fact]
    public void NothingReadableIsLeftWithTheNotesOwnKey()
    {
        using var s = Open();
        var n = Write(s, "Diary", "Dear diary");
        n.SetPhotos([s.Photos.Add(Image, sketch: true)]); s.Save(n);
        var plain = Path.Combine(_folder, "photos", n.Photos[0] + ".photo");
        Assert.True(File.Exists(plain));
        s.MakeVault(Hello);
        s.Lock(n, false);
        Assert.False(File.Exists(plain));
        Assert.StartsWith("sk-", n.Photos[0]);
        Assert.Equal(Image, s.Photos.Read(n.Photos[0]));
        Assert.Empty(s.Photos.Names()); // So they don't sync.
        var added = s.AddPhoto(n, Image); s.AddPhotos(n, [added]);
        var names = n.Photos.ToList();
        s.ShutVault();
        Assert.All(names, p => Assert.Null(s.Photos.Read(p)));
        Assert.Throws<StoreException>(() => s.AddPhoto(n, Image));
        // All the notes' own key gives away is that there's a locked note.
        Assert.Equal(["changedAt", "reminderAt", "repeat", "sealed", "syncId"], n.Json.Select(p => p.Key).Order());
        s.OpenVault(Hello);
        Assert.True(s.Unlock(n));
        Assert.All(n.Photos, p => Assert.Equal(Image, File.Exists(Path.Combine(_folder, "photos", p + ".photo")) ? s.Photos.Read(p) : null));
        Assert.Empty(Directory.GetFiles(Path.Combine(_folder, "locked")));
    }

    [Fact]
    public void ItWaitsForPhotosThatAreOnTheirWay()
    {
        using var s = Open();
        var n = Write(s, "Trip"); n.SetPhotos([SyncId.New()]); s.Save(n);
        s.MakeVault(Hello);
        Assert.False(s.Lock(n, syncing: true));
        Assert.Contains(n, s.Notes);
        Assert.True(s.Lock(n, syncing: false)); // Without sync it's never coming.
    }

    [Fact]
    public void TheRecoveryCodeOpensThemWhenHelloCant()
    {
        string code;
        using (var s = Open()) { var n = Write(s, "Diary"); code = s.MakeVault(Hello); s.Lock(n, false); }
        using (var s = Open())
        {
            Assert.Matches("^([0-9A-HJKMNP-TV-Z]{5}-){4}[0-9A-HJKMNP-TV-Z]{5}$", code);
            Assert.False(s.RecoverVault("", Other)); Assert.False(s.RecoverVault((code[0] == 'A' ? "B" : "A") + code[1..], Other));
            Assert.True(s.RecoverVault(" " + code.ToLowerInvariant().Replace('-', ' ').Replace('0', 'o').Replace('1', 'l'), Other));
            Assert.Equal("Diary", s.LockedNotes.Single().Title);
            var next = s.ChangeCode();
            s.ShutVault();
            Assert.False(s.OpenVault(Hello));
            Assert.True(s.OpenVault(Other));
            s.ShutVault();
            Assert.False(s.RecoverVault(code, Hello));
            Assert.True(s.RecoverVault(next, Hello));
        }
    }

    [Fact]
    public void WithNeitherTheyCanOnlyBeDeleted()
    {
        using var s = Open();
        var n = Write(s, "Diary"); var kept = Write(s, "Kept");
        s.MakeVault(Hello); s.Lock(n, false); s.ShutVault();
        s.DropVault();
        Assert.Equal((0, false), (s.LockedCount, s.HasVault));
        Assert.Equal([kept], s.Notes);
        s.MakeVault(Other);
    }

    [Fact]
    public void NotesCanStartLockedAndEmptyOnesGo()
    {
        using var s = Open();
        s.MakeVault(Hello);
        var n = s.CreateLocked(); var was = NoteStore.Snapshot(n);
        Assert.Empty(s.Notes);
        Assert.False(s.Close(n, was));
        Assert.Equal(0, s.LockedCount);
        var list = s.CreateLocked(checklist: true); list.Items[0].Text = "Ring"; s.Save(list);
        _ = s.CreateLocked(); // Never written in.
        s.ShutVault(); s.OpenVault(Hello);
        Assert.Equal("Ring", s.LockedNotes.Single().Items.Single().Text);
        s.DeleteForever([list]);
        s.ShutVault(); s.OpenVault(Hello);
        Assert.Empty(s.LockedNotes);
    }

    [Fact]
    public void ALockedNoteStillRemindsYouWithoutSayingWhatItSays()
    {
        using var s = Open();
        var n = Write(s, "Diary"); var at = NoteStore.Now + 60_000;
        s.SetReminder(n, at, Repeats.Daily);
        s.ExpectReminders();
        s.MakeVault(Hello); s.Lock(n, false); s.ShutVault();
        Assert.Empty(s.WithReminders);
        Assert.Equal(at, s.NextReminder);
        var due = s.DueReminders(at + 1).Single();
        Assert.Equal((n.Id, ""), (due.Note.Id, due.Note.Title));
        s.WentOff(due.Note, at + 1);
        var next = due.Note.ReminderAt;
        Assert.True(next > at);
        s.OpenVault(Hello);
        Assert.Equal(("Diary", next), (n.Title, n.ReminderAt));
    }

    [Fact]
    public void AnOlderCopyInABackupDoesntTouchIt()
    {
        using var s = Open();
        var n = Write(s, "Diary"); var backup = s.Export();
        s.MakeVault(Hello); s.Lock(n, false); s.ShutVault();
        Assert.Equal(1, s.Import(backup));
        Assert.NotEqual(n.Id, s.Notes.Single().Id);
        Assert.Equal(1, s.LockedCount);
    }
}
