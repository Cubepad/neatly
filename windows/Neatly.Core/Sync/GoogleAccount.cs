using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Sync;

/// <summary>Which app is asking, from the file Google gives a developer for a desktop app.</summary>
public sealed record GoogleClient(string Id, string? Secret)
{
    /// <summary>Null if it isn't the file for a desktop app.</summary>
    public static GoogleClient? Parse(string json)
    {
        try { return (JsonNode.Parse(json) as JsonObject)?["installed"] is JsonObject o && Note.Str(o, "client_id") is { Length: > 0 } id ? new(id, Note.Str(o, "client_secret") is { Length: > 0 } s ? s : null) : null; }
        catch (JsonException) { return null; }
    }
}

/// <summary>
/// Signing in to Google with the person's own browser, and the tokens that come of it. It can only reach
/// Neatly's hidden folder in Drive.
/// </summary>
public sealed class GoogleAccount(HttpClient http, GoogleClient client, string refreshToken, string tokenUrl = GoogleAccount.TokenUrl)
{
    public const string Scope = "https://www.googleapis.com/auth/drive.appdata", TokenUrl = "https://oauth2.googleapis.com/token", SignInUrl = "https://accounts.google.com/o/oauth2/v2/auth";

    /// <summary>The person closed the page, said no or left out the permission.</summary>
    public sealed class NotSignedInException(string message) : Exception(message);

    private readonly Lock _lock = new();
    private string? _access;
    private DateTime _until;

    /// <summary>What to keep, protected, to stay signed in.</summary>
    public string RefreshToken { get; } = refreshToken;

    /// <summary>An access token. They last an hour. <paramref name="renew"/> gets a new one even so.</summary>
    public string Token(bool renew, CancellationToken stop)
    {
        lock (_lock)
        {
            if (!renew && _access != null && DateTime.UtcNow < _until) return _access;
            if (RefreshToken.Length == 0) throw new SyncStoppedException(SyncProblem.SignedOut);
            var (status, o) = Post(http, tokenUrl, new() { ["client_id"] = client.Id, ["client_secret"] = client.Secret, ["refresh_token"] = RefreshToken, ["grant_type"] = "refresh_token" }, stop);
            if (status == HttpStatusCode.OK) { Keep(o); return _access!; }
            // The person took the permission away, changed their password, or hasn't used it in half a year.
            if (Note.Str(o, "error") == "invalid_grant") throw new SyncStoppedException(SyncProblem.SignedOut);
            throw new UnreachableException();
        }
    }

    private void Keep(JsonObject o)
    {
        _access = Note.Str(o, "access_token") is { Length: > 0 } t ? t : throw new UnreachableException();
        _until = DateTime.UtcNow.AddSeconds((Note.Long(o, "expires_in") ?? 0) - 120);
    }

    private static (HttpStatusCode, JsonObject) Post(HttpClient http, string url, Dictionary<string, string?> form, CancellationToken stop)
    {
        try
        {
            using var limit = CancellationTokenSource.CreateLinkedTokenSource(stop);
            limit.CancelAfter(TimeSpan.FromSeconds(30));
            using var request = new HttpRequestMessage(HttpMethod.Post, url) { Content = new FormUrlEncodedContent(form.Where(f => f.Value != null)!) };
            using var response = http.Send(request, limit.Token);
            using var body = response.Content.ReadAsStream(limit.Token);
            return (response.StatusCode, JsonNode.Parse(body) as JsonObject ?? []);
        }
        catch (JsonException) { return (HttpStatusCode.BadGateway, []); }
        catch (Exception e) when (e is HttpRequestException or IOException || e is OperationCanceledException && !stop.IsCancellationRequested) { throw new UnreachableException(e); }
    }

    // ---- Signing in ------------------------------------------------------------------------------

    private static string Url64(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    /// <summary>
    /// Opens Google's page in the browser and waits for the person to finish. Google then sends the browser
    /// to this PC with a code, which only the app that started the sign-in can swap for tokens.
    /// </summary>
    /// <param name="hint">The email address to suggest.</param>
    public static async Task<GoogleAccount> SignIn(HttpClient http, GoogleClient client, Action<Uri> openBrowser, string? hint, CancellationToken stop, string signInUrl = SignInUrl, string tokenUrl = TokenUrl)
    {
        var verifier = Url64(RandomNumberGenerator.GetBytes(48));
        var state = Url64(RandomNumberGenerator.GetBytes(24));
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var here = $"http://127.0.0.1:{((IPEndPoint)listener.LocalEndpoint).Port}";
        var ask = new Dictionary<string, string>
        {
            ["client_id"] = client.Id, ["redirect_uri"] = here, ["response_type"] = "code", ["scope"] = Scope, ["state"] = state,
            ["code_challenge"] = Url64(SHA256.HashData(Encoding.ASCII.GetBytes(verifier))), ["code_challenge_method"] = "S256",
            ["access_type"] = "offline", ["prompt"] = hint == null ? "select_account consent" : "consent",
        };
        if (hint != null) ask["login_hint"] = hint;
        openBrowser(new Uri(signInUrl + "?" + string.Join("&", ask.Select(p => p.Key + "=" + Uri.EscapeDataString(p.Value)))));

        var code = await WaitForCode(listener, state, stop);
        var (status, o) = await Task.Run(() => Post(http, tokenUrl, new() { ["client_id"] = client.Id, ["client_secret"] = client.Secret, ["code"] = code, ["code_verifier"] = verifier, ["grant_type"] = "authorization_code", ["redirect_uri"] = here }, stop), stop);
        if (status != HttpStatusCode.OK || Note.Str(o, "refresh_token") is not { Length: > 0 } refresh) throw new NotSignedInException("Google didn't finish signing you in. Try again.");
        if (!Note.Str(o, "scope").Split(' ').Contains(Scope)) throw new NotSignedInException("Neatly needs the box for its own data in Google Drive to be ticked. Try again.");
        var account = new GoogleAccount(http, client, refresh, tokenUrl);
        account.Keep(o);
        return account;
    }

    private static async Task<string> WaitForCode(TcpListener listener, string state, CancellationToken stop)
    {
        while (true)
        {
            using var c = await listener.AcceptTcpClientAsync(stop);
            string? line;
            try
            {
                // Browsers open spare connections that they never use, so don't wait on one for long.
                using var soon = CancellationTokenSource.CreateLinkedTokenSource(stop);
                soon.CancelAfter(TimeSpan.FromSeconds(3));
                line = await new StreamReader(c.GetStream(), leaveOpen: true).ReadLineAsync(soon.Token);
            }
            catch (Exception e) when (e is IOException || e is OperationCanceledException && !stop.IsCancellationRequested) { continue; }
            var path = line?.Split(' ') is [_, var p, ..] ? p : "/";
            var q = new Dictionary<string, string>();
            foreach (var pair in path[(path.IndexOf('?') + 1)..].Split('&')) if (pair.Split('=', 2) is [var k, var v]) q[k] = Uri.UnescapeDataString(v.Replace('+', ' '));
            var ours = q.GetValueOrDefault("state") == state && (q.ContainsKey("code") || q.ContainsKey("error"));
            var good = ours && q.ContainsKey("code");
            try { await c.GetStream().WriteAsync(Page(ours, good), stop); } catch (IOException) { /* The browser didn't wait for it. */ }
            if (good) return q["code"];
            if (ours) throw new NotSignedInException("Google didn't sign you in, so nothing's changed.");
        }
    }

    private static byte[] Page(bool ours, bool good)
    {
        var words = good ? "<h1>You're signed in</h1><p>You can close this tab and go back to Neatly.</p>" : ours ? "<h1>You're not signed in</h1><p>You can close this tab. To try again, go back to Neatly.</p>" : "";
        var body = "<!doctype html><html lang=en><meta charset=utf-8><meta name=color-scheme content='light dark'><title>Neatly</title><style>body{font:16px/1.5 'Segoe UI Variable','Segoe UI',sans-serif;max-width:32rem;margin:20vh auto;padding:0 1.5rem}h1{font-weight:600}</style>" + words;
        return Encoding.UTF8.GetBytes($"HTTP/1.1 {(ours ? "200 OK" : "404 Not Found")}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {Encoding.UTF8.GetByteCount(body)}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{body}");
    }
}
