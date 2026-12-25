using System.ComponentModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;

namespace NeatlyApp;

/// <summary>How a note looks in the list.</summary>
public sealed partial class NoteRow(Note note, Func<string, Task<ImageSource?>> loadPhoto) : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public Note Note { get; } = note;

    public string Title { get; private set; } = "";
    public string Preview { get; private set; } = "";
    public string Details { get; private set; } = "";
    public Visibility HasPreview { get; private set; }
    public Visibility Pinned { get; private set; }
    public Brush? Tint { get; private set; }
    public Visibility HasPhoto => Note.Photos.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

    private ImageSource? _photo;
    private string? _photoName;
    /// <summary>The first photo. Only loaded for rows that are on screen, because nothing else asks.</summary>
    public ImageSource? Photo
    {
        get
        {
            if (Note.Photos.FirstOrDefault() is var name && name != _photoName)
            {
                (_photoName, _photo) = (name, null);
                if (name != null) _ = Load(name);
            }
            return _photo;
        }
    }

    private async Task Load(string name)
    {
        if (await loadPhoto(name) is not { } photo || name != _photoName) return;
        _photo = photo;
        PropertyChanged?.Invoke(this, new(nameof(Photo)));
    }

    /// <summary>It's arrived, so look again.</summary>
    public void ForgetPhoto() => _photoName = null;

    /// <summary>Screen readers read this out for the row.</summary>
    public override string ToString() => string.Join(", ", ((string[])[Title, Preview, Details]).Where(s => s.Length > 0));

    public void Update(NoteStore store, bool dark)
    {
        static string Line(string s) => s.ReplaceLineEndings(" ").Trim();
        var items = Note.Items;
        var body = Note.IsChecklist
            ? string.Join(", ", items.Where(i => !i.Checked && i.Text.Length > 0).Select(i => i.Text).Take(8))
            : RichText.Strip(Note.Content.Length > 300 ? Note.Content[..300] : Note.Content);
        Title = Note.Title.Trim().Length > 0 ? Line(Note.Title) : body.Trim().Length > 0 ? Line(body.TrimStart().Split('\n')[0]) : Note.Photos.Count > 0 ? (Note.Photos.Count == 1 ? "Photo" : $"{Note.Photos.Count} photos") : Note.IsChecklist ? "New checklist" : "New note";
        Preview = Note.Title.Trim().Length > 0 || Note.IsChecklist ? Line(body) : Line(string.Join(' ', body.TrimStart().Split('\n').Skip(1)));
        List<string> details = [Note.IsTrashed && Note.TrashedAt is { } at ? "Deleted " + Times.Relative(at) : Times.Relative(Note.UpdatedAt)];
        if (Note.IsChecklist && items.Count(i => i.Text.Length > 0) is > 0 and var all) details.Add($"{items.Count(i => i.Checked && i.Text.Length > 0)} of {all} done");
        details.AddRange(Note.LabelIds.Select(l => store.LabelById(l)?.Name).OfType<string>());
        Details = string.Join("  ·  ", details);
        HasPreview = Preview.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        Pinned = Note.IsPinned ? Visibility.Visible : Visibility.Collapsed;
        Tint = Palette.Brush(Note.Color, dark);
        PropertyChanged?.Invoke(this, new(null));
    }
}

internal static class Times
{
    /// <summary>The same wording as relativeTime on Android.</summary>
    public static string Relative(long ms)
    {
        var time = DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(ms, 0, 253_402_300_799_999)).LocalDateTime; var now = DateTime.Now; var ago = now - time;
        return ago < TimeSpan.FromMinutes(1) ? "just now"
            : ago < TimeSpan.FromHours(1) ? $"{(int)ago.TotalMinutes} min ago"
            : time.Date == now.Date ? $"today at {time:t}"
            : time.Date == now.Date.AddDays(-1) ? $"yesterday at {time:t}"
            : ago < TimeSpan.FromDays(6) ? $"{time:dddd}"
            : time.Year == now.Year ? $"{time:MMM d}" : $"{time:MMM d, yyyy}";
    }
}
