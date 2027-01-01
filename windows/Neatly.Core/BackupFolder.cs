using System.Globalization;
using System.Text.RegularExpressions;

namespace Neatly.Core;

/// <summary>
/// The automatic backups in a folder: a new file each time, keeping the newest few. Only files with exactly the name
/// it gives them are ever removed, so the phone's backups and anything else there are left alone.
/// </summary>
public static partial class BackupFolder
{
    public const int Keep = 7;

    [GeneratedRegex(@"\ANeatly PC backup \d{4}-\d\d-\d\d \d{4}\.neatly\z", RegexOptions.IgnoreCase)]
    private static partial Regex Ours();

    public static string NameAt(DateTime at) => "Neatly PC backup " + at.ToString("yyyy-MM-dd HHmm", CultureInfo.InvariantCulture) + ".neatly";

    /// <summary>Whether it's time for another. A clock that was set ahead doesn't put them off.</summary>
    public static bool IsDue(int everyDays, DateTimeOffset? last, DateTimeOffset now) =>
        everyDays > 0 && (last is not { } at || at > now.AddMinutes(5) || now - at >= TimeSpan.FromDays(everyDays) - TimeSpan.FromHours(1));

    /// <summary>Writes a backup, then removes the oldest beyond <see cref="Keep"/>. Returns the file.</summary>
    public static string Write(string folder, byte[] backup, DateTime at)
    {
        // A folder that has gone, such as on a drive that isn't plugged in, is a problem to report and not one to make again.
        if (!Directory.Exists(folder)) throw new DirectoryNotFoundException("The backup folder isn't there");
        var file = Path.Combine(folder, NameAt(at));
        var temp = file + ".tmp";
        try { File.WriteAllBytes(temp, backup); File.Move(temp, file, overwrite: true); }
        catch { try { File.Delete(temp); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { } throw; }
        foreach (var old in Directory.EnumerateFiles(folder).Where(f => Ours().IsMatch(Path.GetFileName(f))).OrderByDescending(f => Path.GetFileName(f), StringComparer.OrdinalIgnoreCase).Skip(Keep).ToList())
            try { File.Delete(old); } catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* Next time. */ }
        return file;
    }
}
