using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Neatly.Core;

/// <summary>Formatting a note's text can carry.</summary>
public enum Fmt
{
    Bold, Italic, Underline, Strike, Highlight, Code,
    Heading, Subheading, Bullet, Numbered, Quote, Link,
    /// <summary>A link to another note: [[Its title]].</summary>
    NoteLink,
}

/// <summary>Formatting covering [Start, End) of the text.</summary>
public readonly record struct Span(int Start, int End, Fmt Fmt);

/// <summary>Text plus a selection, like Compose's TextFieldValue.</summary>
public readonly record struct TextValue(string Text, int Start, int End)
{
    public TextValue(string text, int caret) : this(text, caret, caret) { }
    public bool Collapsed => Start == End;
    public int Min => Math.Min(Start, End);
    public int Max => Math.Max(Start, End);
}

public sealed record Parsed(IReadOnlyList<Span> Spans, bool[] Hidden, IReadOnlyDictionary<int, char> Swaps);

/// <summary>
/// Neatly's lightweight markdown. This mirrors RichText.kt in the Android app and must behave the
/// same: fixtures/richtext.json holds the Android app's own results, and the tests compare to them.
/// Offsets are UTF-16 positions, as in Kotlin.
/// </summary>
public static class RichText
{
    private const RegexOptions Options = RegexOptions.CultureInvariant;

    private static readonly (Fmt Fmt, Regex Regex)[] Inline =
    [
        (Fmt.Bold, new(@"\*\*([^\n]+?)\*\*", Options)),
        (Fmt.Underline, new(@"__([^\n]+?)__", Options)),
        (Fmt.Strike, new(@"~~([^\n]+?)~~", Options)),
        (Fmt.Highlight, new(@"==([^\n]+?)==", Options)),
        (Fmt.Italic, new(@"(?<!\*)\*(?![*\s])([^\n]+?)(?<!\*)\*(?!\*)", Options)),
        (Fmt.Code, new(@"`([^`\n]+)`", Options)),
    ];

    private static readonly Regex Link = new(
        @"(?:https?://[^\s)<>\]]+|(?<![@\w.\-/])(?:www\.)?(?:[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?\.)+" +
        "(?:com|org|net|edu|gov|io|dev|app|co|ai|me|info|biz|xyz|uk|us|ca|au|nz|ie|de|fr|es|it|nl|be|ch|at|se|no|dk|fi|pl|pt|jp|kr|cn|in|br|mx|eu|tv|fm|gg|ly|so|sh|to|page|site|blog|news|shop|store|tech|online|cloud|design|wiki|link|live|art|studio)" +
        @"(?![a-z0-9\-@])(?::\d{2,5})?(?:/[^\s)<>\]]*)?)",
        Options | RegexOptions.IgnoreCase);

    internal static readonly Regex NoteLink = new(@"\[\[([^\[\]\n]{1,200})\]\]", Options);
    private static readonly Regex Numbered = new(@"^(\d{1,3})\. ", Options);

    public static string Marker(Fmt fmt) => fmt switch
    {
        Fmt.Bold => "**", Fmt.Italic => "*", Fmt.Underline => "__", Fmt.Strike => "~~",
        Fmt.Highlight => "==", Fmt.Code => "`", Fmt.Heading => "# ", Fmt.Subheading => "## ",
        Fmt.Bullet => "- ", Fmt.Numbered => "1. ", Fmt.Quote => "> ", _ => "",
    };

    private static bool Starts(string s, string prefix) => s.StartsWith(prefix, StringComparison.Ordinal);

    public static Parsed Parse(string text)
    {
        var spans = new List<Span>();
        var hidden = new bool[text.Length];
        var swaps = new Dictionary<int, char>();
        void Hide(int from, int to) { for (var i = from; i < to; i++) hidden[i] = true; }

        var start = 0;
        foreach (var line in text.Split('\n'))
        {
            var end = start + line.Length;
            if (Starts(line, "## ")) { spans.Add(new(start, end, Fmt.Subheading)); Hide(start, start + 3); }
            else if (Starts(line, "# ")) { spans.Add(new(start, end, Fmt.Heading)); Hide(start, start + 2); }
            else if (Starts(line, "- ") || Starts(line, "* ")) { spans.Add(new(start, start + 1, Fmt.Bullet)); swaps[start] = '•'; }
            else if (Starts(line, "> ")) { spans.Add(new(start, end, Fmt.Quote)); swaps[start] = '▍'; }
            else if (Numbered.Match(line) is { Success: true } m) spans.Add(new(start, start + m.Length - 1, Fmt.Numbered));
            start = end + 1;
        }

        // Italic is matched with bold markers blanked out, so bold inside italic works.
        var masked = text;
        foreach (var (fmt, regex) in Inline)
        {
            var boldMarkers = new List<(int From, int To)>();
            foreach (Match m in regex.Matches(fmt == Fmt.Italic ? masked : text))
            {
                var inner = m.Groups[1];
                var innerEnd = inner.Index + inner.Length;
                spans.Add(new(inner.Index, innerEnd, fmt));
                Hide(m.Index, inner.Index);
                Hide(innerEnd, m.Index + m.Length);
                if (fmt == Fmt.Bold) { boldMarkers.Add((m.Index, inner.Index)); boldMarkers.Add((innerEnd, m.Index + m.Length)); }
            }
            if (fmt == Fmt.Bold && boldMarkers.Count > 0)
            {
                var chars = text.ToCharArray();
                foreach (var (from, to) in boldMarkers) Array.Fill(chars, '\0', from, to - from);
                masked = new string(chars);
            }
        }
        foreach (var (from, to, _) in LinkSpans(text)) spans.Add(new(from, to, Fmt.Link));
        foreach (Match m in NoteLink.Matches(text))
        {
            var inner = m.Groups[1];
            spans.Add(new(inner.Index, inner.Index + inner.Length, Fmt.NoteLink));
            Hide(m.Index, inner.Index);
            Hide(inner.Index + inner.Length, m.Index + m.Length);
        }
        return new(spans, hidden, swaps);
    }

    /// <summary>Plain text with all markers removed.</summary>
    public static string Strip(string text)
    {
        var p = Parse(text);
        var sb = new StringBuilder(text.Length);
        for (var i = 0; i < text.Length; i++)
            if (!p.Hidden[i]) sb.Append(p.Swaps.TryGetValue(i, out var swap) ? swap : text[i]);
        return sb.ToString();
    }

    public static List<string> Links(string text) => LinkSpans(text).Select(l => l.Url).Distinct().ToList();

    public static IEnumerable<(int Start, int End, string Url)> LinkSpans(string text)
    {
        foreach (Match m in Link.Matches(text))
        {
            var raw = m.Value.TrimEnd('.', ',', '!', '?', ';', ':', '\'', '"');
            if (raw.Length == 0) continue;
            var hasScheme = raw.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || raw.StartsWith("https://", StringComparison.OrdinalIgnoreCase);
            yield return (m.Index, m.Index + raw.Length, hasScheme ? raw : "https://" + raw);
        }
    }

    internal static int LineStart(string t, int pos) => pos == 0 ? 0 : t.LastIndexOf('\n', pos - 1) + 1;

    /// <summary>Last match of <paramref name="m"/> beginning at or before <paramref name="from"/> (Kotlin's lastIndexOf).</summary>
    internal static int LastStart(string t, string m, int from)
    {
        for (var i = Math.Min(from, t.Length - m.Length); i >= 0; i--)
            if (string.CompareOrdinal(t, i, m, 0, m.Length) == 0) return i;
        return -1;
    }

    /// <summary>Which formats are active at the cursor, so the toolbar can light up.</summary>
    public static HashSet<Fmt> ActiveAt(TextValue v)
    {
        var active = Parse(v.Text).Spans
            .Where(s => v.Collapsed ? v.Min >= s.Start && v.Min <= s.End : v.Min >= s.Start && v.Max <= s.End)
            .Select(s => s.Fmt).ToHashSet();
        var start = LineStart(v.Text, v.Min);
        var end = v.Text.IndexOf('\n', start);
        var line = end < 0 ? v.Text[start..] : v.Text[start..end];
        foreach (var fmt in (Fmt[])[Fmt.Bullet, Fmt.Numbered, Fmt.Quote, Fmt.Heading, Fmt.Subheading])
            if (HasPrefix(line, fmt)) active.Add(fmt);
        return active;
    }

    /// <summary>The start of each half of an empty marker pair around the cursor, e.g. "**|**", or null.</summary>
    public static (int Open, int Close, int Length)? EmptyPairAt(TextValue v)
    {
        if (!v.Collapsed) return null;
        var t = v.Text; var pos = v.Start;
        var lineStart = LineStart(t, pos);
        foreach (var f in (Fmt[])[Fmt.Bold, Fmt.Underline, Fmt.Strike, Fmt.Highlight, Fmt.Code, Fmt.Italic])
        {
            var m = Marker(f);
            if (string.CompareOrdinal(t, pos, m, 0, m.Length) != 0) continue;
            if (f == Fmt.Italic && pos + 1 < t.Length && t[pos + 1] == '*') continue;
            var idx = LastStart(t, m, pos - m.Length);
            if (f == Fmt.Italic)
                while (idx >= lineStart && ((idx > 0 && t[idx - 1] == '*') || (idx + 1 < pos && t[idx + 1] == '*')))
                    idx = LastStart(t, m, idx - 1);
            if (idx < lineStart || idx + m.Length > pos) continue;
            return (idx, pos, m.Length);
        }
        return null;
    }

    /// <summary>Wraps / unwraps the selection with an inline marker.</summary>
    public static TextValue ToggleInline(TextValue v, Fmt fmt)
    {
        var m = Marker(fmt); var t = v.Text; var s = v.Min; var e = v.Max;
        var before = t[..s]; var sel = t[s..e]; var after = t[e..];
        if (before.EndsWith(m, StringComparison.Ordinal) && Starts(after, m))
            return new(before[..^m.Length] + sel + after[m.Length..], s - m.Length, e - m.Length);
        if (sel.Length >= m.Length * 2 && Starts(sel, m) && sel.EndsWith(m, StringComparison.Ordinal))
        {
            var inner = sel[m.Length..^m.Length];
            return new(before + inner + after, s, s + inner.Length);
        }
        if (s == e) return new(before + m + m + after, s + m.Length);
        var trimmed = sel.TrimEnd();
        return new(before + m + trimmed + m + sel[trimmed.Length..] + after, s + m.Length, s + m.Length + trimmed.Length);
    }

    private static bool HasPrefix(string line, Fmt fmt) => fmt switch
    {
        Fmt.Bullet => Starts(line, "- ") || Starts(line, "* "),
        Fmt.Numbered => Numbered.IsMatch(line),
        _ => Starts(line, Marker(fmt)),
    };

    private static string StripPrefix(string line)
    {
        foreach (var p in (string[])["## ", "# ", "- ", "* ", "> "]) if (Starts(line, p)) return line[p.Length..];
        var n = Numbered.Match(line);
        return n.Success ? line[n.Length..] : line;
    }

    /// <summary>Toggles a line prefix (heading, bullet, quote…) on every line touched by the selection.</summary>
    public static TextValue ToggleLine(TextValue v, Fmt fmt)
    {
        var t = v.Text;
        var start = LineStart(t, v.Min);
        var end = t.IndexOf('\n', v.Max); if (end < 0) end = t.Length;
        // A selection starting on a line break can end before the next line begins; keep that empty.
        var lines = t[start..Math.Max(start, end)].Split('\n');
        var remove = lines.All(l => HasPrefix(l, fmt));
        var replaced = string.Join('\n', lines.Select((l, i) => StripPrefix(l) is var bare && remove ? bare
            : fmt == Fmt.Numbered ? $"{i + 1}. {StripPrefix(l)}" : Marker(fmt) + StripPrefix(l)));
        var text = t[..start] + replaced + t[Math.Max(start, end)..];
        var last = start + replaced.Length;
        if (!v.Collapsed) return new(text, start, last);
        return new(text, Math.Clamp(v.Start + replaced.Length - (end - start), start, last));
    }

    /// <summary>
    /// Call with the text just after Enter was typed. Keeps a list going, or ends it when the item
    /// was empty. Null when nothing special should happen.
    /// </summary>
    public static TextValue? ContinueList(TextValue v)
    {
        var pos = v.Start; var t = v.Text;
        if (!v.Collapsed || pos == 0 || t[pos - 1] != '\n') return null;
        var prevStart = LineStart(t, pos - 1);
        var prev = t[prevStart..(pos - 1)];
        string prefix; int prevLength;
        if (Starts(prev, "- ") || Starts(prev, "* ") || Starts(prev, "> ")) { prefix = prev[..2]; prevLength = 2; }
        else if (Numbered.Match(prev) is { Success: true } n)
        {
            // \d also matches non-Latin digits, here and on Android.
            var number = n.Groups[1].Value.Aggregate(0, (sum, c) => sum * 10 + (int)CharUnicodeInfo.GetNumericValue(c));
            prefix = $"{number + 1}. "; prevLength = n.Length;
        }
        else return null;
        return prev.Length <= prevLength
            ? new(t[..prevStart] + t[pos..], prevStart)
            : new(t[..pos] + prefix + t[pos..], pos + prefix.Length);
    }
}
