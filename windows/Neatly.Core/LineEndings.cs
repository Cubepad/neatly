namespace Neatly.Core;

/// <summary>
/// Text boxes only know one kind of line break. Notes can contain others (pasted from elsewhere),
/// so edits are spliced into the original text and everything outside the edit stays byte-identical.
/// </summary>
public static class LineEndings
{
    public static string Normalize(string s) => s.Replace("\r\n", "\n").Replace('\r', '\n');

    /// <summary>Applies the change from Normalize(original) to <paramref name="edited"/> onto <paramref name="original"/>.</summary>
    public static string Splice(string original, string edited)
    {
        var old = Normalize(original);
        if (old == edited) return original;
        if (old.Length == original.Length && !original.Contains('\r')) return edited;

        var max = Math.Min(old.Length, edited.Length);
        var head = 0;
        while (head < max && old[head] == edited[head]) head++;
        var tail = 0;
        while (tail < max - head && old[^(tail + 1)] == edited[^(tail + 1)]) tail++;
        return original[..Offset(original, head)] + edited[head..^tail] + original[Offset(original, old.Length - tail)..];
    }

    /// <summary>Where position <paramref name="normalized"/> of the normalised text is in the original.</summary>
    private static int Offset(string original, int normalized)
    {
        var i = 0;
        for (var n = 0; n < normalized; n++) i += original[i] == '\r' && i + 1 < original.Length && original[i + 1] == '\n' ? 2 : 1;
        return i;
    }
}
