using System.Text.Json.Nodes;
using Xunit;

namespace Neatly.Core.Tests;

public class ReminderTests
{
    [Fact]
    public void TimesMeanTheSameAsOnAndroid()
    {
        var all = JsonNode.Parse(File.ReadAllText(Path.Combine(FixtureTests.Dir, "reminders.json")))!;
        var zone = TimeZoneInfo.FindSystemTimeZoneById((string)all["zone"]!);
        var wrong = new List<string>();
        foreach (var c in all["typed"]!.AsArray())
        {
            var found = TypedTime.Parse((string)c!["text"]!, (long)c["now"]!, (bool)c["strict"]!, zone);
            var said = found == null ? "null" : new JsonArray(found.At, found.Repeat, found.Start, found.Length).ToJsonString();
            if (said != (c["found"]?.ToJsonString() ?? "null")) wrong.Add($"{c.ToJsonString()} gave {said}");
        }
        foreach (var c in all["repeats"]!.AsArray())
            if (Repeats.Next((string)c!["repeat"]!, (long)c["from"]!, (long)c["now"]!, zone) is var next && next != (long)c["next"]!) wrong.Add($"{c.ToJsonString()} gave {next}");
        Assert.True(wrong.Count == 0, $"{wrong.Count} wrong:\n" + string.Join('\n', wrong.Take(12)));
    }

    [Fact]
    public void ThisEveningIsOfferedUntilItIsTooLate()
    {
        long At(int hour) => new DateTimeOffset(2026, 12, 7, hour, 2, 0, TimeSpan.Zero).ToUnixTimeMilliseconds(); // A Monday.
        string Show(int hour) => string.Join(", ", ReminderPresets.At(At(hour), TimeZoneInfo.Utc).Select(p => $"{p.Name} {DateTimeOffset.FromUnixTimeMilliseconds(p.At):d HH:mm}"));
        Assert.Equal("In an hour 7 11:05, This evening 7 18:00, Tomorrow morning 8 09:00, Next week 14 09:00", Show(10));
        Assert.Equal("In an hour 7 20:05, Tomorrow morning 8 09:00, Next week 14 09:00", Show(19));
    }

    private sealed class Notes : IDisposable
    {
        private readonly string _folder = Path.Combine(Path.GetTempPath(), "neatly-test-" + Guid.NewGuid());
        public NoteStore Store;
        public Notes() => Store = NoteStore.Open(_folder, new NoProtection());
        public void Restart() { Store.Dispose(); Store = NoteStore.Open(_folder, new NoProtection()); }
        public Note Only => Store.Notes.Single();
        public Note Write(long? at, string repeat = "none")
        {
            var n = Store.Create(); n.Title = "Note"; Store.Save(n);
            Store.SetReminder(n, at, repeat);
            return n;
        }
        public string Due(long now) => string.Join(", ", Store.DueReminders(now).Select(d => d.At));
        public void Dispose() { Store.Dispose(); Directory.Delete(_folder, true); }
    }
    private sealed class NoProtection : IKeyProtector { public byte[] Protect(byte[] k) => k; public byte[] Unprotect(byte[] d) => d; }

    private const long Day = 86_400_000, T = 1_800_000_000_000;

    [Fact]
    public void OneGoesOffOnceEvenIfThePcWasOff()
    {
        using var s = new Notes();
        s.Write(T); s.Store.ExpectReminders(T - 5000);
        Assert.Equal("", s.Due(T - 1)); Assert.Equal(T, s.Store.NextReminder);
        s.Restart();
        Assert.Equal($"{T}", s.Due(T + Day)); Assert.Equal($"{T}", s.Due(T + Day)); // Until it's been shown.
        s.Store.WentOff(s.Only, T + Day);
        Assert.Equal("", s.Due(T + Day)); s.Restart(); Assert.Equal("", s.Due(T + 2 * Day));
        Assert.Equal(T, s.Only.ReminderAt); Assert.Null(s.Store.NextReminder); // It's overdue until it's done.
        s.Store.FinishReminder(s.Only); Assert.Null(s.Only.ReminderAt);
    }

    [Fact]
    public void OneThatRepeatsMovesOnAndSnoozingDoesNotMoveIt()
    {
        using var s = new Notes();
        s.Write(T, "daily"); s.Store.ExpectReminders(T - 5000);
        Assert.Equal($"{T}", s.Due(T + 3 * Day + 1)); // Three were missed, and one is enough.
        s.Store.WentOff(s.Only, T + 3 * Day + 1);
        var next = s.Only.ReminderAt!.Value;
        Assert.True(next > T + 3 * Day + 1 && Repeats.Reaches("daily", T, next)); Assert.Equal(next, s.Store.NextReminder);
        s.Store.FinishReminder(s.Only); Assert.Equal(next, s.Only.ReminderAt);
        s.Store.SnoozeReminder(s.Only, next - 1000); s.Restart();
        Assert.Equal($"{next - 1000}", s.Due(next - 500)); s.Store.WentOff(s.Only, next - 500);
        Assert.Equal((next, next), (s.Only.ReminderAt, s.Store.NextReminder));
        s.Store.SnoozeReminder(s.Only, next + 50); s.Store.SetReminder(s.Only, null);
        Assert.Equal("", s.Due(next + 100)); Assert.Null(s.Store.NextReminder);
    }

    [Fact]
    public void SnoozingMovesOneThatDoesNotRepeat()
    {
        using var s = new Notes();
        var n = s.Write(T); s.Store.ExpectReminders(T - 1); s.Store.WentOff(n, T);
        s.Store.SnoozeReminder(n, T + 600_000); Assert.Equal(T + 600_000, n.ReminderAt);
        Assert.Equal("", s.Due(T + 1)); Assert.Equal($"{T + 600_000}", s.Due(T + 600_000));
        s.Store.Trash(n); Assert.Equal("", s.Due(T + 600_000));
    }

    [Fact]
    public void OnesThatHadPassedBeforeTheyGotHereStayQuiet()
    {
        using var s = new Notes();
        var (once, daily) = (s.Write(T), s.Write(T, "daily"));
        Assert.Equal("", s.Due(T + 1));
        Assert.Equal(T, once.ReminderAt); Assert.True(daily.ReminderAt > T);
        s.Store.DeleteForever([daily]); s.Store.ExpectReminders(T + 1); Assert.Null(s.Store.NextReminder);
    }
}
