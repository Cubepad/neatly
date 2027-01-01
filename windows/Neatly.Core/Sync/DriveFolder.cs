using System.Collections.Concurrent;
using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Sync;

/// <summary>
/// The hidden folder Google Drive gives Neatly, by the rules in spec/sync.md. What's in it is remembered,
/// and <see cref="Folders"/>, which is how every sync starts, asks only for what's changed.
/// </summary>
/// <param name="token">Gives an access token, or a new one if the last was refused.</param>
public sealed class DriveFolder(HttpClient http, Func<bool, CancellationToken, string> token, string api = "https://www.googleapis.com") : ISyncFolder
{
    private const int SmallUpload = 5 * 1024 * 1024, ReadyBytes = 32 * 1024 * 1024;
    private const string FileFields = "id,name,size,modifiedTime";

    private sealed record Item(string Id, string Path, long Size, long Modified);

    private readonly Lock _lock = new();
    private readonly Dictionary<string, Item> _items = []; // By id.
    private Dictionary<string, Dictionary<string, Item>> _folders = []; // By folder, then name.
    private readonly ConcurrentDictionary<string, (string Id, long Modified, byte[] Data)> _ready = [], _small = [];
    private readonly Queue<string> _newIds = [];
    private string? _changesFrom;
    private DateTime _listedAt;
    private volatile bool _down;

    /// <summary>How long to wait before the first retry. It doubles each time.</summary>
    public TimeSpan FirstWait { get; set; } = TimeSpan.FromSeconds(1);
    /// <summary>Gives up on whatever's going on, such as when the app is closing.</summary>
    public CancellationToken Stop { get; set; }

    public int AtOnce => 4;
    /// <summary>It's always there. If it can't be reached, <see cref="Folders"/> says so.</summary>
    public bool Exists => true;

    // ---- What's in it ----------------------------------------------------------------------------

    public IReadOnlyList<string> Folders()
    {
        _down = false;
        if (_changesFrom == null || DateTime.UtcNow - _listedAt > TimeSpan.FromHours(6) || !Update()) ListAll();
        lock (_lock)
        {
            _folders = [];
            foreach (var i in _items.Values) Show(i);
            return [.. _folders.Keys.Select(f => f.Split('/')[0]).Distinct()];
        }
    }

    public IReadOnlyList<FileEntry> Files(string folder)
    {
        lock (_lock) return _folders.TryGetValue(folder, out var files) ? [.. files.Select(f => new FileEntry(f.Key, f.Value.Size, f.Value.Modified))] : [];
    }

    private static (string Folder, string Name) Split(string path) => path.LastIndexOf('/') is >= 0 and var i ? (path[..i], path[(i + 1)..]) : ("", path);

    /// <summary>Two files can have one name. The one changed last counts.</summary>
    private void Show(Item i)
    {
        var (folder, name) = Split(i.Path);
        if (folder.Length == 0) return;
        if (!_folders.TryGetValue(folder, out var files)) files = _folders[folder] = [];
        if (!files.TryGetValue(name, out var other) || (i.Modified, i.Id).CompareTo((other.Modified, other.Id)) > 0) files[name] = i;
    }

    private Item? Find(string path)
    {
        var (folder, name) = Split(path);
        lock (_lock) return _folders.GetValueOrDefault(folder)?.GetValueOrDefault(name);
    }

    private static Item? Read(JsonNode? file, string? id = null)
    {
        if (file is not JsonObject f || Note.Str(f, "name") is not { Length: > 0 } name) return null;
        var modified = DateTimeOffset.TryParse(Note.Str(f, "modifiedTime"), CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var at) ? at.ToUnixTimeMilliseconds() : 0;
        return new(id ?? Note.Str(f, "id"), name, long.TryParse(Note.Str(f, "size"), out var size) ? size : 0, modified);
    }

    private void ListAll()
    {
        // The token comes first, so a change made while listing is seen next time.
        var from = Note.Str(Json(Get("/drive/v3/changes/startPageToken")), "startPageToken");
        var all = new List<Item>();
        string? page = null;
        do
        {
            var o = Json(Get($"/drive/v3/files?spaces=appDataFolder&pageSize=1000&fields=nextPageToken,files({FileFields})" + (page == null ? "" : "&pageToken=" + Uri.EscapeDataString(page))));
            foreach (var f in o["files"] as JsonArray ?? []) if (Read(f) is { } i) all.Add(i);
            page = Note.Str(o, "nextPageToken") is { Length: > 0 } next ? next : null;
        } while (page != null);
        lock (_lock)
        {
            _items.Clear();
            foreach (var i in all) _items[i.Id] = i;
        }
        (_changesFrom, _listedAt) = (from, DateTime.UtcNow);
    }

    /// <summary>Asks what's changed since last time. False if Drive no longer knows.</summary>
    private bool Update()
    {
        var changed = new Dictionary<string, Item?>();
        var page = _changesFrom!;
        while (true)
        {
            var answer = Get($"/drive/v3/changes?spaces=appDataFolder&pageSize=1000&includeRemoved=true&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file({FileFields}))&pageToken=" + Uri.EscapeDataString(page), refusedIsFine: true);
            if (answer.Status != HttpStatusCode.OK) return false;
            var o = Json(answer);
            foreach (var c in o["changes"] as JsonArray ?? [])
                if (c is JsonObject change && Note.Str(change, "fileId") is { Length: > 0 } id) changed[id] = Note.Bool(change, "removed") ? null : Read(change["file"], id);
            if (Note.Str(o, "nextPageToken") is { Length: > 0 } next) { page = next; continue; }
            if (Note.Str(o, "newStartPageToken") is not { Length: > 0 } from) return false;
            page = from;
            break;
        }
        lock (_lock) foreach (var (id, i) in changed) if (i == null) _items.Remove(id); else _items[id] = i;
        _changesFrom = page;
        return true;
    }

    // ---- Reading ---------------------------------------------------------------------------------

    /// <summary>Downloads several files at once, so that reading them one at a time isn't slow.</summary>
    public void Expect(IReadOnlyCollection<string> paths)
    {
        _ready.Clear();
        var size = 0L;
        Together.Each(paths, AtOnce, path =>
        {
            if (Find(path) is not { } i || Interlocked.Add(ref size, i.Size) > ReadyBytes) return; // Read on its own when it's needed.
            try { if (Download(i) is { } data) _ready[path] = (i.Id, i.Modified, data); } catch (IOException) { /* Reading it says so. */ }
        }, Stop);
    }

    private static byte[]? Kept(ConcurrentDictionary<string, (string Id, long Modified, byte[] Data)> where, string path, Item i) =>
        where.TryGetValue(path, out var k) && k.Id == i.Id && k.Modified == i.Modified ? k.Data : null;

    public byte[]? Read(string path, int max)
    {
        if (Find(path) is not { } i || i.Size > max) return null;
        // Every sync looks at each device's own two small files.
        var small = path.EndsWith("/key.json", StringComparison.Ordinal) || path.EndsWith("/device.nsync", StringComparison.Ordinal);
        if (Kept(small ? _small : _ready, path, i) is { } kept) { _ready.TryRemove(path, out _); return kept; }
        var data = Download(i);
        if (data == null || data.Length > max) return null;
        if (small) _small[path] = (i.Id, i.Modified, data);
        return data;
    }

    private byte[]? Download(Item i) => Get($"/drive/v3/files/{i.Id}?alt=media", i.Size) is { Status: HttpStatusCode.OK } a ? a.Body : null;

    // ---- Writing ---------------------------------------------------------------------------------

    public void Write(string path, byte[] data)
    {
        var saved = Find(path) is { } i ? Upload(i.Id, null, data) : null;
        if (saved == null)
        {
            var id = NewId();
            // Refused as a duplicate means an earlier try did work, and only its answer was lost.
            saved = Upload(id, path, data) ?? Upload(id, null, data) ?? throw new IOException("Google Drive wouldn't take a file");
        }
        lock (_lock)
        {
            saved = saved with { Path = path };
            _items[saved.Id] = saved;
            Show(saved);
        }
    }

    /// <summary>Makes a file if it's given a path, otherwise replaces one. Null if it's already there, or isn't.</summary>
    private Item? Upload(string id, string? path, byte[] data)
    {
        var about = path == null ? "{}" : new JsonObject { ["id"] = id, ["name"] = path, ["mimeType"] = "application/octet-stream", ["parents"] = new JsonArray("appDataFolder") }.ToJsonString();
        var method = path == null ? HttpMethod.Patch : HttpMethod.Post;
        var to = $"{api}/upload/drive/v3/files{(path == null ? "/" + id : "")}?fields={FileFields}&uploadType=";
        HttpContent Bytes() => new ByteArrayContent(data) { Headers = { ContentType = new("application/octet-stream") } };
        HttpContent About() => new StringContent(about, Encoding.UTF8, "application/json");
        Answer a;
        if (data.Length <= SmallUpload)
            a = Send(() => path == null ? new(method, to + "media") { Content = Bytes() } : new(method, to + "multipart") { Content = new MultipartContent("related") { About(), Bytes() } }, data.Length);
        else
        {
            a = Send(() => { var r = new HttpRequestMessage(method, to + "resumable") { Content = About() }; r.Headers.Add("X-Upload-Content-Length", data.Length.ToString(CultureInfo.InvariantCulture)); return r; });
            if (a.Status == HttpStatusCode.OK) { var there = a.Location ?? throw new IOException("Google Drive didn't say where to put a file"); a = Send(() => new(HttpMethod.Put, there) { Content = Bytes() }, data.Length); }
        }
        if (a.Status is HttpStatusCode.NotFound or HttpStatusCode.Conflict) return null;
        return Read(Json(a)) ?? throw new IOException("Google Drive gave an answer Neatly doesn't understand");
    }

    private string NewId()
    {
        lock (_newIds)
        {
            if (_newIds.Count == 0)
                foreach (var id in Json(Get("/drive/v3/files/generateIds?space=appDataFolder&count=100"))["ids"] as JsonArray ?? []) _newIds.Enqueue(id!.GetValue<string>());
            return _newIds.TryDequeue(out var next) ? next : throw new IOException("Google Drive gave an answer Neatly doesn't understand");
        }
    }

    public void Delete(string path)
    {
        List<Item> gone;
        lock (_lock) gone = [.. _items.Values.Where(i => i.Path == path || i.Path.StartsWith(path + "/", StringComparison.Ordinal))];
        Together.Each(gone, AtOnce, i =>
        {
            Send(() => new(HttpMethod.Delete, $"{api}/drive/v3/files/{i.Id}")); // Not found is as good as deleted.
            lock (_lock)
            {
                _items.Remove(i.Id);
                var (folder, name) = Split(i.Path);
                if (_folders.TryGetValue(folder, out var files)) { files.Remove(name); if (files.Count == 0) _folders.Remove(folder); }
            }
        }, Stop);
    }

    // ---- Talking to Google -----------------------------------------------------------------------

    /// <summary>The email address of the account, to show which one it is.</summary>
    public string Account() => Json(Get("/drive/v3/about?fields=user(emailAddress)"))["user"] is JsonObject u ? Note.Str(u, "emailAddress") : "";

    private readonly record struct Answer(HttpStatusCode Status, byte[] Body, Uri? Location);

    private static JsonObject Json(Answer a)
    {
        try { if (a.Status == HttpStatusCode.OK && JsonNode.Parse(a.Body) is JsonObject o) return o; } catch (JsonException) { }
        throw new IOException($"Google Drive gave an answer Neatly doesn't understand ({(int)a.Status})");
    }

    private Answer Get(string path, long size = 0, bool refusedIsFine = false) => Send(() => new(HttpMethod.Get, api + path), size, refusedIsFine);

    /// <summary>
    /// Sends a request, trying again where that could help. Comes back for success, "not found" and "already
    /// there"; anything else throws. <paramref name="size"/> is of what's sent or fetched, to know how long to wait.
    /// </summary>
    private Answer Send(Func<HttpRequestMessage> make, long size = 0, bool refusedIsFine = false)
    {
        var (renew, wait) = (false, FirstWait);
        for (var attempt = 1; ; attempt++)
        {
            Stop.ThrowIfCancellationRequested();
            if (_down) throw new UnreachableException();
            var access = token(renew, Stop);
            Answer a;
            try
            {
                using var limit = CancellationTokenSource.CreateLinkedTokenSource(Stop);
                limit.CancelAfter(TimeSpan.FromSeconds(30 + size / 30_000));
                using var request = make();
                request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", access);
                using var response = http.Send(request, HttpCompletionOption.ResponseHeadersRead, limit.Token);
                using var body = new MemoryStream();
                using (var from = response.Content.ReadAsStream(limit.Token)) from.CopyToAsync(body, limit.Token).GetAwaiter().GetResult();
                a = new(response.StatusCode, body.ToArray(), response.Headers.Location);
            }
            catch (Exception e) when (e is HttpRequestException or IOException || e is OperationCanceledException && !Stop.IsCancellationRequested)
            {
                if (attempt >= 3) { _down = true; throw new UnreachableException(e); }
                Wait(); continue;
            }

            if ((int)a.Status is >= 200 and < 300 || a.Status is HttpStatusCode.NotFound or HttpStatusCode.Conflict) return a;
            var reason = Reason(a.Body);
            if (a.Status == HttpStatusCode.Unauthorized)
            {
                if (renew) throw new SyncStoppedException(SyncProblem.SignedOut);
                renew = true; continue;
            }
            if (reason is "storageQuotaExceeded") throw new SyncStoppedException(SyncProblem.StorageFull);
            if (reason is "insufficientPermissions") throw new SyncStoppedException(SyncProblem.SignedOut);
            if ((int)a.Status is 429 or >= 500 || reason is "rateLimitExceeded" or "userRateLimitExceeded")
            {
                if (attempt >= 6) { _down = true; throw new UnreachableException(); }
                Wait(); continue;
            }
            if (refusedIsFine) return a;
            throw new IOException($"Google Drive refused ({(int)a.Status} {reason})");
        }

        void Wait()
        {
            Stop.WaitHandle.WaitOne(wait + wait * Random.Shared.NextDouble());
            wait *= 2;
        }
    }

    private static string? Reason(byte[] body)
    {
        try { return (((JsonNode.Parse(body) as JsonObject)?["error"] as JsonObject)?["errors"] as JsonArray)?.OfType<JsonObject>().Select(e => Note.Str(e, "reason")).FirstOrDefault(); }
        catch (JsonException) { return null; }
    }
}
