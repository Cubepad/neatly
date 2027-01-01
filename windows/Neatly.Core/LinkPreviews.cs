using System.Buffers.Binary;
using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Neatly.Core;

/// <summary>What a web page says about itself, for the card under a note. <see cref="Failed"/> if it couldn't be read.</summary>
public sealed record LinkPreview(string Url, string Site, string? Title = null, string? Description = null, string? ImageUrl = null, bool Failed = false)
{
    /// <summary>A smaller copy of the page's picture.</summary>
    public byte[]? Picture { get; init; }
}

/// <summary>
/// Reads the start of pages that notes link to, as LinkFetcher does on Android: nothing on them is run, and no cookies or
/// personal details are sent. Only public web addresses are ever opened, so a note, or a page that redirects, can't reach
/// this PC or others on its network. What's found is kept in sealed files, whose names don't say which pages they're for.
/// </summary>
public sealed partial class LinkPreviews : IDisposable
{
    public const int Most = 6;
    /// <summary>How wide or tall a page's picture is kept. They were once smaller, and those are read again when next needed.</summary>
    public const int PictureSize = 640;
    private const int MaxPage = 400_000, MaxPicture = 6_000_000, Redirects = 5, Iv = 12, Tag = 16;
    private static readonly TimeSpan Limit = TimeSpan.FromSeconds(12), FailedFor = TimeSpan.FromDays(1), FreshFor = TimeSpan.FromDays(14), KeptFor = TimeSpan.FromDays(60);

    private readonly string _folder;
    private readonly byte[] _key;
    private readonly HttpClient _http;
    private readonly Func<byte[], Task<byte[]>>? _shrink;

    /// <param name="shrink">Makes a picture small enough to keep. Without it there are no pictures.</param>
    /// <param name="web">Stands in for the internet in the tests.</param>
    internal LinkPreviews(string folder, byte[] key, Func<byte[], Task<byte[]>>? shrink, HttpMessageHandler? web = null)
    {
        (_folder, _shrink) = (folder, shrink);
        _key = HKDF.DeriveKey(HashAlgorithmName.SHA256, key, 32, info: "neatly-link-previews"u8.ToArray());
        _http = new(web ?? new SocketsHttpHandler { AllowAutoRedirect = false, UseCookies = false, UseProxy = false, ConnectTimeout = TimeSpan.FromSeconds(6), AutomaticDecompression = DecompressionMethods.All, ConnectCallback = Connect, MaxResponseHeadersLength = 64 }) { Timeout = Timeout.InfiniteTimeSpan };
    }

    public void Dispose() => _http.Dispose();

    // ---- Only the public web -------------------------------------------------------------------

    /// <summary>Connects to the very address that was checked, so a name can't be looked up again and lead somewhere else.</summary>
    private static async ValueTask<Stream> Connect(SocketsHttpConnectionContext context, CancellationToken stop)
    {
        var found = IPAddress.TryParse(context.DnsEndPoint.Host.Trim('[', ']'), out var ip) ? [ip] : await Dns.GetHostAddressesAsync(context.DnsEndPoint.Host, stop);
        if (found.Length == 0 || !found.All(IsPublic)) throw new HttpRequestException("Not a public address");
        var socket = new Socket(SocketType.Stream, ProtocolType.Tcp) { NoDelay = true };
        try { await socket.ConnectAsync(found, context.DnsEndPoint.Port, stop); return new NetworkStream(socket, ownsSocket: true); }
        catch { socket.Dispose(); throw; }
    }

    /// <summary>Whether an address is on the internet, rather than this PC or a network it's on.</summary>
    public static bool IsPublic(IPAddress address)
    {
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        var b = address.GetAddressBytes();
        if (b.Length == 4)
            return (b[0], b[1]) is not ((0 or 10 or 127 or >= 224, _) or (100, >= 64 and <= 127) or (169, 254) or (172, >= 16 and <= 31) or (192, 168) or (198, 18 or 19)) && (b[0], b[1], b[2]) != (192, 0, 0);
        // Only 2000::/3 is used on the internet. Addresses that wrap an older one go by that.
        if (BinaryPrimitives.ReadUInt16BigEndian(b) == 0x2002) return IsPublic(new IPAddress(b.AsSpan(2, 4)));
        if (b.AsSpan(0, 12).SequenceEqual((ReadOnlySpan<byte>)[0, 0x64, 0xFF, 0x9B, 0, 0, 0, 0, 0, 0, 0, 0])) return IsPublic(new IPAddress(b.AsSpan(12, 4)));
        return (b[0] & 0xE0) == 0x20 && !b.AsSpan(0, 4).SequenceEqual((ReadOnlySpan<byte>)[0x20, 0x01, 0, 0]);
    }

    private static bool IsWeb(Uri u) => u.Scheme is "https" or "http" && u.UserInfo.Length == 0 && u.Host.Length > 0 && !u.Host.Equals("localhost", StringComparison.OrdinalIgnoreCase)
        && (!IPAddress.TryParse(u.Host.Trim('[', ']'), out var ip) || IsPublic(ip));

    // ---- Reading a page --------------------------------------------------------------------------

    private async Task<(HttpResponseMessage, Uri)> Get(Uri at, string accept, bool secure, CancellationToken stop)
    {
        for (var i = 0; ; i++)
        {
            if (!IsWeb(at) || secure && at.Scheme != "https") throw new HttpRequestException("Not a public web page");
            using var ask = new HttpRequestMessage(HttpMethod.Get, at);
            ask.Headers.TryAddWithoutValidation("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) LinkPreview");
            ask.Headers.TryAddWithoutValidation("Accept", accept);
            var response = await _http.SendAsync(ask, HttpCompletionOption.ResponseHeadersRead, stop);
            if ((int)response.StatusCode is not (>= 300 and <= 399) || response.Headers.Location is not { } next || i == Redirects)
            {
                if (response.IsSuccessStatusCode) return (response, at);
                response.Dispose();
                throw new HttpRequestException("The page isn't there");
            }
            response.Dispose();
            at = new Uri(at, next);
        }
    }

    private static async Task<byte[]> Read(HttpResponseMessage response, int most, Func<byte[], int, bool>? enough, CancellationToken stop)
    {
        using var from = await response.Content.ReadAsStreamAsync(stop);
        var buffer = new byte[Math.Min(most, 64 * 1024)];
        var total = 0;
        while (true)
        {
            if (total == buffer.Length) { if (total == most) break; Array.Resize(ref buffer, Math.Min(most, buffer.Length * 2)); }
            var n = await from.ReadAsync(buffer.AsMemory(total), stop);
            if (n == 0) break;
            total += n;
            if (enough?.Invoke(buffer, total) == true) break;
        }
        return buffer[..total];
    }

    private async Task<LinkPreview> Fetch(string url, CancellationToken stop)
    {
        var start = new Uri(url, UriKind.Absolute);
        var (response, at) = await Get(start, "text/html,application/xhtml+xml;q=0.9,image/*;q=0.8", secure: false, stop);
        using (response)
        {
            var type = response.Content.Headers.ContentType;
            if (type?.MediaType?.StartsWith("image/", StringComparison.OrdinalIgnoreCase) == true)
                return new(url, Host(at), Short(Uri.UnescapeDataString(at.Segments[^1])) is { Length: > 1 } name ? name : null, ImageUrl: at.Scheme == "https" ? at.AbsoluteUri : null);
            if (type?.MediaType is { } media && !media.Contains("html", StringComparison.OrdinalIgnoreCase)) return new(url, Host(at), Failed: true);
            // What a page says about itself is in its head, so there's no need to read on.
            var page = await Read(response, MaxPage, (b, n) => n > 4096 && b.AsSpan(0, n).IndexOf("</head>"u8) >= 0, stop);
            return Parse(Words(page, type?.CharSet), url, at);
        }
    }

    private static string Words(byte[] page, string? charset)
    {
        charset ??= Charset().Match(Encoding.Latin1.GetString(page, 0, Math.Min(page.Length, 2048))) is { Success: true } m ? m.Groups[1].Value : null;
        try { return Encoding.GetEncoding(charset?.Trim('"', '\'') ?? "utf-8").GetString(page); }
        catch (ArgumentException) { return Encoding.UTF8.GetString(page); }
    }

    internal static LinkPreview Parse(string html, string url, Uri at)
    {
        var meta = new Dictionary<string, string>();
        foreach (Match m in Meta().Matches(html))
            if ((Attribute(m.Value, "property") ?? Attribute(m.Value, "name")) is { } key && Attribute(m.Value, "content") is { } content && content.Trim().Length > 0) meta.TryAdd(key.ToLowerInvariant(), content);
        string? Of(params string[] keys) => keys.Select(k => meta.GetValueOrDefault(k)).FirstOrDefault(v => v != null);
        string? Cleaned(string? s) => s != null && Short(s) is { Length: > 0 } c ? c : null;
        var title = Cleaned(Of("og:title", "twitter:title") ?? (Title().Match(html) is { Success: true } t ? t.Groups[1].Value : null));
        var about = Cleaned(Of("og:description", "twitter:description", "description"));
        var image = Of("og:image", "og:image:url", "twitter:image") is { } i && Uri.TryCreate(at, WebUtility.HtmlDecode(i).Trim(), out var u) && u.Scheme == "https" && IsWeb(u) ? u.AbsoluteUri : null;
        return new(url, Cleaned(Of("og:site_name")) ?? Host(at), title, about, image, title == null && about == null && image == null);
    }

    public static string Host(Uri u) => u.IdnHost is var h && h.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ? h[4..] : h;

    private static string? Attribute(string tag, string name)
    {
        foreach (Match m in Attributes().Matches(tag))
            if (m.Groups[1].Value.Equals(name, StringComparison.OrdinalIgnoreCase)) return m.Groups[2].Success ? m.Groups[2].Value : m.Groups[3].Success ? m.Groups[3].Value : m.Groups[4].Value;
        return null;
    }

    private static string Short(string s)
    {
        s = Spaces().Replace(new string([.. WebUtility.HtmlDecode(s).Where(c => !char.IsControl(c) || char.IsWhiteSpace(c))]), " ").Trim();
        return s.Length <= 300 ? s : StringInfo.GetNextTextElementLength(s, 299) > 1 ? s[..299] : s[..300];
    }

    // Each with a limit on time as well, because pages can be written to make them slow.
    [GeneratedRegex(@"<meta\b[^>]{0,4000}>", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, 1000)] private static partial Regex Meta();
    [GeneratedRegex(@"<title[^>]{0,500}>([^<]{0,2000})</title", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, 1000)] private static partial Regex Title();
    [GeneratedRegex(@"([\w:\-]+)\s{0,20}=\s{0,20}(?:""([^""]*)""|'([^']*)'|([^\s""'>]+))", RegexOptions.CultureInvariant, 1000)] private static partial Regex Attributes();
    [GeneratedRegex(@"<meta[^>]{0,200}charset\s{0,5}=\s{0,5}[""']?([\w\-]{2,30})", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, 1000)] private static partial Regex Charset();
    [GeneratedRegex(@"\s+")] private static partial Regex Spaces();

    // ---- Keeping them ----------------------------------------------------------------------------

    /// <summary>What's known about a page, reading it if that's nothing or old. Never throws for a page that can't be read.</summary>
    public async Task<LinkPreview> Find(string url, CancellationToken stop = default)
    {
        var (kept, at) = await Task.Run(() => Kept(url), stop);
        if (kept != null && DateTime.UtcNow - at is var age && age >= TimeSpan.Zero && age < (kept.Failed ? FailedFor : FreshFor)) return kept;
        Task<LinkPreview> reading;
        lock (_reading)
        {
            if (_reading.TryGetValue(url, out var other)) reading = other.Page;
            else
            {
                var forgotten = new CancellationTokenSource();
                reading = Look(url, kept, forgotten.Token);
                if (!reading.IsCompleted) _reading[url] = (reading, forgotten);
            }
        }
        return await reading.WaitAsync(stop);
    }

    /// <summary>The pages being read now. A note and its card want the same one, and it's only asked for once.</summary>
    private readonly Dictionary<string, (Task<LinkPreview> Page, CancellationTokenSource Forgotten)> _reading = [];

    /// <summary>Whether a page has been read before, so showing it doesn't need the internet.</summary>
    public bool Knows(string url) => Kept(url).Item1 is { Failed: false };

    private async Task<LinkPreview> Look(string url, LinkPreview? kept, CancellationToken stop)
    {
        try { return await Read(url, kept, stop); }
        finally { lock (_reading) _reading.Remove(url); }
    }

    private async Task<LinkPreview> Read(string url, LinkPreview? kept, CancellationToken stop)
    {
        LinkPreview found;
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(stop);
        limit.CancelAfter(Limit);
        try
        {
            found = await Fetch(url, limit.Token);
            if (found.ImageUrl is { } image && _shrink != null) found = found with { Picture = await PictureAt(new(image), limit.Token) };
        }
        catch (Exception e) when (!stop.IsCancellationRequested && e is HttpRequestException or IOException or OperationCanceledException or UriFormatException or InvalidOperationException or NotSupportedException or RegexMatchTimeoutException or SocketException or InvalidDataException)
        {
            if (stop.IsCancellationRequested) throw;
            if (kept is { Failed: false }) return kept; // What was there before is better than nothing.
            found = new(url, Uri.TryCreate(url, UriKind.Absolute, out var u) ? Host(u) : url, Failed: true);
        }
        await Task.Run(() => { lock (_reading) { stop.ThrowIfCancellationRequested(); Keep(found); } }, CancellationToken.None);
        return found;
    }

    private async Task<byte[]?> PictureAt(Uri at, CancellationToken stop)
    {
        try
        {
            var (response, _) = await Get(at, "image/*", secure: true, stop);
            using (response)
            {
                if (response.Content.Headers.ContentLength > MaxPicture) return null;
                var image = await Read(response, MaxPicture + 1, null, stop);
                return image.Length > MaxPicture ? null : await _shrink!(image);
            }
        }
        catch (Exception) when (!stop.IsCancellationRequested) { return null; } // The words are still worth having.
        catch (OperationCanceledException) { return null; }
    }

    private string At(string url) => Path.Combine(_folder, Convert.ToHexStringLower(HMACSHA256.HashData(_key, Encoding.UTF8.GetBytes(url))[..16]) + ".preview");

    private (LinkPreview?, DateTime) Kept(string url)
    {
        try
        {
            var file = At(url);
            var data = File.ReadAllBytes(file);
            if (data.Length < Iv + Tag) return default;
            var plain = new byte[data.Length - Iv - Tag];
            using var aes = new AesGcm(_key, Tag);
            aes.Decrypt(data.AsSpan(0, Iv), data.AsSpan(Iv, plain.Length), data.AsSpan(^Tag..), plain, Encoding.UTF8.GetBytes("preview/" + Path.GetFileName(file)));
            if (JsonNode.Parse(plain) is not JsonObject o) return default;
            var p = new LinkPreview(url, (string?)o["site"] ?? "", (string?)o["title"], (string?)o["description"], null, (bool?)o["failed"] ?? false) { Picture = (string?)o["picture"] is { } s ? Convert.FromBase64String(s) : null };
            return (p, DateTime.UnixEpoch.AddMilliseconds(p.Picture != null && (int?)o["size"] != PictureSize ? 0 : (long?)o["at"] ?? 0));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or CryptographicException or JsonException or InvalidOperationException or FormatException or ArgumentException) { return default; }
    }

    private void Keep(LinkPreview p)
    {
        var o = new JsonObject { ["site"] = p.Site, ["at"] = (long)(DateTime.UtcNow - DateTime.UnixEpoch).TotalMilliseconds };
        if (p.Title != null) o["title"] = p.Title;
        if (p.Description != null) o["description"] = p.Description;
        if (p.Picture != null) (o["picture"], o["size"]) = (Convert.ToBase64String(p.Picture), PictureSize);
        if (p.Failed) o["failed"] = true;
        var plain = Encoding.UTF8.GetBytes(o.ToJsonString());
        var file = At(p.Url);
        var data = new byte[Iv + plain.Length + Tag];
        RandomNumberGenerator.Fill(data.AsSpan(0, Iv));
        using (var aes = new AesGcm(_key, Tag)) aes.Encrypt(data.AsSpan(0, Iv), plain, data.AsSpan(Iv, plain.Length), data.AsSpan(^Tag..), Encoding.UTF8.GetBytes("preview/" + Path.GetFileName(file)));
        try
        {
            Directory.CreateDirectory(_folder);
            var temp = file + "." + Guid.NewGuid().ToString("N")[..8] + ".tmp";
            File.WriteAllBytes(temp, data);
            File.Move(temp, file, overwrite: true);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* It'll be read again next time. */ }
    }

    /// <summary>Lets go of what hasn't been looked up for a long time.</summary>
    public void CleanUp()
    {
        if (!Directory.Exists(_folder)) return;
        foreach (var f in new DirectoryInfo(_folder).EnumerateFiles())
            if (f.Extension is ".preview" or ".tmp" && f.LastWriteTimeUtc < DateTime.UtcNow - (f.Extension == ".tmp" ? FailedFor : KeptFor))
                try { f.Delete(); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
    }

    /// <summary>Forgets these pages, as the note that linked to them has been locked.</summary>
    public void Forget(IEnumerable<string> urls)
    {
        lock (_reading)
            foreach (var u in urls)
            {
                if (_reading.TryGetValue(u, out var now)) now.Forgotten.Cancel();
                try { File.Delete(At(u)); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
            }
    }

    /// <summary>Forgets every page.</summary>
    public void Clear()
    {
        lock (_reading)
        {
            foreach (var (_, forgotten) in _reading.Values.ToList()) forgotten.Cancel();
            if (!Directory.Exists(_folder)) return;
            foreach (var f in Directory.GetFiles(_folder, "*.preview")) try { File.Delete(f); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        }
    }
}
