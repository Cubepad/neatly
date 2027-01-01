using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Neatly.Core;
using Windows.System;

namespace NeatlyApp;

/// <summary>Searching. It looks through every note, wherever you start it, and can be narrowed down with filters as on Android.</summary>
public sealed partial class MainWindow
{
    private SearchFilters _filters = new();
    private string _words = ""; // The words the list was last made for.
    private SearchScope? _scope; // Null until one is chosen: then it's the trash if that's where you are.

    private NoteType Type => (NoteType)Math.Max(0, Types.Items.IndexOf(Types.SelectedItem));
    private bool Searching => Search.Text.Trim().Length > 0 || _filters.IsActive || _scope is SearchScope.Archive or SearchScope.Trash;
    private SearchScope Scope => _scope ?? (_section == Section.Trash ? SearchScope.Trash : SearchScope.Everywhere);
    internal SearchFilters Filters => _filters with { Scope = Scope, Type = Type };

    /// <summary>Whether a note can be in the list as it is now, whatever the words being looked for.</summary>
    private bool Belongs(Note n) => Searching ? !Store.IsLocked(n) && new SearchFilters { Scope = Scope }.Allow(n) : InSection(n);

    private void StopSearching()
    {
        (_filters, _scope, _words) = (new(), null, "");
        Search.Text = "";
        Types.SelectedItem = Types.Items[0];
    }

    private void OnSearch(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args) { if (Search.Text.Trim() != _words) Look(); } // Windows says so a moment later, when it may have been dealt with.

    /// <summary>Shows what the words and filters find.</summary>
    private void Look()
    {
        _words = Search.Text.Trim();
        StopPicking();
        if (Searching)
        {
            if (_page != null) { ShowPage(null); BuildNav(); }
            CloseViewer(); CloseNote();
        }
        Refresh();
    }

    internal void Narrow(SearchFilters filters, SearchScope? scope)
    {
        (_filters, _scope) = (filters, scope);
        Look();
    }

    private void OnSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        if (_shown.Count == 0) return;
        if (_settings.NoteBeside && NoteList.SelectedItem == null) Open(_shown[0].Note);
        NoteList.Focus(FocusState.Keyboard);
    }

    private void OnSearchKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Escape && Searching) { StopSearching(); Refresh(); }
        else if (e.Key == VirtualKey.Down && _shown.Count > 0) NoteList.Focus(FocusState.Keyboard);
        else return;
        e.Handled = true;
    }

    private void OnTypeChanged(SelectorBar sender, SelectorBarSelectionChangedEventArgs args) => Refresh();
    private void OnResetFilters(object sender, RoutedEventArgs e) { Types.SelectedItem = Types.Items[0]; Narrow(new(), null); }

    private void OnFiltersOpening(object? sender, object e) => FilterFlyout.Content = new ScrollViewer { Content = FilterForm(), MaxHeight = 560, Margin = new(0, 0, -12, 0), Padding = new(0, 0, 12, 0) };

    internal StackPanel FilterForm()
    {
        var panel = new StackPanel { Width = 264 };
        TextBlock Heading(string text, double above = 12) => new() { Text = text, Style = (Style)Application.Current.Resources["SmallText"], Margin = new(0, above, 0, 2) };
        static IReadOnlySet<string> Toggled(IReadOnlySet<string> set, string key) => set.Contains(key) ? set.Where(k => k != key).ToHashSet() : [.. set, key];
        void Tick(string name, object content, bool on, Action<bool> change)
        {
            var c = new CheckBox { Content = content, IsChecked = on };
            AutomationProperties.SetName(c, name);
            c.Click += (_, _) => change(c.IsChecked == true);
            panel.Children.Add(c);
        }

        panel.Children.Add(Heading("Look in", 0));
        var where = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
        foreach (var (scope, name) in (ReadOnlySpan<(SearchScope, string)>)[(SearchScope.Everywhere, "Everywhere"), (SearchScope.Archive, "Archive"), (SearchScope.Trash, "Trash")])
        {
            var choice = new RadioButton { Content = name, GroupName = "scope", IsChecked = Scope == scope, MinWidth = 0 };
            choice.Click += (_, _) => Narrow(_filters, scope);
            where.Children.Add(choice);
        }
        panel.Children.Add(where);

        panel.Children.Add(Heading("Only show"));
        Tick("Pinned", "Pinned", _filters.Pinned, on => Narrow(_filters with { Pinned = on }, _scope));
        Tick("With a reminder", "With a reminder", _filters.Reminders, on => Narrow(_filters with { Reminders = on }, _scope));
        Tick("With a web link", "With a web link", _filters.Links, on => Narrow(_filters with { Links = on }, _scope));
        if (Store.Labels.Any())
        {
            panel.Children.Add(Heading("With any of these labels"));
            foreach (var label in Store.Labels) Tick(label.Name, LabelLook.Named(label, Dark), _filters.Labels.Contains(label.Id), _ => Narrow(_filters with { Labels = Toggled(_filters.Labels, label.Id) }, _scope));
        }
        panel.Children.Add(Heading("In any of these colours"));
        panel.Children.Add(Dots(_filters.Colors.Contains, key => Narrow(_filters with { Colors = Toggled(_filters.Colors, key) }, _scope)));
        return panel;
    }

    /// <summary>What the list is narrowed to, in words.</summary>
    internal string FilterText => string.Join(", ", ((IEnumerable<string>)
    [
        Scope == SearchScope.Archive ? "In the archive" : Scope == SearchScope.Trash ? "In the trash" : "",
        _filters.Pinned ? "pinned" : "", _filters.Reminders ? "with a reminder" : "", _filters.Links ? "with a web link" : "",
        string.Join(" or ", Store.Labels.Where(l => _filters.Labels.Contains(l.Id)).Select(l => l.Name)),
        string.Join(" or ", Palette.Colors.Where(c => _filters.Colors.Contains(c.Key)).Select(c => c.Key == "default" ? "no colour" : c.Name.ToLower())),
    ]).Where(s => s.Length > 0)) is { Length: > 0 } s ? char.ToUpper(s[0]) + s[1..] : "";

    private void ShowFilters()
    {
        var text = FilterText;
        FilterBanner.Visibility = Searching && text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        FilterWords.Text = text;
        var count = (_filters with { Scope = _scope ?? default }).Count;
        FilterBadge.Value = Math.Max(count, 0);
        FilterBadge.Visibility = count > 0 ? Visibility.Visible : Visibility.Collapsed;
        AutomationProperties.SetName(FilterButton, count > 0 ? $"Search filters, {count} on" : "Search filters");
    }
}
