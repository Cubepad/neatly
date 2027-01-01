using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Neatly.Core.Tests;

public sealed class LinkPreviewTests : IDisposable
{
    private sealed class Web(Func<Uri, HttpResponseMessage> answer) : HttpMessageHandler
    {
        public readonly List<string> Asked = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage r, CancellationToken stop) { lock (Asked) Asked.Add(r.RequestUri!.AbsoluteUri); return Task.FromResult(answer(r.RequestUri!)); }
    }

    private readonly string _folder = Path.Combine(Path.GetTempPath(), "neatly-previews-" + Guid.NewGuid());
    private static readonly byte[] Key = [.. Enumerable.Range(0, 32).Select(i => (byte)i)];
    public void Dispose() { if (Directory.Exists(_folder)) Directory.Delete(_folder, true); }

    private LinkPreviews With(HttpMessageHandler? web) => new(_folder, Key, b => Task.FromResult(b), web);
    private static HttpResponseMessage Html(string html) => new() { Content = new StringContent(html, Encoding.UTF8, "text/html") };
    private static HttpResponseMessage To(string url) { var r = new HttpResponseMessage(HttpStatusCode.Found); r.Headers.Location = new(url, UriKind.RelativeOrAbsolute); return r; }

    [Theory]
    [InlineData("127.0.0.1", false)] [InlineData("10.1.2.3", false)] [InlineData("192.168.1.1", false)] [InlineData("172.20.0.1", false)] [InlineData("169.254.169.254", false)]
    [InlineData("100.100.1.1", false)] [InlineData("0.0.0.0", false)] [InlineData("224.0.0.1", false)] [InlineData("255.255.255.255", false)] [InlineData("::1", false)] [InlineData("::", false)]
    [InlineData("fe80::1", false)] [InlineData("fd12::1", false)] [InlineData("ff02::1", false)] [InlineData("::ffff:192.168.0.1", false)] [InlineData("2002:c0a8:0101::1", false)] [InlineData("64:ff9b::a00:1", false)] [InlineData("192.0.0.8", false)]
    [InlineData("93.184.216.34", true)] [InlineData("172.32.0.1", true)] [InlineData("100.128.0.1", true)] [InlineData("2606:4700::1111", true)] [InlineData("192.0.66.2", true)] [InlineData("::ffff:8.8.8.8", true)]
    public void OnlyTheInternetIsPublic(string address, bool ok) => Assert.Equal(ok, LinkPreviews.IsPublic(IPAddress.Parse(address)));

    [Fact]
    public async Task ThisPcIsNeverReached()
    {
        var server = new TcpListener(IPAddress.Loopback, 0);
        server.Start();
        try
        {
            var port = ((IPEndPoint)server.LocalEndpoint).Port;
            using var previews = With(null);
            foreach (var host in (string[])["127.0.0.1", "localhost", "[::1]", "2130706433", "0x7f.1", "localhost.", Dns.GetHostName()]) Assert.True((await previews.Find($"http://{host}:{port}/")).Failed, host);
            Assert.False(server.Pending());
        }
        finally { server.Stop(); }
    }

    [Theory]
    [InlineData("http://192.168.1.1/admin")] [InlineData("file:///C:/secret.txt")] [InlineData("http://localhost/")] [InlineData("ftp://example.com/")]
    public async Task ARedirectCantLeadInside(string inside)
    {
        var web = new Web(u => u.Host == "example.com" ? To(inside) : Html("<title>Inside</title>"));
        using var previews = With(web);
        Assert.True((await previews.Find("https://example.com/")).Failed);
        Assert.Equal(["https://example.com/"], web.Asked);
    }

    [Fact]
    public async Task APageThatKeepsRedirectingIsGivenUpOn()
    {
        var web = new Web(u => To("/" + (int.Parse(u.AbsolutePath[1..]) + 1)));
        using var previews = With(web);
        Assert.True((await previews.Find("https://example.com/0")).Failed);
        Assert.Equal(6, web.Asked.Count);
    }

    [Fact]
    public void PagesAreReadAsAndroidDoes()
    {
        var at = new Uri("https://www.example.com/a/b");
        LinkPreview P(string html) => LinkPreviews.Parse(html, "u", at);
        var full = P("""<head><meta property="og:title" content="Tom &amp; Jerry&#39;s  "><meta content='A "quoted"\n thing' name='description'><meta property=og:image content=/pic.jpg><meta property="og:site_name" content="Ex"><title>No</title>""");
        Assert.Equal(("Tom & Jerry's", "https://www.example.com/pic.jpg", "Ex"), (full.Title, full.ImageUrl, full.Site));
        Assert.StartsWith("A \"quoted\"", full.Description);
        var plain = P("<title lang=en>\n Just a\n title </title>");
        Assert.Equal(("Just a title", null, "example.com", false), (plain.Title, plain.Description, plain.Site, plain.Failed));
        Assert.True(P("<p>Nothing").Failed);
        foreach (var bad in (string[])["http://example.com/p.jpg", "file:///c:/p.jpg", "https://192.168.0.1/p.jpg", "data:image/png;base64,AA"]) Assert.Null(P($"<title>x</title><meta property='og:image' content='{bad}'>").ImageUrl);
        Assert.Equal(300, P($"<title>{new string('a', 900)}</title>").Title!.Length);
    }

    [Fact]
    public async Task WhatsFoundIsKeptSealed()
    {
        var web = new Web(u => u.AbsolutePath == "/pic.png" ? new() { Content = new ByteArrayContent([1, 2, 3]) } : Html("<title>Secret plans</title><meta property='og:image' content='/pic.png'>"));
        using (var previews = With(web))
        {
            var first = await previews.Find("https://example.com/plans");
            Assert.Equal(("Secret plans", false), (first.Title, first.Failed));
            Assert.Equal([1, 2, 3], first.Picture);
        }
        using (var previews = With(web))
        {
            var again = await previews.Find("https://example.com/plans");
            Assert.Equal("Secret plans", again.Title);
            Assert.Equal([1, 2, 3], again.Picture);
            Assert.Equal(2, web.Asked.Count);
        }
        var file = Assert.Single(Directory.GetFiles(_folder));
        Assert.DoesNotContain("example", file);
        Assert.DoesNotContain("Secret", Encoding.Latin1.GetString(File.ReadAllBytes(file)));
        // A damaged one is read again.
        File.WriteAllBytes(file, [.. File.ReadAllBytes(file)[..^1], 0]);
        using (var previews = With(web)) Assert.Equal("Secret plans", (await previews.Find("https://example.com/plans")).Title);
        Assert.Equal(4, web.Asked.Count);
    }

    [Fact]
    public async Task AFailureIsKeptSoThePageIsntAskedOverAndOver()
    {
        var web = new Web(_ => new(HttpStatusCode.NotFound));
        using var previews = With(web);
        for (var i = 0; i < 3; i++) Assert.Equal((true, "example.com"), (await previews.Find("https://www.example.com/x") is var p ? (p.Failed, p.Site) : default));
        Assert.Single(web.Asked);
    }

    [Fact]
    public async Task AHostilePageIsQuickToRead()
    {
        var web = new Web(_ => Html(string.Concat(Enumerable.Repeat("<meta a=", 60_000)) + string.Concat(Enumerable.Repeat("<title", 20_000))));
        using var previews = With(web);
        var clock = System.Diagnostics.Stopwatch.StartNew();
        await previews.Find("https://example.com/");
        Assert.InRange(clock.ElapsedMilliseconds, 0, 5000);
    }
}
