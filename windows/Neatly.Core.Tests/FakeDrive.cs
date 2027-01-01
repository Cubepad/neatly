#if DEBUG
using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Tests;

/// <summary>Enough of Google Drive and Google's sign-in to sync through, for any number of devices on one account. It can be made to misbehave.</summary>
internal sealed class FakeDrive : HttpMessageHandler
{
    public sealed record Item(string Name, byte[] Data, DateTime Modified);

    private readonly Lock _lock = new();
    public readonly SortedDictionary<string, Item> Files = new(StringComparer.Ordinal);
    private readonly List<string> _changes = []; // Ids, in order.
    private readonly Dictionary<string, (string? Id, string Name)> _uploads = [];
    private DateTime _clock = new(2027, 1, 1, 0, 0, 0, DateTimeKind.Utc);
    private int _ids;

    /// <summary>Every request, as "GET /path".</summary>
    public readonly List<string> Requests = [];
    /// <summary>Called for each request. An answer is given instead of the real one.</summary>
    public Func<HttpRequestMessage, HttpResponseMessage?>? Instead;
    /// <summary>Called after a request has worked. True loses the answer.</summary>
    public Func<HttpRequestMessage, bool>? Lose;
    public bool Offline, SignedOut;
    public string Access = "access-1", Email = "sam@example.com", Granted = "https://www.googleapis.com/auth/drive.appdata";
    public int PageSize = 1000;
    /// <summary>What the sign-in was started with, to check the code is swapped by the same app.</summary>
    public Dictionary<string, string> Asked = [];

    public static HttpResponseMessage Refuse(int status, string reason) => Give(status, new JsonObject { ["error"] = new JsonObject { ["code"] = status, ["errors"] = new JsonArray(new JsonObject { ["reason"] = reason }) } });
    private static HttpResponseMessage Give(int status, JsonNode body) => new((HttpStatusCode)status) { Content = new StringContent(body.ToJsonString()) };

    public string Put(string name, byte[] data) { lock (_lock) { var id = "id" + ++_ids; Save(id, name, data); return id; } }
    private void Save(string id, string name, byte[] data) { _clock = _clock.AddMilliseconds(7); Files[id] = new(name, data, _clock); _changes.Add(id); }

    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage r, CancellationToken stop) => Task.Run(() => Send(r, stop), stop);
    protected override HttpResponseMessage Send(HttpRequestMessage r, CancellationToken stop)
    {
        stop.ThrowIfCancellationRequested();
        if (Offline) throw new HttpRequestException("offline");
        lock (_lock) Requests.Add(r.Method + " " + r.RequestUri!.AbsolutePath);
        if (Instead?.Invoke(r) is { } other) return other;
        var body = new MemoryStream();
        r.Content?.CopyTo(body, null, stop);
        HttpResponseMessage answer;
        lock (_lock) answer = Answer(r, body.ToArray());
        if (Lose?.Invoke(r) == true) throw new HttpRequestException("lost");
        return answer;
    }

    private static JsonObject Show(string id, Item i) => new() { ["id"] = id, ["name"] = i.Name, ["size"] = i.Data.Length.ToString(CultureInfo.InvariantCulture), ["modifiedTime"] = i.Modified.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", CultureInfo.InvariantCulture) };

    private HttpResponseMessage Answer(HttpRequestMessage r, byte[] body)
    {
        var path = r.RequestUri!.AbsolutePath;
        var q = r.RequestUri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries).Select(p => p.Split('=', 2)).ToDictionary(p => p[0], p => Uri.UnescapeDataString(p[1]));
        if (path == "/token") return Token(Encoding.UTF8.GetString(body).Split('&').Select(p => p.Split('=', 2)).ToDictionary(p => p[0], p => Uri.UnescapeDataString(p[1])));
        if (path.StartsWith("/session/", StringComparison.Ordinal))
        {
            var (at, name) = _uploads[path]; Save(at!, name, body);
            return Give(200, Show(at!, Files[at!]));
        }
        if (r.Headers.Authorization is not { Scheme: "Bearer" } a || a.Parameter != Access) return Refuse(401, "authError");

        int Skip() => q.TryGetValue("pageToken", out var t) ? int.Parse(t, CultureInfo.InvariantCulture) : 0;
        void Hidden(string key = "spaces") { if (q.GetValueOrDefault(key) != "appDataFolder") throw new InvalidOperationException("Asked for the whole Drive: " + r.RequestUri); }
        switch (r.Method.Method, path)
        {
            case ("GET", "/drive/v3/about"): return Give(200, new JsonObject { ["user"] = new JsonObject { ["emailAddress"] = Email } });
            case ("GET", "/drive/v3/changes/startPageToken"): return Give(200, new JsonObject { ["startPageToken"] = _changes.Count.ToString(CultureInfo.InvariantCulture) });
            case ("GET", "/drive/v3/files/generateIds"): Hidden("space"); return Give(200, new JsonObject { ["ids"] = new JsonArray([.. Enumerable.Range(0, 100).Select(_ => (JsonNode)("id" + ++_ids))]) });
            case ("GET", "/drive/v3/files"):
            {
                Hidden();
                var o = new JsonObject { ["files"] = new JsonArray([.. Files.Skip(Skip()).Take(PageSize).Select(f => Show(f.Key, f.Value))]) };
                if (Skip() + PageSize < Files.Count) o["nextPageToken"] = (Skip() + PageSize).ToString(CultureInfo.InvariantCulture);
                return Give(200, o);
            }
            case ("GET", "/drive/v3/changes"):
            {
                Hidden();
                var some = _changes.Skip(Skip()).Take(PageSize).ToList();
                var o = new JsonObject { ["changes"] = new JsonArray([.. some.Select(id => Files.TryGetValue(id, out var f) ? new JsonObject { ["fileId"] = id, ["removed"] = false, ["file"] = Show(id, f) } : new JsonObject { ["fileId"] = id, ["removed"] = true })]) };
                o[Skip() + some.Count < _changes.Count ? "nextPageToken" : "newStartPageToken"] = (Skip() + some.Count).ToString(CultureInfo.InvariantCulture);
                return Give(200, o);
            }
            case ("GET", _): return Files.TryGetValue(path["/drive/v3/files/".Length..], out var file) ? new(HttpStatusCode.OK) { Content = new ByteArrayContent(file.Data) } : Refuse(404, "notFound");
            case ("DELETE", _): var gone = path["/drive/v3/files/".Length..]; if (!Files.Remove(gone)) return Refuse(404, "notFound"); _changes.Add(gone); return new(HttpStatusCode.NoContent);
        }

        if (!path.StartsWith("/upload/drive/v3/files", StringComparison.Ordinal)) return Refuse(400, "badRequest");
        if (r.Method == HttpMethod.Patch)
        {
            var id = path["/upload/drive/v3/files/".Length..];
            if (!Files.TryGetValue(id, out var was)) return Refuse(404, "notFound");
            if (q["uploadType"] == "resumable") return Session(id, was.Name);
            if (body.Length > 5 * 1024 * 1024) return Refuse(413, "uploadTooLarge");
            Save(id, was.Name, body);
            return Give(200, Show(id, Files[id]));
        }
        var (about, data) = q["uploadType"] == "multipart" ? Parts(r, body) : (body, []);
        if (data.Length > 5 * 1024 * 1024) return Refuse(413, "uploadTooLarge");
        var o2 = (JsonObject)JsonNode.Parse(about)!;
        var (newId, newName) = (o2["id"]!.GetValue<string>(), o2["name"]!.GetValue<string>());
        if (o2["parents"]![0]!.GetValue<string>() != "appDataFolder") throw new InvalidOperationException("Not in the hidden folder");
        if (Files.ContainsKey(newId)) return Refuse(409, "fileIdInUse");
        if (q["uploadType"] == "resumable") return Session(newId, newName);
        Save(newId, newName, data);
        return Give(200, Show(newId, Files[newId]));
    }

    private HttpResponseMessage Session(string id, string name)
    {
        var at = "/session/" + _uploads.Count;
        _uploads[at] = (id, name);
        return new(HttpStatusCode.OK) { Headers = { Location = new("https://upload.test" + at) } };
    }

    private static (byte[] About, byte[] Data) Parts(HttpRequestMessage r, byte[] body)
    {
        var edge = Encoding.ASCII.GetBytes("--" + r.Content!.Headers.ContentType!.Parameters.Single(p => p.Name == "boundary").Value!.Trim('"'));
        byte[] Next(ref int at)
        {
            var start = at + body.AsSpan(at).IndexOf("\r\n\r\n"u8) + 4;
            var length = body.AsSpan(start).IndexOf(edge) - 2;
            at = start + length;
            return body[start..(start + length)];
        }
        var from = 0;
        return (Next(ref from), Next(ref from));
    }

    private HttpResponseMessage Token(Dictionary<string, string> f)
    {
        static HttpResponseMessage No(string why) => Give(400, new JsonObject { ["error"] = why });
        if (f["client_id"] != "client" || f["client_secret"] != "secret") return No("invalid_client");
        if (f["grant_type"] == "refresh_token") return SignedOut || f["refresh_token"] != "refresh" ? No("invalid_grant") : Give(200, new JsonObject { ["access_token"] = Access, ["expires_in"] = 3600 });
        var hash = Convert.ToBase64String(System.Security.Cryptography.SHA256.HashData(Encoding.ASCII.GetBytes(f["code_verifier"]))).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        if (f["code"] != "4/code" || hash != Asked["code_challenge"] || f["redirect_uri"] != Asked["redirect_uri"]) return No("invalid_grant");
        SignedOut = false;
        return Give(200, new JsonObject { ["access_token"] = Access, ["expires_in"] = 3600, ["refresh_token"] = "refresh", ["scope"] = Granted });
    }

    /// <summary>What the person's browser does with the sign-in page, down to going back to the app.</summary>
    public async Task<string> Browser(Uri page, string answer = "code=4%2Fcode")
    {
        Asked = page.Query.TrimStart('?').Split('&').Select(p => p.Split('=', 2)).ToDictionary(p => p[0], p => Uri.UnescapeDataString(p[1]));
        using var browser = new HttpClient();
        return await browser.GetStringAsync($"{Asked["redirect_uri"]}/?state={Uri.EscapeDataString(Asked["state"])}&{answer}");
    }
}
#endif
