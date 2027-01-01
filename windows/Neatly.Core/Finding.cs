using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Neatly.Core;

public enum SearchScope { Everywhere, Archive, Trash }
public enum NoteType { All, Notes, Lists, Photos }

/// <summary>What a search is narrowed to. The same choices as on Android.</summary>
public sealed record SearchFilters
{
    /// <summary>Everywhere is all notes and the archive, but not the trash.</summary>
    public SearchScope Scope { get; init; }
    public NoteType Type { get; init; }
    /// <summary>Notes with any of these labels, or any at all if there are none.</summary>
    public IReadOnlySet<string> Labels { get; init; } = new HashSet<string>();
    public IReadOnlySet<string> Colors { get; init; } = new HashSet<string>();
    public bool Pinned { get; init; }
    public bool Reminders { get; init; }
    public bool Links { get; init; }

    /// <summary>How many kinds of filter are on.</summary>
    public int Count => (Scope != SearchScope.Everywhere ? 1 : 0) + (Type != NoteType.All ? 1 : 0) + (Labels.Count > 0 ? 1 : 0) + (Colors.Count > 0 ? 1 : 0) + (Pinned ? 1 : 0) + (Reminders ? 1 : 0) + (Links ? 1 : 0);
    public bool IsActive => Count > 0;

    public bool Allow(Note n) =>
        Scope switch { SearchScope.Archive => n.IsArchived && !n.IsTrashed, SearchScope.Trash => n.IsTrashed, _ => !n.IsTrashed }
        && IsType(n, Type)
        && (Labels.Count == 0 || n.LabelIds.Any(Labels.Contains))
        && (Colors.Count == 0 || Colors.Contains(n.Color))
        && (!Pinned || n.IsPinned) && (!Reminders || n.ReminderAt != null) && (!Links || RichText.Links(n.Content).Count > 0);

    public static bool IsType(Note n, NoteType type) => type switch { NoteType.Notes => !n.IsChecklist, NoteType.Lists => n.IsChecklist, NoteType.Photos => n.Photos.Count > 0, _ => true };
}

/// <summary>Finding words inside one note.</summary>
public static class Finding
{
    private const int Most = 999;

    /// <summary>Where <paramref name="query"/> starts each time it's in the text, ignoring capitals.</summary>
    public static List<int> Matches(string text, string query)
    {
        var found = new List<int>();
        if (query.Length == 0) return found;
        for (var i = text.IndexOf(query, StringComparison.OrdinalIgnoreCase); i >= 0 && found.Count < Most; i = text.IndexOf(query, i + query.Length, StringComparison.OrdinalIgnoreCase)) found.Add(i);
        return found;
    }

    public static string ReplaceAll(string text, IReadOnlyList<int> matches, int length, string with)
    {
        var sb = new System.Text.StringBuilder(text);
        for (var i = matches.Count - 1; i >= 0; i--) sb.Remove(matches[i], length).Insert(matches[i], with);
        return sb.ToString();
    }
}

/// <summary>Links from one note to another, written [[Its title]]. This mirrors the same part of RichText.kt.</summary>
public static class NoteLinks
{
    private const int LongestTyped = 60;

    /// <summary>Titles of the notes this text links to.</summary>
    public static List<string> In(string text) => [.. RichText.NoteLink.Matches(text).Select(m => m.Groups[1].Value.Trim()).Distinct()];

    /// <summary>While typing a link: where its "[[" is and what's been typed after that, if the cursor is in an unfinished link on this line.</summary>
    public static (int Open, string Typed)? QueryAt(TextValue v)
    {
        if (!v.Collapsed) return null;
        var (t, pos) = (v.Text, v.Start);
        var open = RichText.LastStart(t, "[[", pos - 2);
        if (open < RichText.LineStart(t, pos)) return null;
        var typed = t[(open + 2)..pos];
        if (typed.Contains("]]") || typed.Contains('[') || typed.Length > LongestTyped) return null;
        // In a finished link, the title is TitleAt's job.
        var line = t[pos..].Split('\n')[0];
        var close = line.IndexOf("]]", StringComparison.Ordinal);
        return close > 0 && !line[..close].Contains("[[") ? null : (open, typed);
    }

    /// <summary>The finished link the cursor is in.</summary>
    public static (int Start, int End, string Title)? TitleAt(TextValue v) => !v.Collapsed ? null :
        RichText.NoteLink.Matches(v.Text).Where(m => v.Start > m.Index && v.Start < m.Index + m.Length).Select(m => ((int, int, string)?)(m.Index, m.Index + m.Length, m.Groups[1].Value.Trim())).FirstOrDefault();

    /// <summary>Replaces the half-typed link at the cursor with a finished one.</summary>
    public static TextValue Complete(TextValue v, string title)
    {
        if (QueryAt(v) is not { } q) return v;
        var end = string.CompareOrdinal(v.Text, v.Start, "]]", 0, 2) == 0 ? v.Start + 2 : v.Start;
        var link = $"[[{title}]]";
        return new(v.Text[..q.Open] + link + v.Text[end..], q.Open + link.Length);
    }

    /// <summary>Starts a link at the cursor, or makes one of the selected words.</summary>
    public static TextValue Start(TextValue v)
    {
        var selected = v.Text[v.Min..v.Max];
        if (string.IsNullOrWhiteSpace(selected) || selected.Contains('\n')) return new(v.Text[..v.Min] + "[[]]" + v.Text[v.Max..], v.Min + 2);
        var link = $"[[{selected.Trim()}]]";
        return new(v.Text[..v.Min] + link + v.Text[v.Max..], v.Min + link.Length);
    }

    /// <summary>Whether a note can be linked to by this title: brackets and line breaks would end the link early.</summary>
    public static bool Fits(string title) => title.Trim() is { Length: > 0 and <= 200 } t && t.AsSpan().IndexOfAny("[]\n\r") < 0;
}

/// <summary>A starting point for a new note: one of Neatly's or one of your own.</summary>
public sealed class Template
{
    private readonly Func<JsonObject> _note;
    private Template(string name, string blurb, string color, string title, string content) : this(null, name, blurb, () => new() { ["title"] = Dated(title), ["content"] = content, ["color"] = color }) { }
    private Template(string name, string blurb, string color, string title, string[] items) : this(null, name, blurb, () => new() { ["title"] = title, ["color"] = color, ["isChecklist"] = true, ["items"] = new JsonArray([.. items.Select(i => new JsonObject { ["text"] = i })]) }) { }
    internal Template(string? id, string name, string blurb, Func<JsonObject> note) => (Id, Name, Blurb, _note) = (id, name, blurb, note);

    /// <summary>Null for the ones that come with Neatly.</summary>
    public string? Id { get; }
    public string Name { get; }
    public string Blurb { get; }
    public string Color => Note.Str(_note(), "color") is { Length: > 0 } c ? c : "default";
    public bool IsChecklist => Note.Bool(_note(), "isChecklist");
    internal JsonObject Json => _note();

    private static string Dated(string title) => title.Replace("{day}", $"{DateTime.Now:dddd, d MMMM}").Replace("{date}", $"{DateTime.Now:MMM d}");

    /// <summary>The same as on Android, word for word.</summary>
    public static IReadOnlyList<Template> BuiltIn { get; } =
    [
        new("Daily journal", "Gratitude, highlights, tomorrow", "butter", "{day}", "## Grateful for\n- \n\n## Today's highlight\n\n\n## On my mind\n\n\n## Tomorrow I will\n- "),
        new("Meeting notes", "Agenda, notes, action items", "sky", "Meeting \u00B7 {date}", "**Attendees:** \n\n## Agenda\n1. \n\n## Notes\n\n\n## Action items\n- "),
        new("Shopping list", "Tick things off as you go", "mint", "Shopping", ["Fruit & veg", "Bread", "Milk", ""]),
        new("Today's to\u2011dos", "Three things that matter", "lavender", "Today", ["Most important thing", "Second thing", "Something small", ""]),
        new("Recipe", "Ingredients and method", "peach", "New recipe", "**Serves:**  \u00B7  **Time:** \n\n## Ingredients\n- \n\n## Method\n1. \n\n> Notes & tweaks"),
        new("Packing list", "Never forget a charger again", "orchid", "Packing", ["Passport / ID", "Phone charger", "Toiletries", "Clothes", "Headphones", ""]),
        new("Idea", "Capture it before it's gone", "grape", "", "# Big idea\n\n**Why it matters:** \n\n**First step:** "),
        new("Book notes", "Quotes and takeaways", "rose", "Book title", "**Author:** \n\n## Key ideas\n- \n\n## Favourite quotes\n> \n\n## Rating\n\u2605\u2605\u2605\u2605\u2606"),
    ];
}

/// <summary>The icons a label can have. The same on Android; each app draws its own.</summary>
public static class LabelIcons
{
    public const string Default = "label";
    public static IReadOnlyList<string> All { get; } =
    [
        Default, "star", "heart", "flag", "home", "work", "school", "book",
        "idea", "person", "people", "money", "shopping", "food", "coffee", "travel",
        "car", "calendar", "fitness", "health", "music", "film", "camera", "game",
        "code", "tools", "nature", "pet", "globe", "key",
    ];
}
