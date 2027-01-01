using System.Text;
using Microsoft.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.System;
using Windows.UI;
using Windows.UI.Core;

namespace NeatlyApp;

/// <summary>
/// Edits a note's text in a native RichEditBox. The box always holds Neatly's own text, character
/// for character: markers such as ** are hidden, never removed. Saving is therefore just reading
/// the text back, with no conversion that could lose formatting.
/// </summary>
public sealed partial class NoteEditor : UserControl
{
    private readonly record struct Look(int Formats, bool Hidden);
    private enum Block { Unknown = -1, Normal, Bullet, Quote }

    private static readonly Look Unknown = new(-1, false);
    private const float BaseSize = 12f; // points

    private readonly RichEditBox _box = new()
    {
        AcceptsReturn = true,
        TextWrapping = TextWrapping.Wrap,
        DisabledFormattingAccelerators = DisabledFormattingAccelerators.All,
        BorderThickness = new(0),
        FontFamily = (FontFamily)Application.Current.Resources["TextFont"], // Its name must stay under 32 characters, or Windows ignores it here.
        Background = new SolidColorBrush(Colors.Transparent),
        Padding = new(0, 4, 0, 24),
    };

    private readonly Dictionary<Look, ITextCharacterFormat> _formats = [];
    private readonly Stack<TextValue> _undo = new(), _redo = new();
    private DateTime _lastTyped;
    private string _original = "";
    private TextValue _value = new("", 0);
    private Look[] _applied = [];
    private Block[] _blocks = [];
    private bool _busy, _composing, _exact, _readOnly;

    /// <summary>The user changed the text.</summary>
    public event Action? Edited;
    /// <summary>A picture, such as a screenshot, was pasted. The text can't hold it.</summary>
    public event Action<Windows.Storage.Streams.IRandomAccessStreamReference>? PicturePasted;
    /// <summary>The cursor or text changed, so toolbar buttons may need to light up.</summary>
    public event Action? StateChanged;

    /// <summary>Has a say about a key before the editor does. Returns true if it used it.</summary>
    internal Func<VirtualKey, bool>? First;
    /// <summary>Ctrl+F, or Ctrl+H for replacing too.</summary>
    internal event Action<bool>? FindAsked;
    internal event Action? LinkAsked;
    /// <summary>Ctrl+click or Ctrl+Enter at this place in the text.</summary>
    internal event Action<int>? Followed;
    /// <summary>The cursor left the note, or the text scrolled under it.</summary>
    internal event Action? Left;

    public NoteEditor()
    {
        Content = _box;
        foreach (var key in (string[])["TextControlBackgroundFocused", "TextControlBackgroundPointerOver"])
            _box.Resources[key] = new SolidColorBrush(Colors.Transparent);
        _box.Resources["TextControlBorderThemeThicknessFocused"] = new Thickness(0);
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(_box, "Note text");
        _box.TextChanged += (_, _) => OnTextChanged();
        _box.SelectionChanged += (_, _) => OnSelectionChanged();
        _box.TextCompositionStarted += (_, _) => _composing = true;
        _box.TextCompositionEnded += (_, _) => { _composing = false; DispatcherQueue.TryEnqueue(OnTextChanged); };
        _box.PreviewKeyDown += OnKey;
        _box.Paste += OnPaste;
        _box.LostFocus += (_, _) => Left?.Invoke();
        _box.AddHandler(PointerWheelChangedEvent, new PointerEventHandler((_, _) => Left?.Invoke()), true);
        _box.AddHandler(PointerReleasedEvent, new PointerEventHandler((_, e) =>
        {
            if (!Down(VirtualKey.Control) || e.GetCurrentPoint(_box).Properties.PointerUpdateKind != PointerUpdateKind.LeftButtonReleased) return;
            var at = _box.Document.GetRangeFromPoint(e.GetCurrentPoint(_box).Position, PointOptions.ClientCoordinates).StartPosition;
            DispatcherQueue.TryEnqueue(() => { CatchUp(); Followed?.Invoke(Math.Clamp(at, 0, _value.Text.Length)); });
        }), true);
        _box.CopyingToClipboard += (_, e) => { e.Handled = true; Copy(); };
        _box.CuttingToClipboard += (_, e) => { e.Handled = true; Copy(); Replace(""); };
        // The box puts its own font and colour on all of the text when it's first laid out, so ours go on after that.
        SizeChangedEventHandler? first = null;
        _box.SizeChanged += first = (_, _) =>
        {
            _box.SizeChanged -= first;
            DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, ShowAgain);
        };
        _box.ActualThemeChanged += (_, _) => ShowAgain();
    }

    private float _scale = 1;
    /// <summary>Makes the text larger or smaller than normal.</summary>
    public void SetScale(float scale) { if (scale != _scale) { _scale = scale; ShowAgain(); } }

    /// <summary>Styles all of the text afresh, because the colours or sizes it uses have changed.</summary>
    public void ShowAgain() { _formats.Clear(); Recolour(); }

    internal RichEditBox Box => _box;
    internal TextValue Value => _value;

    /// <summary>The note's text. Parts that weren't edited are exactly as loaded, line endings included.</summary>
    public string Text => LineEndings.Splice(_original, _value.Text);
    /// <summary>Where the cursor is now, even if Windows hasn't said yet.</summary>
    public int Cursor { get { OnSelectionChanged(); return _value.Start; } }
    public bool CanUndo => _undo.Count > 0;
    public bool CanRedo => _redo.Count > 0;
    public HashSet<Fmt> Active => RichText.ActiveAt(_value);

    /// <summary>
    /// Shows a note. Returns false, leaving the box read-only, if Windows couldn't hold the text
    /// exactly, because editing it could then damage the note.
    /// </summary>
    public bool Load(string content, bool readOnly = false, int cursor = 0)
    {
        _busy = true;
        _original = content;
        var text = LineEndings.Normalize(content);
        _box.IsReadOnly = false;
        _box.Document.UndoLimit = 0; // Its undo history would record our styling; we keep our own.
        _value = new(text, 0);
        _undo.Clear(); _redo.Clear();
        LookAgain();
        ShowAll();
        var exact = _exact = ReadBox() == text;
        _readOnly = readOnly;
        _busy = false;
        if (exact) { Restyle(); var at = Settle(Math.Clamp(cursor, 0, text.Length)); Select(at, at); }
        else _box.Document.SetText(TextSetOptions.None, text.Replace('\n', '\r'));
        _box.IsReadOnly = readOnly || !exact;
        StateChanged?.Invoke();
        return exact;
    }

    private string ReadBox()
    {
        _box.Document.GetText(TextGetOptions.None, out var s);
        // The box always adds one final paragraph mark of its own.
        if (s.EndsWith('\r')) s = s[..^1];
        return s.Replace('\r', '\n').Replace('\v', '\n');
    }

    private TextValue ReadValue()
    {
        var text = ReadBox(); var sel = _box.Document.Selection;
        return new(text, Math.Clamp(sel.StartPosition, 0, text.Length), Math.Clamp(sel.EndPosition, 0, text.Length));
    }

    // ---- Changes made by typing ------------------------------------------------------------

    private void OnTextChanged()
    {
        if (_busy || _composing || _box.IsReadOnly) return;
        var now = ReadValue();
        if (now.Text == _value.Text) return; // Only styling changed.
        var before = _value;
        var typed = now.Text.Length == before.Text.Length + 1;
        var enter = typed && now.Collapsed && now.Start > 0 && now.Text[now.Start - 1] == '\n';
        Remember(before, merge: typed && !enter && DateTime.UtcNow - _lastTyped < TimeSpan.FromSeconds(1));
        if (typed && !enter) _lastTyped = DateTime.UtcNow;
        Accept(now);
        if (enter && RichText.ContinueList(now) is { } list) Write(list);
        Restyle();
        Edited?.Invoke(); StateChanged?.Invoke();
    }

    /// <summary>
    /// Windows reports typing and cursor moves a moment late. Anything that acts on the cursor's
    /// position calls this first, or a quick End then Backspace would delete in the old place.
    /// </summary>
    internal void CatchUp()
    {
        OnTextChanged();
        OnSelectionChanged();
    }

    private void OnSelectionChanged()
    {
        if (_busy || _composing) return;
        var sel = _box.Document.Selection;
        var n = _value.Text.Length;
        if (sel.StoryLength != n + 1) return; // Something was just typed; OnTextChanged handles that.
        var (start, end) = (Math.Min(sel.StartPosition, n), Math.Min(sel.EndPosition, n));
        if ((start, end) == (_value.Start, _value.End)) return;
        var hadPair = RichText.EmptyPairAt(_value) != null;
        if (hadPair && start == end)
        {
            // Windows moves the cursor out of text that's entirely hidden, such as the "**|**" Bold just added.
            var hidden = Styles().Hidden;
            if (Enumerable.Range(Math.Min(start, _value.Start), Math.Abs(start - _value.Start)).All(i => hidden[i])) { PutBack(); return; }
        }
        _value = _value with { Start = start, End = end };
        // A cursor among hidden markers has several positions that look the same; pick the one Android would.
        if (_value.Collapsed && Settle(start) is var at && at != start) Select(at, at);
        if (hadPair) Restyle();
        StateChanged?.Invoke();
    }

    /// <summary>Typing at the end of a bold word stays bold; typing at the start of a heading goes after its "# ".</summary>
    private int Settle(int pos)
    {
        if (RichText.EmptyPairAt(new(_value.Text, pos)) is { } p && string.IsNullOrWhiteSpace(_value.Text[(p.Open + p.Length)..p.Close])) return pos;
        var hidden = Styles().Hidden;
        while (pos > 0 && hidden[pos - 1]) pos--;
        var line = pos == 0 ? 0 : _value.Text.LastIndexOf('\n', pos - 1) + 1;
        if (pos == line) pos += PrefixLength(line);
        return pos;
    }

    /// <summary>Length of the hidden "# ", "- " or "> " at the start of the line.</summary>
    private int PrefixLength(int line)
    {
        var t = _value.Text.AsSpan(line);
        return t.StartsWith("## ") ? 3 : t.StartsWith("# ") || t.StartsWith("- ") || t.StartsWith("* ") || t.StartsWith("> ") ? 2 : 0;
    }

    // ---- Changes made by us ----------------------------------------------------------------

    private void Remember(TextValue before, bool merge = false)
    {
        _redo.Clear();
        if (!merge || _undo.Count == 0) _undo.Push(before);
    }

    private void Change(TextValue next)
    {
        if (_box.IsReadOnly) return;
        if (next.Text != _value.Text) { Remember(_value); _lastTyped = default; }
        Show(next);
    }

    private void Show(TextValue next)
    {
        var edited = next.Text != _value.Text;
        Write(next);
        Restyle();
        if (edited) Edited?.Invoke();
        StateChanged?.Invoke();
    }

    /// <summary>Puts <paramref name="next"/> in the box, touching only the part that differs.</summary>
    private void Write(TextValue next)
    {
        var (from, oldTo, newTo) = Difference(_value.Text, next.Text);
        _busy = true;
        if (oldTo > from || newTo > from)
            _box.Document.GetRange(from, oldTo).SetText(TextSetOptions.None, next.Text[from..newTo].Replace('\n', '\r'));
        Accept(next);
        _box.Document.Selection.SetRange(next.Start, next.End);
        _busy = false;
    }

    private static (int From, int OldTo, int NewTo) Difference(string a, string b)
    {
        var max = Math.Min(a.Length, b.Length);
        var head = 0; while (head < max && a[head] == b[head]) head++;
        var tail = 0; while (tail < max - head && a[^(tail + 1)] == b[^(tail + 1)]) tail++;
        return (head, a.Length - tail, b.Length - tail);
    }

    /// <summary>Records the box's new text, marking what changed as needing its style applied.</summary>
    private void Accept(TextValue next)
    {
        var (from, oldTo, newTo) = Difference(_value.Text, next.Text);
        var styles = new Look[next.Text.Length];
        if (_applied.Length == _value.Text.Length)
        {
            Array.Copy(_applied, styles, from);
            Array.Copy(_applied, oldTo, styles, newTo, next.Text.Length - newTo);
        }
        else from = 0;
        Array.Fill(styles, Unknown, from, Math.Max(0, newTo - from));
        _applied = styles;
        // Paragraph settings travel with line breaks, so restyle every line from the edit onwards
        // when lines were added or removed, and the edited line otherwise.
        var line = _value.Text.AsSpan(0, from).Count('\n');
        var lines = next.Text.AsSpan().Count('\n') + 1;
        var blocks = new Block[lines];
        for (var i = 0; i < lines; i++) blocks[i] = i < line || (lines == _blocks.Length && i > line) ? _blocks[Math.Min(i, _blocks.Length - 1)] : Block.Unknown;
        _blocks = blocks;
        _value = next;
        LookAgain();
    }

    private void Select(int start, int end)
    {
        _busy = true;
        _box.Document.Selection.SetRange(start, end);
        _value = _value with { Start = start, End = end };
        _busy = false;
    }

    /// <summary>
    /// Puts the cursor back inside an empty pair such as "**|**". It only stays there if the pair is showing when it arrives;
    /// otherwise Windows moves it out again, and the two of them would go on forever.
    /// </summary>
    private void PutBack()
    {
        if (RichText.EmptyPairAt(_value) is not { } pair) return;
        var (from, to) = (pair.Open, pair.Close + pair.Length); var plain = new Look(0, false);
        _busy = true;
        _box.Document.GetRange(from, to).CharacterFormat = Format(plain);
        Array.Fill(_applied, plain, from, to - from);
        _busy = false;
        Select(_value.Start, _value.Start);
        Restyle();
    }

    // ---- Finding ---------------------------------------------------------------------------

    private string _query = "";
    private List<int> _found = [];
    internal int FoundCount => _found.Count;
    /// <summary>Which match is the current one, from 0. -1 if there are none.</summary>
    internal int FoundAt { get; private set; } = -1;

    /// <summary>The text or the words changed, so the matches are somewhere else.</summary>
    private void LookAgain()
    {
        if (_query.Length == 0 && _found.Count == 0) { FoundAt = -1; return; }
        _found = Neatly.Core.Finding.Matches(_value.Text, _query);
        FoundAt = Math.Min(Math.Max(FoundAt, 0), _found.Count - 1);
    }

    /// <summary>Marks every place these words are, starting from the cursor.</summary>
    internal void Find(string query)
    {
        CatchUp();
        _query = LineEndings.Normalize(query);
        FoundAt = 0;
        LookAgain();
        GoToMatch(_value.Min);
    }

    /// <summary>Makes the first match from here on the current one.</summary>
    private void GoToMatch(int from)
    {
        if (_found.Count > 0) FoundAt = Math.Max(0, _found.FindIndex(p => p >= from));
        ShowMatches();
    }

    internal void Step(int by)
    {
        if (_found.Count == 0) return;
        FoundAt = (FoundAt + by + _found.Count) % _found.Count;
        ShowMatches();
    }

    private void ShowMatches()
    {
        if (!_exact) return;
        var was = _box.IsReadOnly;
        _box.IsReadOnly = false; // Styling needs that, and it isn't an edit.
        Restyle();
        _box.IsReadOnly = was;
        if (FoundAt >= 0) _box.Document.GetRange(_found[FoundAt], _found[FoundAt] + _query.Length).ScrollIntoView(PointOptions.None);
    }

    internal void StopFinding(bool select)
    {
        var at = FoundAt >= 0 ? _found[FoundAt] : -1; var length = _query.Length;
        _query = "";
        LookAgain();
        ShowMatches();
        if (select && at >= 0) { Select(at, at + length); StateChanged?.Invoke(); }
    }

    internal void ReplaceFound(string with)
    {
        CatchUp();
        if (FoundAt < 0 || _box.IsReadOnly) return;
        var at = _found[FoundAt]; with = LineEndings.Normalize(with);
        Change(new(_value.Text[..at] + with + _value.Text[(at + _query.Length)..], at + with.Length));
        GoToMatch(at + with.Length); // Not inside what was just put there.
    }

    /// <summary>Replaces every match in one step, so one undo brings them all back. Returns how many there were.</summary>
    internal int ReplaceAllFound(string with)
    {
        CatchUp();
        if (FoundAt < 0 || _box.IsReadOnly) return 0;
        var (found, length) = (_found, _query.Length); with = LineEndings.Normalize(with);
        var before = found.TakeWhile(p => p + length <= _value.Min).Count();
        var text = Neatly.Core.Finding.ReplaceAll(_value.Text, found, length, with);
        Change(new(text, Math.Clamp(_value.Min + before * (with.Length - length), 0, text.Length)));
        ShowMatches();
        return found.Count;
    }

    /// <summary>Whether you're typing in the note.</summary>
    internal bool IsIn => _box.FocusState != FocusState.Unfocused;

    internal void Put(TextValue value) { CatchUp(); Change(value); FocusText(); }

    /// <summary>Where the cursor is, in <paramref name="within"/>.</summary>
    internal Windows.Foundation.Rect CursorPlace(UIElement within)
    {
        _box.Document.Selection.GetRect(PointOptions.ClientCoordinates, out var place, out _);
        return _box.TransformToVisual(within).TransformBounds(place);
    }

    private void Replace(string insert)
    {
        var v = _value;
        Change(new(v.Text[..v.Min] + insert + v.Text[v.Max..], v.Min + insert.Length));
    }

    public void Toggle(Fmt fmt)
    {
        CatchUp();
        Change(fmt <= Fmt.Code ? RichText.ToggleInline(_value, fmt) : RichText.ToggleLine(_value, fmt));
        FocusText();
    }

    public void FocusText() => _box.Focus(FocusState.Programmatic);

    public void Undo() { if (_undo.TryPop(out var v)) { _redo.Push(_value); _lastTyped = default; Show(v); } }
    public void Redo() { if (_redo.TryPop(out var v)) { _undo.Push(_value); _lastTyped = default; Show(v); } }

    private void Copy()
    {
        if (_value.Collapsed) return;
        var data = new DataPackage();
        data.SetText(_value.Text[_value.Min.._value.Max].Replace("\n", "\r\n"));
        Clipboard.SetContent(data);
    }

    private async void OnPaste(object sender, TextControlPasteEventArgs e)
    {
        e.Handled = true; // Plain text only: fonts from elsewhere have no place in the format.
        try
        {
            var data = Clipboard.GetContent();
            if (data.Contains(StandardDataFormats.Text)) Replace(LineEndings.Normalize(await data.GetTextAsync()));
            else if (data.Contains(StandardDataFormats.Bitmap)) PicturePasted?.Invoke(await data.GetBitmapAsync());
        }
        catch (Exception ex) when (ex is System.Runtime.InteropServices.COMException or UnauthorizedAccessException) { /* Another app is using the clipboard. */ }
    }

    // ---- Keys --------------------------------------------------------------------------------

    private static bool Down(VirtualKey key) => InputKeyboardSource.GetKeyStateForCurrentThread(key).HasFlag(CoreVirtualKeyStates.Down);

    private void OnKey(object sender, KeyRoutedEventArgs e)
    {
        if (_composing) return;
        if (First != null && !Down(VirtualKey.Control) && !Down(VirtualKey.Shift) && !Down(VirtualKey.Menu) && First(e.Key)) { e.Handled = true; return; }
        e.Handled = Press(e.Key, Down(VirtualKey.Control), Down(VirtualKey.Shift), Down(VirtualKey.Menu));
    }

    internal bool Press(VirtualKey key, bool ctrl = false, bool shift = false, bool alt = false)
    {
        if (alt) return false;
        if (ctrl || key is VirtualKey.Back or VirtualKey.Delete or VirtualKey.Left or VirtualKey.Right) CatchUp();
        switch (key)
        {
            case VirtualKey.Z when ctrl && !shift: Undo(); return true;
            case VirtualKey.Y when ctrl:
            case VirtualKey.Z when ctrl: Redo(); return true;
            case VirtualKey.B when ctrl: Toggle(Fmt.Bold); return true;
            case VirtualKey.I when ctrl: Toggle(Fmt.Italic); return true;
            case VirtualKey.U when ctrl: Toggle(Fmt.Underline); return true;
            case VirtualKey.K when ctrl && !shift: if (!_box.IsReadOnly) LinkAsked?.Invoke(); return true;
            case VirtualKey.F when ctrl && !shift: FindAsked?.Invoke(false); return true;
            case VirtualKey.H when ctrl && !shift: FindAsked?.Invoke(true); return true;
            case VirtualKey.Enter when ctrl: Followed?.Invoke(_value.Start); return true;
            case VirtualKey.Back when !ctrl && _value.Collapsed && !_box.IsReadOnly: Backspace(); return true;
            case VirtualKey.Delete when !ctrl && !shift && _value.Collapsed && !_box.IsReadOnly: Delete(); return true;
            case VirtualKey.Left when !ctrl && !shift && _value.Collapsed: Move(-1); return true;
            case VirtualKey.Right when !ctrl && !shift && _value.Collapsed: Move(1); return true;
        }
        return false;
    }

    /// <summary>The visible character before or after the cursor, skipping hidden markers. Emoji count as one.</summary>
    private (int Start, int End)? Neighbour(int direction)
    {
        var t = _value.Text; var hidden = Styles().Hidden; var pos = _value.Start;
        if (direction > 0)
        {
            while (pos < t.Length && hidden[pos]) pos++;
            if (pos == t.Length) return null;
            return (pos, pos + System.Globalization.StringInfo.GetNextTextElementLength(t, pos));
        }
        while (pos > 0 && hidden[pos - 1]) pos--;
        if (pos == 0) return null;
        // Step through the line's characters from its start to find where the previous one begins.
        var at = t.LastIndexOf('\n', pos - 1) is var nl && nl == pos - 1 ? nl : nl + 1;
        for (; ; )
        {
            var next = at + System.Globalization.StringInfo.GetNextTextElementLength(t, at);
            if (next >= pos) return (at, pos);
            at = next;
        }
    }

    private void Move(int direction)
    {
        if (Neighbour(direction) is not { } c) return;
        var at = Settle(direction < 0 ? c.Start : c.End);
        Select(at, at);
        Restyle();
        StateChanged?.Invoke();
    }

    private void Backspace()
    {
        var t = _value.Text; var pos = _value.Start;
        if (RichText.EmptyPairAt(_value) is { } pair && pair.Open + pair.Length == pair.Close) // Take away the formatting nobody typed in.
        {
            Change(new(t[..pair.Open] + t[(pair.Open + pair.Length)..pair.Close] + t[(pair.Close + pair.Length)..], pos - pair.Length));
            return;
        }
        var line = pos == 0 ? 0 : t.LastIndexOf('\n', pos - 1) + 1;
        if (PrefixLength(line) is > 0 and var prefix && pos <= line + prefix) // Start of a heading, bullet or quote: make it plain.
            Change(new(t.Remove(line, prefix), line));
        else if (Neighbour(-1) is { } c) Change(new(t.Remove(c.Start, c.End - c.Start), pos - (c.End - c.Start)));
    }

    private void Delete()
    {
        if (Neighbour(1) is { } c) Change(new(_value.Text.Remove(c.Start, c.End - c.Start), _value.Start));
    }

    // ---- Styling -----------------------------------------------------------------------------

    private (int[] Formats, bool[] Hidden) Styles()
    {
        var t = _value.Text; var p = RichText.Parse(t);
        var formats = new int[t.Length];
        foreach (var s in p.Spans) for (var i = s.Start; i < s.End; i++) formats[i] |= 1 << (int)s.Fmt;
        // Windows draws bullets and quote indents itself, so "- " and "> " are hidden here.
        foreach (var i in p.Swaps.Keys) p.Hidden[i] = p.Hidden[i + 1] = true;
        if (RichText.EmptyPairAt(_value) is { } pair)
            for (var i = 0; i < pair.Length; i++) p.Hidden[pair.Open + i] = p.Hidden[pair.Close + i] = true;
        for (var m = 0; m < _found.Count; m++)
            for (var i = _found[m]; i < Math.Min(_found[m] + _query.Length, t.Length); i++) formats[i] |= m == FoundAt ? CurrentMatch : Match;
        return (formats, p.Hidden);
    }

    private const int Match = 1 << 20, CurrentMatch = 1 << 21; // Beyond what Fmt uses.

    private static Block BlockOf(ReadOnlySpan<char> line) =>
        line.StartsWith("- ") || line.StartsWith("* ") ? Block.Bullet : line.StartsWith("> ") ? Block.Quote : Block.Normal;

    /// <summary>
    /// Fills the box with the whole note, already styled. Styling a long note piece by piece takes
    /// many seconds because each piece costs Windows more than the last; RTF does it in one go.
    /// </summary>
    private void ShowAll()
    {
        var t = _value.Text;
        var (formats, hidden) = Styles();
        _applied = new Look[t.Length];
        _blocks = new Block[t.AsSpan().Count('\n') + 1];
        var colours = new List<Color>();
        int Colour(Color c) { var i = colours.IndexOf(c); if (i < 0) { i = colours.Count; colours.Add(c); } return i + 1; }
        var controls = new Dictionary<Look, string>();
        var body = new StringBuilder(t.Length * 2);
        void Paragraph(int line, int start)
        {
            var next = t.IndexOf('\n', start);
            _blocks[line] = BlockOf(t.AsSpan(start, (next < 0 ? t.Length : next) - start));
            body.Append(_blocks[line] switch
            {
                Block.Bullet => @"\pard{\*\pn\pnlvlblt\pnf2\pnindent280{\pntxtb\'B7}}\fi-280\li360 ",
                Block.Quote => @"\pard\li280 ",
                _ => @"\pard ",
            });
        }
        Paragraph(0, 0);
        for (int i = 0, line = 0; i < t.Length; i++)
        {
            var look = _applied[i] = new Look(formats[i], hidden[i]);
            if (i == 0 || t[i - 1] == '\n' || look != _applied[i - 1])
            {
                if (!controls.TryGetValue(look, out var control))
                {
                    var a = Describe(look);
                    control = $@"\plain\f{(a.Mono ? 1 : 0)}\fs{(int)(a.Size * 2)}\cf{Colour(a.Text)}" + (a.Back is { } back ? $@"\highlight{Colour(back)}" : "")
                        + (a.Bold ? @"\b" : "") + (a.Italic ? @"\i" : "") + (a.Underline ? @"\ul" : "") + (a.Strike ? @"\strike" : "") + (look.Hidden ? @"\v" : "") + " ";
                    controls[look] = control;
                }
                body.Append(control);
            }
            switch (t[i])
            {
                case '\n': body.Append(@"\par "); Paragraph(++line, i + 1); break;
                case '\t': body.Append(@"\tab "); break;
                case '\\' or '{' or '}': body.Append('\\').Append(t[i]); break;
                case >= ' ' and <= '~': body.Append(t[i]); break;
                default: body.Append(@"\u").Append((short)t[i]).Append('?'); break;
            }
        }
        var table = string.Concat(colours.Select(c => $@"\red{c.R}\green{c.G}\blue{c.B};"));
        _box.Document.SetText(TextSetOptions.FormatRtf,
            $@"{{\rtf1\ansi\uc1{{\fonttbl{{\f0 {_box.Document.GetDefaultCharacterFormat().Name};}}{{\f1 {CodeFont};}}{{\f2\fcharset2 Symbol;}}}}{{\colortbl;{table}}}{body}}}");
        _blocks[^1] = Block.Unknown; // RTF doesn't style the box's own last paragraph.
    }

    private void Recolour()
    {
        if (!_exact) return;
        _box.IsReadOnly = false;
        _busy = true;
        ShowAll();
        _busy = false;
        Restyle();
        Select(_value.Start, _value.End);
        _box.IsReadOnly = _readOnly;
    }

    private void Restyle()
    {
        if (_box.IsReadOnly) return;
        var t = _value.Text;
        var (formats, hidden) = Styles();
        var doc = _box.Document;
        _busy = true;
        doc.BatchDisplayUpdates();
        try
        {
            for (int i = 0, end; i < t.Length; i = end)
            {
                var style = new Look(formats[i], hidden[i]);
                end = i + 1;
                if (_applied[i] == style) continue;
                while (end < t.Length && _applied[end] != new Look(formats[end], hidden[end]) && new Look(formats[end], hidden[end]) == style) end++;
                doc.GetRange(i, end).CharacterFormat = Format(style);
                Array.Fill(_applied, style, i, end - i);
            }
            var start = 0;
            for (var line = 0; line < _blocks.Length; line++)
            {
                var next = t.IndexOf('\n', start); if (next < 0) next = t.Length;
                var block = BlockOf(t.AsSpan(start, next - start));
                if (_blocks[line] != block)
                {
                    var f = doc.GetRange(start, start).ParagraphFormat;
                    f.ListType = block == Block.Bullet ? MarkerType.Bullet : MarkerType.None;
                    f.SetIndents(block == Block.Bullet ? -14 : 0, block == Block.Bullet ? 18 : block == Block.Quote ? 14 : 0, 0);
                    _blocks[line] = block;
                }
                start = next + 1;
            }
            if (_value.Collapsed) doc.Selection.CharacterFormat = Format(new(TypingStyle(formats), false));
        }
        finally { doc.ApplyDisplayUpdates(); _busy = false; }
    }

    /// <summary>What the next typed character will look like, so it doesn't flash plain or hidden first.</summary>
    private int TypingStyle(int[] formats)
    {
        var pos = _value.Start;
        return pos > 0 && _value.Text[pos - 1] != '\n' ? formats[pos - 1] & ~(1 << (int)Fmt.Bullet | Match | CurrentMatch) : 0;
    }

    private const string CodeFont = "Cascadia Mono";
    private readonly record struct Appearance(bool Bold, bool Italic, bool Underline, bool Strike, bool Mono, float Size, Color Text, Color? Back);

    private Appearance Describe(Look look)
    {
        bool Has(Fmt f) => (look.Formats & (1 << (int)f)) != 0;
        var dark = _box.ActualTheme == ElementTheme.Dark;
        static Color Grey(byte v) => Color.FromArgb(255, v, v, v);
        var accent = (Palette.Theme("AccentTextFillColorPrimaryBrush", dark) as SolidColorBrush)?.Color ?? Grey(dark ? (byte)255 : (byte)27);
        var size = BaseSize * _scale * (Has(Fmt.Heading) ? 1.45f : Has(Fmt.Subheading) ? 1.2f : 1f) * (Has(Fmt.Code) ? 0.92f : 1f);
        return new(
            Bold: Has(Fmt.Bold) || Has(Fmt.Heading) || Has(Fmt.Subheading) || Has(Fmt.Numbered) || Has(Fmt.NoteLink),
            Italic: Has(Fmt.Italic) || Has(Fmt.Quote),
            Underline: Has(Fmt.Underline) || Has(Fmt.Link),
            Strike: Has(Fmt.Strike),
            Mono: Has(Fmt.Code),
            Size: MathF.Round(size * 2) / 2, // RTF sizes are in half points.
            Text: Has(Fmt.Link) || Has(Fmt.NoteLink) || Has(Fmt.Numbered) ? accent : Has(Fmt.Quote) ? Grey(dark ? (byte)200 : (byte)95) : Grey(dark ? (byte)255 : (byte)27),
            Back: (look.Formats & CurrentMatch) != 0 ? (dark ? Color.FromArgb(255, 190, 106, 10) : Color.FromArgb(255, 255, 158, 61)) : (look.Formats & Match) != 0 ? (dark ? Color.FromArgb(255, 112, 68, 18) : Color.FromArgb(255, 255, 211, 148))
                : Has(Fmt.Highlight) ? (dark ? Color.FromArgb(255, 107, 87, 0) : Color.FromArgb(255, 255, 236, 140)) : Has(Fmt.Code) ? Grey(dark ? (byte)60 : (byte)235) : null);
    }

    private ITextCharacterFormat Format(Look look)
    {
        if (_formats.TryGetValue(look, out var cached)) return cached;
        static FormatEffect On(bool on) => on ? FormatEffect.On : FormatEffect.Off;
        var a = Describe(look);
        var f = _box.Document.GetDefaultCharacterFormat().GetClone();
        f.Hidden = On(look.Hidden);
        f.Bold = On(a.Bold);
        f.Italic = On(a.Italic);
        f.Underline = a.Underline ? UnderlineType.Single : UnderlineType.None;
        f.Strikethrough = On(a.Strike);
        if (a.Mono) f.Name = CodeFont; // Otherwise the box's own font.
        f.Size = a.Size;
        f.ForegroundColor = a.Text;
        f.BackgroundColor = a.Back ?? Colors.Transparent;
        return _formats[look] = f;
    }
}
