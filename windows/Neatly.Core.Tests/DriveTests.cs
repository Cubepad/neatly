using System.Net;
using System.Net.Sockets;
using System.Text;
using Neatly.Core.Sync;

namespace Neatly.Core.Tests;

/// <summary>Syncing through Google Drive, with a pretend one.</summary>
public sealed class DriveTests : IDisposable
{
    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }

    private readonly FakeDrive _drive = new();
    private readonly HttpClient _http;
    private readonly string _root = Path.Combine(Path.GetTempPath(), "neatly-drive-" + Guid.NewGuid());
    private readonly List<NoteStore> _stores = [];
    public DriveTests() => _http = new(_drive);
    public void Dispose() { foreach (var s in _stores) s.Dispose(); if (Directory.Exists(_root)) Directory.Delete(_root, true); }

    private DriveFolder Folder() => new(_http, new GoogleAccount(_http, new("client", "secret"), "refresh", "https://t.test/token").Token) { FirstWait = TimeSpan.FromMilliseconds(1) };
    private static byte[] B(string s) => Encoding.UTF8.GetBytes(s);
    private static string? S(byte[]? b) => b == null ? null : Encoding.UTF8.GetString(b);
    private static string All(DriveFolder f, params string[] folders) => string.Join(" ", folders.SelectMany(d => f.Files(d).Select(e => $"{d}/{e.Name}:{e.Size}")).Order());

    [Fact]
    public void ItsAFolderLikeAnyOther()
    {
        var (a, b) = (Folder(), Folder());
        Assert.Empty(a.Folders()); Assert.Empty(a.Files("x/notes")); Assert.Null(a.Read("x/key.json", 100));
        a.Write("x/key.json", B("key")); a.Write("x/notes/1.nsync", B("one")); a.Write("x/notes/2.nsync", B("two")); a.Write("y/notes/3.nsync", B("three"));
        Assert.Equal(["x", "y"], b.Folders().Order());
        Assert.Equal("x/key.json:3 x/notes/1.nsync:3 x/notes/2.nsync:3", All(b, "x", "x/notes"));
        Assert.Equal("one", S(b.Read("x/notes/1.nsync", 100))); Assert.Null(b.Read("x/notes/1.nsync", 2));

        // A change is seen by the other, and the file stays one file.
        var before = b.Files("x/notes").Single(f => f.Name == "1.nsync");
        a.Write("x/notes/1.nsync", B("new")); Assert.Equal("new", S(a.Read("x/notes/1.nsync", 100)));
        b.Folders();
        Assert.NotEqual(before, b.Files("x/notes").Single(f => f.Name == "1.nsync"));
        Assert.Equal("new", S(b.Read("x/notes/1.nsync", 100))); Assert.Equal(4, _drive.Files.Count);

        a.Delete("x/notes/2.nsync"); a.Delete("x/notes/2.nsync"); Assert.Single(a.Files("x/notes"));
        b.Folders(); Assert.Single(b.Files("x/notes"));
        b.Delete("x"); Assert.Equal(["y"], b.Folders()); Assert.Equal(["y"], a.Folders()); Assert.Single(_drive.Files);
        a.Write("y/notes/3.nsync", B("back")); // It's still there, but one that isn't has to be made again.
        b.Folders(); b.Delete("y"); a.Write("y/notes/3.nsync", B("again")); Assert.Equal("again", S(Folder() is var f && f.Folders().Count == 1 ? f.Read("y/notes/3.nsync", 100) : null));
        Assert.Equal("sam@example.com", a.Account());
    }

    [Fact]
    public void WhenNothingsNewItAsksOnce()
    {
        var a = Folder(); a.Folders();
        for (var i = 0; i < 25; i++) a.Write($"x/notes/{i}.nsync", B("n" + i));
        a.Write("x/key.json", B("k")); a.Read("x/key.json", 100);
        a.Folders(); _drive.Requests.Clear();
        a.Folders(); a.Read("x/key.json", 100);
        Assert.Equal(["GET /drive/v3/changes"], _drive.Requests);
    }

    [Fact]
    public void ManyFilesComeInPages()
    {
        for (var i = 0; i < 25; i++) _drive.Put($"x/notes/{i}.nsync", B("n"));
        _drive.PageSize = 10;
        var a = Folder(); a.Folders(); Assert.Equal(25, a.Files("x/notes").Count);
        for (var i = 25; i < 60; i++) _drive.Put($"x/notes/{i}.nsync", B("n"));
        a.Folders(); Assert.Equal(60, a.Files("x/notes").Count);
        a.Expect([.. Enumerable.Range(0, 60).Select(i => $"x/notes/{i}.nsync"), "x/notes/none.nsync"]);
        _drive.Requests.Clear();
        for (var i = 0; i < 60; i++) Assert.Equal("n", S(a.Read($"x/notes/{i}.nsync", 9)));
        Assert.Empty(_drive.Requests);
        // Drive forgets where this device was up to.
        _drive.Instead = r => r.RequestUri!.AbsolutePath == "/drive/v3/changes" ? FakeDrive.Refuse(400, "invalid") : null;
        _drive.Put("x/notes/new.nsync", B("n")); a.Folders(); Assert.Equal(61, a.Files("x/notes").Count);
    }

    [Fact]
    public void BigFilesAndTwoWithOneName()
    {
        var a = Folder(); a.Folders();
        var big = new byte[6 * 1024 * 1024]; Random.Shared.NextBytes(big);
        a.Write("x/photos/p.nsync", big); Assert.Equal(big, Folder() is var f && f.Folders().Count == 1 ? f.Read("x/photos/p.nsync", big.Length) : null);
        big[0]++; a.Write("x/photos/p.nsync", big); Assert.Equal(big, a.Read("x/photos/p.nsync", big.Length)); Assert.Single(_drive.Files);
        _drive.Put("x/notes/1.nsync", B("old")); _drive.Put("x/notes/1.nsync", B("newer"));
        a.Folders(); Assert.Equal("newer", S(a.Read("x/notes/1.nsync", 99)));
        a.Delete("x/notes/1.nsync"); Assert.Single(_drive.Files);
    }

    [Fact]
    public void ItTriesAgain()
    {
        var a = Folder(); a.Folders(); a.Write("x/notes/0.nsync", B("0"));
        var left = 0; Func<HttpResponseMessage> bad = null!;
        _drive.Instead = _ => left-- > 0 ? bad() : null;
        foreach (var (status, reason) in ((int, string)[])[(500, "backendError"), (503, ""), (429, "rateLimitExceeded"), (403, "userRateLimitExceeded"), (403, "rateLimitExceeded")])
        {
            (left, bad) = (3, () => FakeDrive.Refuse(status, reason)); a.Write("x/notes/0.nsync", B(reason)); Assert.Equal(reason, S(_drive.Files.Values.Single().Data));
        }
        (left, bad) = (2, () => throw new HttpRequestException("dropped")); a.Write("x/notes/1.nsync", B("1")); Assert.Equal(2, _drive.Files.Count);
        // The answer gets lost, but the file was made: still one file.
        _drive.Instead = null; var lose = true;
        _drive.Lose = r => r.Method == HttpMethod.Post && r.RequestUri!.AbsolutePath.StartsWith("/upload") && lose && !(lose = false);
        a.Write("x/notes/2.nsync", B("2")); Assert.Equal(3, _drive.Files.Count);
        a.Folders(); Assert.Equal(3, a.Files("x/notes").Count);
        // A new access token.
        _drive.Access = "access-2"; Assert.Equal("1", S(a.Read("x/notes/1.nsync", 9)));
    }

    [Fact]
    public void ItSaysWhatsWrong()
    {
        var a = Folder(); a.Folders(); a.Write("x/notes/0.nsync", B("0"));
        SyncProblem Stops(Action work) => Assert.Throws<SyncStoppedException>(work).Problem;
        _drive.Instead = _ => FakeDrive.Refuse(403, "storageQuotaExceeded"); Assert.Equal(SyncProblem.StorageFull, Stops(() => a.Write("x/notes/1.nsync", B("1"))));
        _drive.Instead = _ => FakeDrive.Refuse(403, "insufficientPermissions"); Assert.Equal(SyncProblem.SignedOut, Stops(() => a.Read("x/notes/0.nsync", 9)));
        _drive.Instead = r => r.RequestUri!.AbsolutePath == "/token" ? null : FakeDrive.Refuse(401, "authError"); Assert.Equal(SyncProblem.SignedOut, Stops(() => a.Read("x/notes/0.nsync", 9)));
        _drive.Instead = null; _drive.SignedOut = true; _drive.Access = "other"; Assert.Equal(SyncProblem.SignedOut, Stops(() => a.Folders()));
        _drive.SignedOut = false; a.Folders();
        _drive.Instead = _ => FakeDrive.Refuse(403, "somethingElse"); Assert.Throws<IOException>(() => a.Write("x/notes/1.nsync", B("1")));
        _drive.Instead = null; _drive.Offline = true; Assert.Throws<UnreachableException>(() => a.Read("x/notes/0.nsync", 9));
        _drive.Offline = false; Assert.Throws<UnreachableException>(() => a.Read("x/notes/0.nsync", 9)); // Until the next sync, so 500 notes don't each wait.
        a.Folders(); Assert.Equal("0", S(a.Read("x/notes/0.nsync", 9)));
        using var stop = new CancellationTokenSource(); a.Stop = stop.Token; stop.Cancel(); Assert.ThrowsAny<OperationCanceledException>(() => a.Folders());
    }

    // ---- Whole devices ---------------------------------------------------------------------------

    private NoteStore Store(string name) { var s = NoteStore.Open(Path.Combine(_root, name), new NoProtection()); _stores.Add(s); return s; }
    private static string Look(NoteStore s) => string.Join("\n", s.Notes.Where(n => s.IsStored(n.Id)).OrderBy(n => n.Id).Select(NoteStore.Local).Select(n => string.Join("|", n.Title, n.Text, n.Pinned, n.Trashed, string.Join(",", n.Labels.Order()), string.Join(",", n.Photos))));
    private static void Edit(NoteStore s, Note n, Action<Note> change) { var was = NoteStore.Snapshot(n); change(n); s.Close(n, was); }
    private static byte[] Jpeg() { var b = new byte[400]; Random.Shared.NextBytes(b); byte[] head = [0xFF, 0xD8, 0xFF, 0xE0, 0, 4, 1, 2, 0xFF, 0xC0, 0, 11, 8, 0, 9, 0, 9, 1, 1, 0x11, 0, 0xFF, 0xDA]; head.CopyTo(b, 0); return b; }

    [Fact]
    public void DevicesSyncThroughIt()
    {
        var (s1, s2) = (Store("a"), Store("b"));
        for (var i = 0; i < 240; i++) { var n = s1.Create(); n.Title = "Note " + i; n.Content = "Text"; s1.Save(n); if (i % 40 == 0) s1.AddPhotos(n, [s1.Photos.Add(Jpeg())]); }
        var a = Syncer.Start(s1, Folder(), "correct horse", "PC", "1"); Assert.Equal(240, a.Sync().Written);
        Assert.Equal(248, _drive.Files.Count); // Its key and details too.
        Assert.All(_drive.Files.Values, f => Assert.False(S(f.Data)!.Contains("Note 1")));
        Assert.Throws<SyncKey.WrongPasswordException>(() => Syncer.Join(s2, Folder(), "wrong password", "Phone", "1"));
        var b = Syncer.Join(s2, Folder(), "correct horse", "Phone", "1")!; b.Sync(); a.Sync();
        Assert.Equal(Look(s1), Look(s2)); Assert.All(s1.Notes.SelectMany(n => n.Photos), p => Assert.Equal(s1.Photos.Read(p), s2.Photos.Read(p)));

        // Nothing new: one question each.
        a.Sync(); b.Sync(); _drive.Requests.Clear(); a.Sync(); Assert.Single(_drive.Requests);

        // Signed in again on a device where the folder was emptied elsewhere.
        foreach (var id in _drive.Files.Where(f => f.Value.Name.StartsWith(a.DeviceId)).Select(f => f.Key).ToList()) Folder().Let(f => { f.Folders(); f.Delete(_drive.Files[id].Name); });
        Assert.Equal(SyncProblem.OwnFilesMissing, Assert.Throws<SyncStoppedException>(() => a.Sync()).Problem); Assert.Equal(240, s1.Notes.Count);
        a.WriteAllAgain(); a.Sync(); b.Sync(); Assert.Equal(Look(s1), Look(s2));
        b.RemoveDevice(a.DeviceId); Assert.DoesNotContain(_drive.Files.Values, f => f.Name.StartsWith(a.DeviceId));
    }

    /// <summary>NEATLY_SEEDS="<first>,<count>" tries more.</summary>
    [Fact]
    public void ItSurvivesABadConnection()
    {
        var seeds = Environment.GetEnvironmentVariable("NEATLY_SEEDS")?.Split(',').Select(int.Parse).ToArray() ?? [1, 12];
        foreach (var seed in Enumerable.Range(seeds[0], seeds[1])) try { BadConnection(seed); } catch (Exception e) { throw new Exception("Seed " + seed, e); }
    }

    private void BadConnection(int seed)
    {
        var (random, trouble) = (new Random(seed), 0.0);
        bool Now(double chance) { lock (random) return random.NextDouble() < chance; }
        foreach (var id in _drive.Files.Keys.ToList()) _drive.Files.Remove(id);
        _drive.Instead = _ => Now(trouble) ? Now(0.5) ? throw new HttpRequestException("dropped") : FakeDrive.Refuse(Now(0.5) ? 503 : 429, "") : null;
        _drive.Lose = _ => Now(trouble / 2);
        var stores = Enumerable.Range(0, 3).Select(i => Store($"{seed}-{i}")).ToArray();
        var syncs = new List<Syncer> { Syncer.Start(stores[0], Folder(), "correct horse", "0", "1") }; syncs[0].Sync();
        for (var i = 1; i < 3; i++) { syncs.Add(Syncer.Join(stores[i], Folder(), "correct horse", i.ToString(), "1")!); syncs[i].Sync(); }
        var typed = new HashSet<string>();
        for (var step = 0; step < 60; step++)
        {
            var at = random.Next(3); var s = stores[at];
            trouble = 0;
            var notes = s.Notes.Where(n => s.IsStored(n.Id) && !n.IsTrashed).ToList();
            var what = random.Next(6);
            if (what == 0 || notes.Count == 0) { var n = s.Create(); n.Title = "T" + step; n.Content = "start"; s.Save(n); if (random.Next(3) == 0) s.AddPhotos(n, [s.Photos.Add(Jpeg())]); typed.Add(n.Id); }
            else if (what is 1 or 2) { var n = notes[random.Next(notes.Count)]; Edit(s, n, x => x.Content += " " + step); }
            else if (what == 3 && random.Next(3) == 0) { var n = notes[random.Next(notes.Count)]; s.DeleteForever([n]); typed.Remove(n.Id); }
            trouble = 0.12;
            if (random.Next(2) == 0) try { syncs[at].Sync(); } catch (Exception e) when (e is UnreachableException) { }
            if (random.Next(12) == 0) syncs[at] = Syncer.Resume(s, Folder(), "1")!;
        }
        trouble = 0;
        var wrote = 1;
        for (var round = 0; wrote > 0; round++) { Assert.True(round < 12, "never settles"); wrote = syncs.Sum(x => x.Sync().Written); }
        Assert.Equal(Look(stores[0]), Look(stores[1])); Assert.Equal(Look(stores[0]), Look(stores[2]));
        foreach (var s in stores) foreach (var p in s.Notes.SelectMany(n => n.Photos)) Assert.True(s.Photos.Has(p));
        Assert.Empty(typed.Except(stores[0].Notes.Select(n => n.Id)));
        Assert.Equal(_drive.Files.Count, _drive.Files.Values.Select(f => f.Name).Distinct().Count());
    }

    // ---- Signing in ------------------------------------------------------------------------------

    private Task<GoogleAccount> SignIn(string answer = "code=4%2Fcode", Action<Uri>? browser = null, CancellationToken stop = default) =>
        GoogleAccount.SignIn(_http, new("client", "secret"), browser ?? (u => _ = _drive.Browser(u, answer)), null, stop, "https://g.test/auth", "https://t.test/token");

    [Fact]
    public async Task SigningIn()
    {
        var account = await SignIn();
        Assert.Equal("refresh", account.RefreshToken); Assert.Equal("access-1", account.Token(false, default));
        Assert.Equal(GoogleAccount.Scope, _drive.Asked["scope"]); Assert.StartsWith("http://127.0.0.1:", _drive.Asked["redirect_uri"]);
        await Assert.ThrowsAsync<GoogleAccount.NotSignedInException>(() => SignIn("error=access_denied"));
        await Assert.ThrowsAsync<GoogleAccount.NotSignedInException>(() => SignIn("code=stolen"));
        _drive.Granted = "openid"; await Assert.ThrowsAsync<GoogleAccount.NotSignedInException>(() => SignIn()); _drive.Granted = GoogleAccount.Scope;

        // Something else on this PC calls first, with a guess, and a browser opens a connection it doesn't use.
        await SignIn(browser: u => _ = Task.Run(async () =>
        {
            var back = new Uri(System.Web.HttpUtility.ParseQueryString(u.Query)["redirect_uri"]!);
            using var idle = new TcpClient(); await idle.ConnectAsync(back.Host, back.Port);
            using var http = new HttpClient(); Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync(back + "?state=guess&code=evil")).StatusCode);
            Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync(back + "favicon.ico")).StatusCode);
            await _drive.Browser(u);
        }));
        using var stop = new CancellationTokenSource(100); await Assert.ThrowsAnyAsync<OperationCanceledException>(() => SignIn(browser: _ => { }, stop: stop.Token));

        Assert.Equal(new("me", "s"), GoogleClient.Parse("""{"installed":{"client_id":"me","client_secret":"s"}}"""));
        Assert.Null(GoogleClient.Parse("""{"web":{"client_id":"me"}}""")); Assert.Null(GoogleClient.Parse("nonsense"));
    }
}

file static class More { public static void Let<T>(this T it, Action<T> work) => work(it); }
