using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.System;

namespace NeatlyApp;

/// <summary>Finding words in the open note, and replacing them.</summary>
public sealed partial class MainWindow
{
    private bool Finding => FindBar.Visibility == Visibility.Visible;
    internal string FindCount => FindText.Text;
    internal TextBox FindWords => FindBox;
    internal TextBox ReplaceWords => ReplaceBox;

    /// <summary>Ctrl+F looks in the note if you're in one, and through all notes otherwise.</summary>
    private void OnFindKey(bool replace)
    {
        if (_page == null && _note is { IsChecklist: false } && (replace || Reading || InPaper())) OpenFind(replace);
        else if (!replace) Search.Focus(FocusState.Keyboard);
    }

    private bool InPaper()
    {
        for (var e = FocusManager.GetFocusedElement(Root.XamlRoot) as DependencyObject; e != null; e = VisualTreeHelper.GetParent(e)) if (e == Paper) return true;
        return false;
    }

    internal void OpenFind(bool replace)
    {
        if (_note is not { IsChecklist: false } note) return;
        Editor.CatchUp(); HideLinks();
        var value = Editor.Value;
        if (!value.Collapsed && value.Text[value.Min..value.Max] is { Length: <= 100 } words && !words.Contains('\n')) FindBox.Text = words;
        if (!Finding) { FindBar.Visibility = Visibility.Visible; Motion.Enter(FindBar, -8); }
        ReplaceToggle.Visibility = note.IsTrashed || Editor.Box.IsReadOnly ? Visibility.Collapsed : Visibility.Visible;
        ShowReplace(ReplaceToggle.Visibility == Visibility.Visible && (replace || ReplaceToggle.IsChecked == true));
        FindBox.Focus(FocusState.Programmatic);
        FindBox.SelectAll();
        Editor.Find(FindBox.Text);
        ShowFound();
    }

    private void ShowReplace(bool on) { ReplaceToggle.IsChecked = on; ReplaceRow.Visibility = on ? Visibility.Visible : Visibility.Collapsed; }

    /// <summary>Closes the bar and, if you're staying in the note, selects what it had found.</summary>
    internal void CloseFind(bool stay = true)
    {
        if (!Finding) return;
        FindBar.Visibility = Visibility.Collapsed;
        Editor.StopFinding(select: stay);
        if (stay) Editor.FocusText();
    }

    private void ShowFound()
    {
        if (!Finding) return;
        var (at, count) = (Editor.FoundAt, Editor.FoundCount);
        FindText.Text = FindBox.Text.Length == 0 ? "" : count == 0 ? "No matches" : $"{at + 1} of {count}";
        FindUp.IsEnabled = FindDown.IsEnabled = ReplaceOne.IsEnabled = ReplaceEvery.IsEnabled = count > 0;
    }

    private void OnFindTyped(object sender, TextChangedEventArgs e) { if (Finding) { Editor.Find(FindBox.Text); ShowFound(); } }
    private void OnFindNext(object sender, RoutedEventArgs e) => StepFound(1);
    private void OnFindPrevious(object sender, RoutedEventArgs e) => StepFound(-1);
    private void OnCloseFind(object sender, RoutedEventArgs e) => CloseFind();
    private void OnReplaceToggle(object sender, RoutedEventArgs e) { ShowReplace(ReplaceToggle.IsChecked == true); (ReplaceToggle.IsChecked == true ? ReplaceBox : FindBox).Focus(FocusState.Programmatic); }
    private void OnReplaceOne(object sender, RoutedEventArgs e) => ReplaceFound();
    private void OnFind(object sender, RoutedEventArgs e) => OpenFind(true);

    internal void StepFound(int by) { Editor.Step(by); ShowFound(); }
    internal void ReplaceFound() { Editor.ReplaceFound(ReplaceBox.Text); ShowFound(); }

    private void OnReplaceAll(object sender, RoutedEventArgs e) => ReplaceAllFound();
    internal void ReplaceAllFound()
    {
        var count = Editor.ReplaceAllFound(ReplaceBox.Text);
        ShowFound();
        if (count > 0) Say(count == 1 ? "Replaced 1 match" : $"Replaced {count} matches", Editor.Undo);
    }

    private void OnFindBarKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Escape) CloseFind();
        else if (e.Key == VirtualKey.Enter && e.OriginalSource == FindBox) StepFound(IsHeld(VirtualKey.Shift) ? -1 : 1);
        else if (e.Key == VirtualKey.Enter && e.OriginalSource == ReplaceBox) ReplaceFound();
        else if (e.Key == VirtualKey.F3) StepFound(IsHeld(VirtualKey.Shift) ? -1 : 1);
        else return;
        e.Handled = true;
    }
}
