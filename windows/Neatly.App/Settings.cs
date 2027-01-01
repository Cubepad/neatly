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
    public ColourTheme Colours { get => Themes.Find(prefs.Text("palette")); set { prefs.SetText("palette", value.Key); prefs.Save(); } }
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

    public void Save() => prefs.Save();
}
