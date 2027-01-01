using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.UI.Xaml;
using Neatly.Core;

namespace NeatlyApp;

internal enum CardLayout { Two, One, Fill }

/// <summary>What people can choose on the Settings page. Kept on this PC, like Android's settings are on the phone.</summary>
internal sealed class Settings(Preferences prefs)
{
    public const int LeastShare = 300, MostShare = 750;
    public static readonly int[] TrashChoices = [7, 14, 30, 60];

    private void Set(string key, int value) { prefs[key] = value; prefs.Save(); }

    public ElementTheme Mode { get => (ElementTheme)Math.Clamp(prefs["theme"], 0, 2); set => Set("theme", (int)value); }
    public ColourTheme Colours { get => MyThemes.FirstOrDefault(t => t.Key == prefs.Text("palette")) ?? Themes.Find(prefs.Text("palette")); set { prefs.SetText("palette", value.Key); prefs.Save(); } }
    /// <summary>Themes made here, from a hue and how strong it is.</summary>
    public IReadOnlyList<ColourTheme> MyThemes
    {
        get
        {
            try
            {
                return [.. (JsonNode.Parse(prefs.Text("themes") ?? "[]") as JsonArray ?? []).OfType<JsonObject>()
                    .Select(t => new ColourTheme((string?)t["key"] ?? "", (string?)t["name"] ?? "", Math.Clamp((double?)t["hue"] ?? 0, 0, 360), Math.Clamp((double?)t["chroma"] ?? 0, 0, 0.2)))
                    .Where(t => t.Key.StartsWith("my-") && t.Name.Length > 0)];
            }
            catch (Exception e) when (e is JsonException or InvalidOperationException or FormatException) { return []; }
        }
        set
        {
            var all = new JsonArray();
            foreach (var t in value) all.Add((JsonNode)new JsonObject { ["key"] = t.Key, ["name"] = t.Name, ["hue"] = t.Hue, ["chroma"] = t.Chroma });
            prefs.SetText("themes", value.Count > 0 ? all.ToJsonString() : null);
            prefs.Save();
        }
    }

    public bool PureBlack { get => prefs["black"] == 1; set => Set("black", value ? 1 : 0); }

    public CardLayout Cards { get => (CardLayout)Math.Clamp(prefs["cards"], 0, 2); set => Set("cards", (int)value); }
    public int PreviewLines { get => Math.Clamp(prefs.Number("previewLines", 5), 2, 14); set => Set("previewLines", value); }
    /// <summary>The open note sits beside the list, rather than taking its place.</summary>
    public bool NoteBeside { get => prefs["hideNote"] != 1; set => Set("hideNote", value ? 0 : 1); }
    /// <summary>How much of the space the open note takes, in thousandths.</summary>
    public int NoteShare { get => Math.Clamp(prefs.Number("noteShare", 500), LeastShare, MostShare); set => prefs["noteShare"] = Math.Clamp(value, LeastShare, MostShare); }
    public string UserName { get => prefs.Text("userName") ?? ""; set { prefs.SetText("userName", value.Trim().Length > 0 ? value.Trim() : null); prefs.Save(); } }

    /// <summary>In hundredths.</summary>
    public int TextSize { get => Math.Clamp(prefs.Number("textSize", 100), 85, 135); set => Set("textSize", value); }
    public bool StartWithChecklist { get => prefs["startChecklist"] == 1; set => Set("startChecklist", value ? 1 : 0); }
    public string NoteColour { get => Palette.Colors.Any(c => c.Key == prefs.Text("noteColor")) ? prefs.Text("noteColor")! : "default"; set { prefs.SetText("noteColor", value); prefs.Save(); } }

    /// <summary>Whether a reminder's notification says what's in the note. Windows keeps notifications without locking them.</summary>
    public bool RemindersShowText { get => prefs["hideReminderText"] != 1; set => Set("hideReminderText", value ? 0 : 1); }

    public int TrashDays { get => TrashChoices.Contains(prefs["trashDays"]) ? prefs["trashDays"] : NoteStore.NormalTrashDays; set => Set("trashDays", value); }

    /// <summary>Whether notes show cards for the pages they link to.</summary>
    public bool LinkPreviews { get => prefs["linkPreviews"] != 2; set => Set("linkPreviews", value ? 1 : 2); }

    /// <summary>Which of <see cref="NeatlyApp.QuickKey.Choices"/> opens a quick note, or null for none.</summary>
    public int? QuickKey { get => prefs["quickKey"] switch { 0 => NeatlyApp.QuickKey.Usual, 99 => null, var n => Math.Clamp(n - 1, 0, NeatlyApp.QuickKey.Choices.Length - 1) }; set => Set("quickKey", value is { } v ? v + 1 : 99); }

    // Automatic backups.
    public static readonly int[] BackupChoices = [0, 1, 7];
    /// <summary>In days. 0 is never.</summary>
    public int BackupEvery { get => BackupChoices.Contains(prefs["backupEvery"]) ? prefs["backupEvery"] : 0; set => Set("backupEvery", value); }
    public string? BackupTo { get => prefs.Text("backupTo"); set => SetText("backupTo", value); }
    public DateTimeOffset? BackedUpAt { get => long.TryParse(prefs.Text("backedUpAt"), out var at) && at is > 0 and < 253402300799999 ? DateTimeOffset.FromUnixTimeMilliseconds(at) : null; set => SetText("backedUpAt", value?.ToUnixTimeMilliseconds().ToString()); }
    public string? BackupProblem { get => prefs.Text("backupProblem"); set => SetText("backupProblem", value); }
    /// <summary>It's kept so that backups can make themselves, and Windows only opens it for this account.</summary>
    public bool HasBackupPassword => prefs.Text("backupPassword") != null;
    public void SetBackupPassword(string password) => SetText("backupPassword", Convert.ToBase64String(new WindowsKeyProtector().Protect(Encoding.UTF8.GetBytes(password))));
    public string BackupPassword()
    {
        try { return Encoding.UTF8.GetString(new WindowsKeyProtector().Unprotect(Convert.FromBase64String(prefs.Text("backupPassword") ?? ""))) is { Length: > 0 } p ? p : throw new CryptographicException(); }
        catch (FormatException) { throw new CryptographicException(); }
    }

    private void SetText(string key, string? value) { prefs.SetText(key, value); prefs.Save(); }

    public void Save() => prefs.Save();
}
