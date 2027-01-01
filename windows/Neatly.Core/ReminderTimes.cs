using System.Globalization;
using System.Text.RegularExpressions;

namespace Neatly.Core;

/// <summary>How often a reminder comes back. The same as ReminderRepeat on Android.</summary>
public static class Repeats
{
    public const string None = "none", Daily = "daily", Weekdays = "weekdays", Weekly = "weekly", Monthly = "monthly";
    public static readonly (string Key, string Name)[] All = [(None, "Doesn't repeat"), (Daily, "Every day"), (Weekdays, "Every weekday"), (Weekly, "Every week"), (Monthly, "Every month")];

    /// <summary>A kind this version doesn't know counts as not repeating.</summary>
    public static string Clean(string? key) => All.Any(r => r.Key == key) ? key! : None;
    public static string Name(string key) => All.First(r => r.Key == Clean(key)).Name;

    /// <summary>The next time after <paramref name="from"/> and after <paramref name="now"/>, or null if it doesn't repeat.</summary>
    public static long? Next(string repeat, long from, long now, TimeZoneInfo? zone = null)
    {
        var at = from;
        do
        {
            switch (repeat)
            {
                case Daily: at = Clock.AddDays(at, 1, zone); break;
                case Weekdays: do at = Clock.AddDays(at, 1, zone); while (Clock.Local(at, zone).DayOfWeek is DayOfWeek.Saturday or DayOfWeek.Sunday); break;
                case Weekly: at = Clock.AddDays(at, 7, zone); break;
                case Monthly: at = Clock.Ms(Clock.Local(at, zone).AddMonths(1), zone); break;
                default: return null;
            }
        } while (at <= now);
        return at;
    }

    /// <summary>Whether repeating from one time gets to the other.</summary>
    public static bool Reaches(string repeat, long from, long? to)
    {
        if (to == null || to <= from || Clean(repeat) == None) return false;
        var at = from;
        while (at < to) at = Next(repeat, at, at)!.Value;
        return at == to;
    }
}

/// <summary>Turns times into days and hours here and back, through daylight saving, the way Android's calendar does.</summary>
internal static class Clock
{
    private static long Offset(long ms, TimeZoneInfo? zone) => (long)(zone ?? TimeZoneInfo.Local).GetUtcOffset(DateTimeOffset.FromUnixTimeMilliseconds(ms)).TotalMilliseconds;
    public static DateTime Local(long ms, TimeZoneInfo? zone) => DateTimeOffset.FromUnixTimeMilliseconds(ms + Offset(ms, zone)).DateTime;

    public static long Ms(DateTime local, TimeZoneInfo? zone)
    {
        zone ??= TimeZoneInfo.Local;
        local = DateTime.SpecifyKind(local, DateTimeKind.Unspecified);
        if (zone.IsInvalidTime(local)) local += zone.GetUtcOffset(local.AddHours(3)) - zone.GetUtcOffset(local.AddHours(-3)); // The clocks skip it.
        return new DateTimeOffset(local, zone.GetUtcOffset(local)).ToUnixTimeMilliseconds();
    }

    /// <summary>The same time of day, some days later.</summary>
    public static long AddDays(long ms, int days, TimeZoneInfo? zone)
    {
        var at = ms + days * 86_400_000L;
        return at + Offset(ms, zone) - Offset(at, zone);
    }
}

/// <summary>The choices offered for a reminder. The same as ReminderPresets on Android.</summary>
public static class ReminderPresets
{
    public static IEnumerable<(string Name, long At)> At(long now, TimeZoneInfo? zone = null)
    {
        const long five = 5 * 60_000;
        var today = Clock.Local(now, zone).Date;
        yield return ("In an hour", (now + 3_600_000 + five - 1) / five * five);
        if (Clock.Ms(today.AddHours(18), zone) is var evening && evening > now + 30 * 60_000) yield return ("This evening", evening);
        yield return ("Tomorrow morning", Clock.Ms(today.AddDays(1).AddHours(9), zone));
        yield return ("Next week", Clock.Ms(today.AddDays((DayOfWeek.Monday - today.DayOfWeek + 7) % 7 is var d && d == 0 ? 7 : d).AddHours(9), zone));
    }
}

/// <summary>
/// Turns everyday phrases into a reminder time: "tomorrow 5pm", "in 20 min", "fri at 9", "every monday 8am".
/// The same as NaturalTime on Android, and fixtures/reminders.json holds both to the same answers.
/// </summary>
public static partial class TypedTime
{
    /// <summary>When, how often if it said so, and which part of the text said it.</summary>
    public sealed record Found(long At, string? Repeat, int Start, int Length);

    private const string Day = "(sunday|monday|tuesday|wednesday|thursday|friday|saturday|sun|mon|tues|tue|wed|thurs|thur|thu|fri|sat)";
    private const string Month = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)";
    private static readonly string[] Months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
    private static readonly string[] Days = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"];

    [GeneratedRegex(@"\bin\s+(an?|half\s+an|[0-9]{1,3}(?:\.[0-9])?)\s*(minutes?|mins?|m|hours?|hrs?|h|days?|d|weeks?|wks?|w)\b")] private static partial Regex Relative();
    [GeneratedRegex(@"\b(?:at\s+|@\s*)?([0-9]{1,2})(?::([0-9]{2}))?\s*(am|pm|a\.m\.|p\.m\.)(?![a-z])|\b(?:at\s+|@\s*)([0-9]{1,2})(?::([0-9]{2}))?(?![0-9:])|\b([0-9]{1,2}):([0-9]{2})(?![0-9:])|\b(noon|midday|midnight)\b")] private static partial Regex Time();
    [GeneratedRegex(@"\b(this\s+)?(morning|afternoon|evening|tonight|night)\b")] private static partial Regex PartOfDay();
    [GeneratedRegex(@"\b(day\s+after\s+tomorrow|today|tomorrow|tmrw|tmr|tonight|next\s+week|next\s+month|(?:this\s+)?weekend)\b")] private static partial Regex DayWord();
    [GeneratedRegex(@"\b(?:(next|this|on)\s+)?" + Day + @"\b")] private static partial Regex Weekday();
    [GeneratedRegex(@"\b([0-9]{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?" + Month + @"\b|\b" + Month + @"\s+([0-9]{1,2})(?:st|nd|rd|th)?\b")] private static partial Regex DayMonth();
    [GeneratedRegex(@"\b(every\s*day|daily|every\s+weekday|weekdays|every\s+week|weekly|every\s+month|monthly|every\s+" + Day + @")\b")] private static partial Regex RepeatWords();
    [GeneratedRegex(Day)] private static partial Regex AnyDay();

    /// <summary><paramref name="strict"/> is for spotting a time in a note's own text, so "we sat down" isn't Saturday.</summary>
    public static Found? Parse(string input, long now, bool strict = false, TimeZoneInfo? zone = null)
    {
        var text = input.ToLowerInvariant();
        if (string.IsNullOrWhiteSpace(text)) return null;
        int first = int.MaxValue, end = -1;
        void Mark(Match m) => (first, end) = (Math.Min(first, m.Index), Math.Max(end, m.Index + m.Length));
        static int? Int(Group g) => g.Length > 0 ? int.Parse(g.Value, CultureInfo.InvariantCulture) : null;

        // "in 20 minutes" stands on its own.
        if (Relative().Match(text) is { Success: true } r)
        {
            var amount = r.Groups[1].Value switch { "a" or "an" => 1.0, ['h', ..] => 0.5, var q => double.Parse(q, CultureInfo.InvariantCulture) };
            var minutes = amount * r.Groups[2].Value[0] switch { 'm' => 1, 'h' => 60, 'd' => 60 * 24, _ => 60 * 24 * 7 };
            return minutes is <= 0 or > 60 * 24 * 366 ? null : new(now + (long)(minutes * 60_000), null, r.Index, r.Length);
        }

        var here = Clock.Local(now, zone);
        var day = here.Date; var chosen = false; var usual = 9; string? repeat = null;
        // Forward to this day of the week: a week on if that's today, unless today will do.
        void Coming(DayOfWeek d, bool notToday) => day = day.AddDays((d - day.DayOfWeek + 7) % 7 is var n && n == 0 && notToday ? 7 : n);

        if (RepeatWords().Match(text) is { Success: true } again)
        {
            Mark(again);
            var w = again.Value;
            repeat = w.Contains("weekday") ? Repeats.Weekdays
                : w.Contains("daily") || w.Contains("day") && !AnyDay().IsMatch(w["every".Length..].Trim()) ? Repeats.Daily
                : w.Contains("month") ? Repeats.Monthly : Repeats.Weekly;
        }
        if (DayWord().Match(text) is { Success: true } word)
        {
            Mark(word); chosen = true;
            switch (word.Value)
            {
                case ['d', ..]: day = day.AddDays(2); break;
                case "today": break;
                case "tonight": usual = 20; break;
                case ['t', 'o' or 'm', 'm' or 'r', ..]: day = day.AddDays(1); break;
                case var w when w.EndsWith("week"): Coming(DayOfWeek.Monday, true); break;
                case var w when w.EndsWith("month"): day = new DateTime(day.Year, day.Month, 1).AddMonths(1); break;
                default: Coming(DayOfWeek.Saturday, false); break;
            }
        }
        if (!chosen && Weekday().Match(text) is { Success: true } named && !(strict && named.Groups[2].Length < 6))
        {
            Mark(named); chosen = true;
            Coming((DayOfWeek)Array.IndexOf(Days, named.Groups[2].Value[..3]), true);
            if (repeat == null && text[Math.Max(0, named.Index - 6)..named.Index].Contains("every")) repeat = Repeats.Weekly;
        }
        if (!chosen && DayMonth().Match(text) is { Success: true } date && (Int(date.Groups[1]) ?? Int(date.Groups[4])) is >= 1 and <= 31 and var number)
        {
            Mark(date); chosen = true;
            var month = Array.IndexOf(Months, (date.Groups[2].Length > 0 ? date.Groups[2] : date.Groups[3]).Value[..3]) + 1;
            DateTime In(int year) => new(year, month, Math.Min(number, DateTime.DaysInMonth(year, month)));
            day = In(day.Year) is var soon && soon < day ? soon.AddYears(1) : soon;
        }

        int? hour = null; var minute = 0; var unsure = false;
        if (Time().Match(text) is { Success: true } time)
        {
            var g = time.Groups;
            if (Int(g[1]) is { } twelve) { if (twelve is >= 1 and <= 12) (hour, minute) = (twelve % 12 + (g[3].Value[0] == 'p' ? 12 : 0), Int(g[2]) ?? 0); }
            else if (Int(g[4]) is { } at) { if (at <= 23) (hour, minute, unsure) = (at, Int(g[5]) ?? 0, at is >= 1 and <= 12); }
            else if (Int(g[6]) is { } clock) { if (clock <= 23) (hour, minute, unsure) = (clock, Int(g[7])!.Value, clock >= 1 && g[6].Length == 1); }
            else if (g[8].Value == "midnight") { hour = 0; if (!chosen) { day = day.AddDays(1); chosen = true; } }
            else hour = 12;
            if (minute > 59) hour = null;
            if (hour != null) Mark(time);
        }
        if (hour == null && PartOfDay().Match(text) is { Success: true } part)
        {
            Mark(part); minute = 0;
            hour = part.Groups[2].Value switch { "morning" => 9, "afternoon" => 14, "evening" => 18, _ => 20 };
        }

        if (end < 0 || strict && hour == null && !chosen) return null;
        var h = hour ?? usual;
        var when = day.AddHours(h).AddMinutes(hour == null ? 0 : minute);
        // "at 5" is the next 5 o'clock that makes sense. On another day, small numbers mean the afternoon.
        if (unsure && h is >= 1 and <= 11 && (chosen ? h <= 7 : Clock.Ms(when, zone) <= now)) when = when.AddHours(12);
        if (Clock.Ms(when, zone) <= now)
        {
            if (chosen) return null; // "today 8am" when it's already past.
            when = when.AddDays(1);
        }
        return new(Clock.Ms(when, zone), repeat, first, end - first);
    }
}
