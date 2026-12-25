using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Neatly.Core.Tests;

/// <summary>Compares this app with fixtures recorded from the Android app (see SharedFixturesTest.kt).</summary>
public class FixtureTests
{
    private const string Password = "sample-påssword"; // protects sample data only

    internal static string Dir
    {
        get
        {
            var d = new DirectoryInfo(AppContext.BaseDirectory);
            while (d != null && !File.Exists(Path.Combine(d.FullName, "fixtures", "backup.json"))) d = d.Parent;
            return Path.Combine(d!.FullName, "fixtures");
        }
    }

    private static byte[] PlainBackup => Encoding.UTF8.GetBytes(File.ReadAllText(Path.Combine(Dir, "backup.json")).Replace("\r\n", "\n"));

    public static TheoryData<int> Cases()
    {
        var data = new TheoryData<int>();
        for (var i = 0; i < All.Length; i++) data.Add(i);
        return data;
    }

    private static readonly JsonElement[] All =
        JsonDocument.Parse(File.ReadAllText(Path.Combine(Dir, "richtext.json"))).RootElement.EnumerateArray().ToArray();

    private static TextValue? Value(JsonElement e) =>
        e.ValueKind == JsonValueKind.Null ? null : new(e[0].GetString()!, e[1].GetInt32(), e[2].GetInt32());

    [Theory, MemberData(nameof(Cases))]
    public void MatchesAndroid(int index)
    {
        var c = All[index];
        var text = c.GetProperty("text").GetString()!;
        Assert.Equal(c.GetProperty("strip").GetString(), RichText.Strip(text));
        Assert.Equal(c.GetProperty("links").EnumerateArray().Select(l => l.GetString()!), RichText.Links(text));

        var p = RichText.Parse(text);
        var shown = new int[text.Length + 1];
        for (var i = 0; i < text.Length; i++) shown[i + 1] = shown[i] + (p.Hidden[i] ? 0 : 1);
        var spans = p.Spans.Select(s => (Start: shown[s.Start], End: shown[s.End], Name: (s.Fmt == Fmt.Numbered ? Fmt.Bullet : s.Fmt).ToString()))
            .Where(s => s.End > s.Start).Order();
        var expected = c.GetProperty("spans").EnumerateArray().Select(s => (s[0].GetInt32(), s[1].GetInt32(), s[2].GetString()!)).Order();
        Assert.Equal(expected, spans);

        for (var pos = 0; pos <= text.Length; pos++)
        {
            Assert.Equal(c.GetProperty("active")[pos].EnumerateArray().Select(f => f.GetString()!),
                RichText.ActiveAt(new(text, pos)).Select(f => f.ToString()).Order(StringComparer.Ordinal));
            var pair = RichText.EmptyPairAt(new(text, pos));
            Assert.Equal(c.GetProperty("pairs")[pos].EnumerateArray().Select(n => n.GetInt32()), pair is { } r ? [r.Open, r.Close] : []);
            Assert.Equal(Value(c.GetProperty("enter")[pos]), RichText.ContinueList(new(text.Insert(pos, "\n"), pos + 1)));
        }

        foreach (var t in c.GetProperty("toggles").EnumerateArray())
        {
            var fmt = Enum.Parse<Fmt>(t[2].GetString()!);
            var v = new TextValue(text, t[0].GetInt32(), t[1].GetInt32());
            Assert.Equal(Value(t[3]), fmt <= Fmt.Code ? RichText.ToggleInline(v, fmt) : RichText.ToggleLine(v, fmt));
        }
    }

    [Theory, InlineData("backup-android.neatly"), InlineData("backup-windows.neatly")]
    public void OpensEncryptedBackups(string name)
    {
        var path = Path.Combine(Dir, name);
        if (name == "backup-windows.neatly" && !File.Exists(path)) File.WriteAllBytes(path, BackupCrypto.Encrypt(PlainBackup, Password));
        var data = File.ReadAllBytes(path);
        Assert.Equal(PlainBackup, BackupCrypto.Decrypt(data, Password));
        Assert.Throws<BackupCrypto.WrongPasswordException>(() => BackupCrypto.Decrypt(data, "wrong"));
        data[20] ^= 1;
        Assert.Throws<BackupCrypto.WrongPasswordException>(() => BackupCrypto.Decrypt(data, Password));
    }

    [Fact]
    public void SavingUntouchedChangesNothing()
    {
        var backup = Backup.Load(PlainBackup);
        foreach (var n in backup.Notes) { n.Title = n.Title; n.Content = n.Content; }
        Assert.True(JsonNode.DeepEquals(JsonNode.Parse(PlainBackup), JsonNode.Parse(backup.Save())));
        Assert.Contains("12345678901234567890", Encoding.UTF8.GetString(backup.Save()));
    }

    [Fact]
    public void EditingChangesOnlyThatField()
    {
        var backup = Backup.Load(PlainBackup);
        backup.Notes[0].Content += "\nNew line";
        backup.Notes[1].Items[2].Checked = true;
        var expected = JsonNode.Parse(PlainBackup)!;
        var saved = JsonNode.Parse(Backup.Load(backup.Save("pw"), "pw").Save())!;
        expected["notes"]![0]!["content"] = expected["notes"]![0]!["content"]!.GetValue<string>() + "\nNew line";
        expected["notes"]![1]!["items"]![2]!["checked"] = true;
        foreach (var i in (int[])[0, 1])
        {
            Assert.True(saved["notes"]![i]!["updatedAt"]!.GetValue<long>() > 0);
            expected["notes"]![i]!["updatedAt"] = saved["notes"]![i]!["updatedAt"]!.DeepClone();
        }
        Assert.True(JsonNode.DeepEquals(expected, saved));
    }

    [Theory]
    [InlineData("a\r\nb\r\nc", "a\nb\nc", "a\r\nb\r\nc")]
    [InlineData("a\r\nb\r\nc", "a\nbX\nc", "a\r\nbX\r\nc")]
    [InlineData("a\r\nb\r\nc", "a\nb\nc!", "a\r\nb\r\nc!")]
    [InlineData("a\r\nb\r\nc", "ab\nc", "ab\r\nc")]
    [InlineData("a\rb\n\r\nc", "Xa\nb\n\nc", "Xa\rb\n\r\nc")]
    [InlineData("a\r\nb", "", "")]
    [InlineData("a\nb", "a\n\nb", "a\n\nb")]
    public void SpliceKeepsOriginalLineEndings(string original, string edited, string expected)
    {
        var result = LineEndings.Splice(original, edited);
        Assert.Equal(expected, result);
        Assert.Equal(edited, LineEndings.Normalize(result));
    }
}
