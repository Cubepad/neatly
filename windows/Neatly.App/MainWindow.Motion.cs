using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using Neatly.Core;
using Windows.Foundation;

namespace NeatlyApp;

/// <summary>What moves in the window, and when. Motion.cs says how.</summary>
public sealed partial class MainWindow
{
    private bool _gliding, _revealing;
    private Note? _lead; // The note something was just done to. Its card passes over the others.

    /// <summary>Notes are objects: when the list changes, the cards that stay slide to their new places and new ones arrive.</summary>
    private void Glide(Action change)
    {
        if (_gliding || _page != null || !ListShown || !NoteList.IsLoaded) { change(); return; }
        _gliding = true;
        try
        {
            var before = Places();
            change();
            NoteList.UpdateLayout();
            var arriving = 0;
            foreach (var (key, (card, at)) in Places().OrderBy(p => p.Value.At.Y).ThenBy(p => p.Value.At.X))
            {
                Canvas.SetZIndex(card, key is NoteRow r && r.Note == (_lead ?? _note) ? 1 : 0);
                if (!before.TryGetValue(key, out var was)) Motion.Enter(card, 18, after: Searching ? 0 : 24 * Math.Min(arriving++, 9));
                else if (Math.Abs(was.At.X - at.X) + Math.Abs(was.At.Y - at.Y) > 1) Motion.Glide(card, was.At.X - at.X, was.At.Y - at.Y);
            }
        }
        finally { _gliding = false; }
    }

    /// <summary>The cards and headings that can be seen, and where they are.</summary>
    private Dictionary<object, (UIElement Card, Point At)> Places()
    {
        var places = new Dictionary<object, (UIElement, Point)>();
        if (NoteList.ItemsPanelRoot is not { } panel) return places;
        foreach (var card in panel.Children.OfType<ContentControl>())
        {
            if ((card.Content is RowGroup g ? g.Name : card.Content) is not { } key || card.ActualHeight == 0) continue;
            var at = card.TransformToVisual(NoteList).TransformPoint(default);
            if (at.Y < NoteList.ActualHeight && at.Y + card.ActualHeight > 0) places.TryAdd(key, (card, at));
        }
        return places;
    }

    /// <summary>The first time the window is shown, its cards are dealt out.</summary>
    private void DealCards(object sender, RoutedEventArgs e)
    {
        NoteList.Loaded -= DealCards;
        NoteList.UpdateLayout();
        var n = 0;
        foreach (var (card, _) in Places().Values.OrderBy(p => p.At.Y).ThenBy(p => p.At.X)) Motion.Enter(card, 24, after: 60 + 30 * Math.Min(n++, 9));
        Motion.Enter(SectionTitle, 8); Motion.Fade(SectionNote);
        if (NoteShown) Motion.Enter(Paper, 0, 28);
        if (Motion.On) foreach (var hidden in (UIElement[])[Viewer, Paper]) Motion.FadeWhenHidden(hidden);
    }

    private void OnCardOver(object sender, PointerRoutedEventArgs e) => LiftCard(sender, true);
    private void OnCardOut(object sender, PointerRoutedEventArgs e) => LiftCard(sender, false);

    /// <summary>A card rises a little under the pointer. Windows ignores this in the template's visual states, so it's done here.</summary>
    private static void LiftCard(object outside, bool up)
    {
        if (outside is Grid { Children: [Grid card, ..] }) card.Translation = up && Motion.On ? new(0, -2, 22) : new(0, 0, 6);
    }

    /// <summary>Where a note's card is, if it can be seen.</summary>
    private Rect? CardPlace(Note note)
    {
        if (!_rows.TryGetValue(note, out var row) || NoteList.ContainerFromItem(row) is not ListViewItem { ActualHeight: > 0 } card) return null;
        var place = card.TransformToVisual(Body).TransformBounds(new(0, 0, card.ActualWidth, card.ActualHeight));
        return place.Bottom > 0 && place.Top < Body.ActualHeight ? place : null;
    }

    /// <summary>
    /// Joins two views of one thing, so the first seems to become the second. Null if there's nothing to join.
    /// Not for cards: Windows fails if the list changes while one of its own is being joined to something.
    /// </summary>
    private static ConnectedAnimation? Lift(string name, UIElement? from)
    {
        if (from == null || !Motion.On) return null;
        var lift = ConnectedAnimationService.GetForCurrentView().PrepareToAnimate(name, from);
        lift.Configuration = new DirectConnectedAnimationConfiguration();
        return lift;
    }

    /// <summary>Shows that a note has opened. Between notes, the page moves the way you moved through the list.</summary>
    private void ShowOpening(Rect? card, bool fromNothing, int direction, bool tools)
    {
        if (card is { } from)
        {
            Paper.UpdateLayout();
            var at = Paper.TransformToVisual(Body).TransformPoint(default);
            Motion.Grow(Paper, new(from.X - at.X, from.Y - at.Y, from.Width, from.Height)); // The card opens out into the page.
            return;
        }
        if (Reading && fromNothing) { Motion.Enter(Paper, 24); return; }
        Motion.Enter(Page, 14 * direction);
        if (fromNothing) Motion.Fade(NoteBar);
        if (tools) Motion.Enter(ToolRow, 20, after: 60);
    }

    private int PlaceOf(Note? note) => note != null && _rows.TryGetValue(note, out var row) ? _shown.IndexOf(row) : -1;

    /// <summary>Changes the colours. The new ones spread out from what was clicked.</summary>
    internal async Task ChangeColours(FrameworkElement? from)
    {
        if (from == null || _revealing || !Motion.On || Palette.HighContrast) { ApplyColours(); return; }
        _revealing = true;
        try
        {
            var at = from.TransformToVisual(Shell).TransformPoint(new(from.ActualWidth / 2, from.ActualHeight / 2));
            var before = new RenderTargetBitmap();
            await before.RenderAsync(Shell);
            Before.Source = before;
            Before.Visibility = Visibility.Visible;
            var spread = Motion.Reveal(Shell, new Vector2((float)at.X, (float)at.Y));
            ApplyColours();
            await spread;
        }
        finally
        {
            Before.Visibility = Visibility.Collapsed;
            Before.Source = null;
            _revealing = false;
        }
    }

    /// <summary>Lets a card's new colour soak in. Only now, or cards would change colour as they're reused while scrolling.</summary>
    private void Soak(Note note)
    {
        if (!_rows.TryGetValue(note, out var row) || NoteList.ContainerFromItem(row) is not ListViewItem { ContentTemplateRoot: Border card }) return;
        card.BackgroundTransition = new BrushTransition { Duration = TimeSpan.FromMilliseconds(Motion.Travel) };
        var after = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(Motion.Travel + 60) };
        after.Tick += (_, _) => { after.Stop(); card.BackgroundTransition = null; };
        after.Start();
    }

#if DEBUG
    // For Pictures, which films what these do.
    internal void ShowLabel(string? name) { Go(name == null ? Section.Notes : Section.Label, name == null ? null : Store.FindLabel(name)!.Id); BuildNav(); OpenFirst(); }
    internal void Deal() => DealCards(this, new());
    internal IReadOnlyList<NoteRow> Rows => _shown;
    internal int Held => _cards.Count;
    internal bool ListReady => _scroller != null;
    internal void ScrollList(double by) => _scroller!.ChangeView(null, _scroller.VerticalOffset + by, null, true);
    internal double Scrolled => _scroller!.VerticalOffset;
    internal Note? Next(Note from, Windows.System.VirtualKey key) => (NextTo((ListViewItem)CardFor(from), key)?.Content as NoteRow)?.Note;
    internal Grid ViewerPane => Viewer;
    internal static bool ClickCloses(DependencyObject on, FlipView flip) => IsOutside(on, flip);
    internal int Across => Places().Where(p => p.Key is NoteRow).Select(p => Math.Round(p.Value.At.X)).Distinct().Count();
    internal bool CanSee(Note note) => _rows.TryGetValue(note, out var row) && NoteList.ContainerFromItem(row) != null;
    internal FrameworkElement CardFor(Note note) => (FrameworkElement)NoteList.ContainerFromItem(_rows[note]);
    internal void Hover(Note note, bool on)
    {
        var card = (Control)NoteList.ContainerFromItem(_rows[note]);
        VisualStateManager.GoToState(card, on ? "PointerOver" : "Normal", true);
        LiftCard(VisualTreeHelper.GetChild(card, 0), on);
    }
    internal void AddItemFirst() => AddItem(_note!, null, "Sand the doors");
    internal void ShowNothing() => Shut();
    internal bool SettingsShown => _page == Options;
    /// <summary>Makes the page arrive again before it has settled, and says where that leaves it.</summary>
    internal async Task<(double, float)> ArriveTwice()
    {
        Motion.Enter(Page, 28); await Task.Delay(50); Motion.Enter(Page, 28); await Task.Delay(700);
        return (Math.Round(Page.Opacity, 2), MathF.Round(Page.Translation.Y, 1));
    }
    internal (bool, double) SaidShown => (Toast.IsOpen, Math.Round(Toast.Opacity, 2));
    internal IReadOnlyList<Button> Photos => _photoButtons;
    internal bool PhotosDrawn => _photoButtons.All(b => b.Content is Border { Background: Microsoft.UI.Xaml.Media.ImageBrush });
    internal string PhotosSay => string.Join("\n", _photoButtons.SelectMany(SyncCheck.All<TextBlock>).Select(t => t.Text));
    internal bool BigPage(Note n) => _rows.TryGetValue(n, out var r) && r.HasBigPage == Visibility.Visible && r.PagePicture is ImageBrush;
    internal string PageOnCard(Note n) => _rows.TryGetValue(n, out var r) && r.HasPage == Visibility.Visible ? $"{r.Title}|{r.Preview}|{r.PageTitle}|{r.PageAbout}" : "";
    internal void Turn() => OnTurn(TurnButton, new());
    internal string TurnSays => TurnButton.Label;
    internal bool ShowsList => ChecklistScroll.Visibility == Visibility.Visible && Editor.Visibility == Visibility.Collapsed;
    internal bool HelpShown => _page == Guide;
    internal void OpenHelp() => Guide.OpenFirst();
    internal double HelpLeft => Math.Round(Guide.TopicsLeft, 1);
    internal SettingsPage SettingsPane => Options;
    internal string PreviewTexts => Previews.Visibility != Visibility.Visible ? "" : string.Join("\n", PreviewRow.Children.OfType<Button>().SelectMany(b => ((StackPanel)((Grid)b.Content).Children[1]).Children.OfType<TextBlock>()).Select(t => t.Text));
    internal bool PreviewsOpen => PreviewScroll.Visibility == Visibility.Visible;
    internal string? PreviewsAsk => PreviewsSwitch.Content as string;
    internal string PreviewPictures => string.Join(",", PreviewRow.Children.OfType<Button>().Select(b => ((Border)((Grid)b.Content).Children[0]).Background is ImageBrush { ImageSource: Microsoft.UI.Xaml.Media.Imaging.BitmapImage p } ? $"{p.PixelWidth}x{p.PixelHeight}" : "letter"));
    internal void TogglePreviews() => OnPreviewsSwitch(this, new());
    internal void ClickMenu(string name)
    {
        var item = Nav.MenuItems.Concat(Nav.FooterMenuItems).OfType<NavigationViewItem>().First(i => i.Content as string == name);
if (Nav.SelectedItem == (object)item) ShowListAgain(); else Nav.SelectedItem = item;
    }
    internal void PickTheme(string key) => Options.Pick(key);
    internal void TickLast() { for (var i = 0; i < 2; i++) TickItem(0); }
    internal void TickItem(int index)
    {
        var check = ItemRows[index].Check;
        ((Microsoft.UI.Xaml.Automation.Provider.IToggleProvider)new Microsoft.UI.Xaml.Automation.Peers.CheckBoxAutomationPeer(check).GetPattern(Microsoft.UI.Xaml.Automation.Peers.PatternInterface.Toggle)).Toggle();
    }
    /// <summary>The rows as they're shown: small letters are sub-items, and a star is a tick.</summary>
    internal string ItemsShown => string.Join(' ', ItemRows.Select(r => (r.Item.Indent > 0 ? r.Box.Text.ToLowerInvariant() : r.Box.Text.ToUpperInvariant()) + (r.Check.IsChecked == true ? "*" : "")));
    internal ItemRow ItemAt(int index) => ItemRows[index];
    internal ItemRow? ItemWithCursor => ItemRows.FirstOrDefault(r => r.Box.FocusState != FocusState.Unfocused);
    internal double ItemTop(int index) => ItemRows[index].TransformToVisual(ChecklistScroll).TransformPoint(default).Y + 10;
    internal string TicksShown => string.Concat(ItemRows.Select(r => r.Check.IsChecked == true ? 'x' : '-'));
#endif

    private void Celebrate(FrameworkElement from)
    {
        var at = from.TransformToVisual(Celebration).TransformPoint(new(10, 12));
        Motion.Celebrate(Celebration, new((float)at.X, (float)at.Y), Dark);
    }
}
