namespace Neatly.Core.Tests;

public sealed class BackupFolderTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("neatly-backups-").FullName;
    public void Dispose() => Directory.Delete(_folder, true);

    [Fact]
    public void OnlyTheNewestOfItsOwnAreKept()
    {
        string[] others = ["Neatly backup 2020-01-01 0900.neatly", "Neatly PC backup 2020-01-01 0900 (copy).neatly", "Neatly backup 2020-01-01.neatly", "holiday.jpg"];
        foreach (var o in others) File.WriteAllText(Path.Combine(_folder, o), "mine");
        for (var day = 1; day <= 10; day++) BackupFolder.Write(_folder, [(byte)day], new DateTime(2026, 12, day, 9, 5, 0));
        var files = Directory.GetFiles(_folder).Select(Path.GetFileName).ToHashSet();
        Assert.All(others, o => Assert.Contains(o, files));
        Assert.Equal(Enumerable.Range(4, 7).Select(d => $"Neatly PC backup 2026-12-{d:00} 0905.neatly"), files.Except(others).Order());
        Assert.Equal([10], File.ReadAllBytes(Path.Combine(_folder, "Neatly PC backup 2026-12-10 0905.neatly")));
    }

    [Fact]
    public void AMissingFolderIsntMadeAgain()
    {
        var gone = Path.Combine(_folder, "gone");
        Assert.Throws<DirectoryNotFoundException>(() => BackupFolder.Write(gone, [1], DateTime.Now));
        Assert.False(Directory.Exists(gone));
    }

    [Fact]
    public void TheyComeRoundOnTime()
    {
        var now = new DateTimeOffset(2026, 12, 31, 12, 0, 0, TimeSpan.Zero);
        bool Due(int days, double? hoursAgo) => BackupFolder.IsDue(days, hoursAgo is { } h ? now.AddHours(-h) : null, now);
        Assert.Equal([false, false, true, false, true, true, false, true, true], [Due(0, null), Due(0, 900), Due(1, null), Due(1, 20), Due(1, 23.5), Due(7, null), Due(7, 100), Due(7, 168), Due(1, -48)]);
    }
}
