using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Streams;
using Windows.System;

namespace NeatlyApp;

/// <summary>What a note can have besides its text: cards for the pages it links to, sketches, and a picture of itself to share.</summary>
public sealed partial class MainWindow
{
    // ---- Link previews -----------------------------------------------------------------------------

    private LinkPreviews? _previews;
    private (Note? Note, string Links, bool Shown, bool Dark) _linksShown;
    private CancellationTokenSource? _reading;
    /// <summary>Stands in for the internet in the checks.</summary>
    internal static HttpMessageHandler? AnyWeb;
    internal HttpMessageHandler? PreviewWeb { get; set { field = value; _previews = null; } } = AnyWeb;

    private LinkPreviews Pages => _previews ??= Store.Previews(async image =>
    {
        // Back here, because Windows' pictures want the thread they were asked for on.
        using var stream = new MemoryStream(image).AsRandomAccessStream();
        return await Shrink(stream, LinkPreviews.PictureSize);
    }, PreviewWeb);

    private void ShowPreviews(Note n)
    {
        var links = _settings.LinkPreviews && !Store.IsLocked(n) && !n.IsTrashed && !n.IsChecklist ? RichText.Links(n.Content).Take(LinkPreviews.Most).ToList() : [];
        var now = (n, string.Join("\n", links), n.ShowLinkPreviews, Dark);
        if (now == _linksShown) return;
        var opened = _linksShown.Note != n || _linksShown.Shown != n.ShowLinkPreviews || _linksShown.Dark != Dark;
        _linksShown = now;
        _reading?.Cancel();
        _reading = null;
        Previews.Visibility = links.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        PreviewScroll.Visibility = n.ShowLinkPreviews ? Visibility.Visible : Visibility.Collapsed;
        PreviewsHeading.Text = links.Count == 1 ? "1 link" : $"{links.Count} links";
        PreviewsSwitch.Content = n.ShowLinkPreviews ? "Hide previews" : "Show previews";
        PreviewRow.Children.Clear();
        if (links.Count == 0 || !n.ShowLinkPreviews) return;
        foreach (var url in links) PreviewRow.Children.Add(PreviewCard(url, _seenPages.GetValueOrDefault(url), alone: links.Count == 1));
        FitPreviews();
        _reading = new();
        _ = Read(links, opened ? 0 : 1200, _reading.Token); // A link that's still being typed isn't a page yet.
    }

    private async Task Read(List<string> links, int wait, CancellationToken stop)
    {
        try
        {
            await Task.Delay(wait, stop);
            await Task.WhenAll(links.Select(async (url, i) =>
            {
                var had = _seenPages.GetValueOrDefault(url);
                var found = await PageAt(Pages, url, stop);
                if (found == had) return; // It's already there.
                if (!stop.IsCancellationRequested && i < PreviewRow.Children.Count) { PreviewRow.Children[i] = PreviewCard(url, found, alone: links.Count == 1); FitPreviews(); }
            }));
        }
        catch (OperationCanceledException) { /* The links have changed, or another note is open. */ }
    }

    /// <summary>Pages that have been shown since Neatly opened, with their pictures ready, so they don't appear bit by bit each time.</summary>
    private readonly OrderedDictionary<string, SeenPage> _seenPages = [];

    private async Task<SeenPage> PageAt(LinkPreviews pages, string url, CancellationToken stop = default)
    {
        var found = await pages.Find(url, stop);
        if (_seenPages.TryGetValue(url, out var seen) && (seen.Page with { Picture = null }) == (found with { Picture = null, ImageUrl = null }) && seen.Size == (found.Picture?.Length ?? 0)) return seen;
        ImageBrush? picture = null; var ratio = 0.0;
        if (found.Picture is { } bytes)
            try
            {
                var bitmap = new BitmapImage();
                await bitmap.SetSourceAsync(new MemoryStream(bytes).AsRandomAccessStream());
                picture = new() { ImageSource = bitmap, Stretch = Stretch.UniformToFill };
                if (bitmap.PixelWidth >= 300 && bitmap.PixelHeight > 0) ratio = (double)bitmap.PixelWidth / bitmap.PixelHeight; // A smaller one is often only the site's logo, and would look blurred.
            }
            catch (Exception e) when (e is System.Runtime.InteropServices.COMException or ArgumentException) { /* A letter stands in for it. */ }
        stop.ThrowIfCancellationRequested();
        _seenPages.Remove(url);
        while (_seenPages.Count >= 60) _seenPages.RemoveAt(0); // Cards keep hold of the pictures they're showing.
        return _seenPages[url] = new(found with { Picture = null, ImageUrl = null }, picture, found.Picture?.Length ?? 0, ratio);
    }

    private readonly SemaphoreSlim _pageTurns = new(4);
    /// <summary>The page a card links to, or nothing if the card stops wanting it. A few at a time, so a long list doesn't open them all at once.</summary>
    private async Task<SeenPage?> PageFor(Note note, string url, Func<bool> wanted)
    {
        try
        {
            var pages = Pages;
            var writing = note == _note || _smalls.Exists(s => s.Note == note); // The address may not be finished.
            if (writing && !await Task.Run(() => pages.Knows(url))) await Task.Delay(1300);
            await _pageTurns.WaitAsync();
            try { return wanted() && _store != null && _settings.LinkPreviews ? await PageAt(pages, url) : null; }
            finally { _pageTurns.Release(); }
        }
        catch (Exception e) when (e is OperationCanceledException or ObjectDisposedException) { return null; }
    }

    /// <summary>A card is never wider than the page. With several, a little of the next one shows, so you can tell it's there.</summary>
    private void FitPreviews()
    {
        if (PreviewScroll.ActualWidth is var room and > 0)
            foreach (var b in PreviewRow.Children.OfType<Button>()) b.Width = PreviewRow.Children.Count == 1 ? Math.Min(400, room) : Math.Min(300, room - 40);
    }

    private Button PreviewCard(string url, SeenPage? seen, bool alone)
    {
        var page = seen?.Page;
        static Style Look(string key) => (Style)Application.Current.Resources[key];
        var host = Uri.TryCreate(url, UriKind.Absolute, out var at) ? LinkPreviews.Host(at) : url;
        var picture = new Border { Width = 56, Height = 56, CornerRadius = (CornerRadius)Application.Current.Resources["ControlCornerRadius"], Background = Themed("MintBrush"), Child = new TextBlock { Text = host[..1].ToUpperInvariant(), Style = Look("TitleText"), FontSize = 22, Foreground = Themed("OnMintBrush"), HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center } };
        if (seen?.Picture is { } drawn) (picture.Child, picture.Background) = (null, drawn);
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = {
            new TextBlock { Text = page?.Site is { Length: > 0 } s ? s : host, Style = Look("SmallText"), Foreground = Themed("TealBrush"), TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis },
            new TextBlock { Text = page?.Title ?? url[(url.IndexOf("://", StringComparison.Ordinal) + 3)..].TrimEnd('/'), Style = Look("BodyText"), FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, LineHeight = 18, MaxLines = page?.Description == null ? 2 : 1, TextWrapping = page?.Description == null ? TextWrapping.Wrap : TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis } } };
        if (page?.Description is { } about) words.Children.Add(new TextBlock { Text = about, Style = Look("SmallText"), TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis });
        Grid.SetColumn(words, 1);
        var b = new Button
        {
            Width = alone ? 400 : 300, Height = 74, Padding = new(8), HorizontalContentAlignment = HorizontalAlignment.Stretch, CornerRadius = (CornerRadius)Application.Current.Resources["OverlayCornerRadius"],
            Content = new Grid { ColumnSpacing = 12, ColumnDefinitions = { new() { Width = GridLength.Auto }, new() { Width = new(1, GridUnitType.Star) } }, Children = { picture, words } },
        };
        AutomationProperties.SetName(b, $"{page?.Title ?? host}, {host}. Opens in your browser.");
        ToolTipService.SetToolTip(b, url);
        b.Click += (_, _) => { if (at is { Scheme: "http" or "https" }) _ = Launcher.LaunchUriAsync(at); };
        var copy = new MenuFlyoutItem { Text = "Copy link", Icon = new FontIcon { Glyph = "\uE8C8" } };
        copy.Click += (_, _) => { var p = new DataPackage(); p.SetText(url); Clipboard.SetContent(p); Say("Link copied"); };
        b.ContextFlyout = new MenuFlyout { Items = { copy } };
        return b;
    }

    private void OnPreviewsSize(object sender, SizeChangedEventArgs e) => FitPreviews();

    private void OnPreviewsSwitch(object sender, RoutedEventArgs e) { if (_note is { } note) Act(note, () => Store.SetLinkPreviews(note, !note.ShowLinkPreviews)); }

    internal void PreviewsChanged() { if (!_settings.LinkPreviews) { _seenPages.Clear(); _ = Task.Run(Pages.Clear); } _linksShown = default; if (_note != null) ShowState(); Refresh(); }

    // ---- Sketches ----------------------------------------------------------------------------------

    internal SketchPad? Pad => PadHost.Children.OfType<SketchPad>().FirstOrDefault();

    private void OnSketch(object sender, RoutedEventArgs e) => Sketch();

    internal void Sketch()
    {
        if (_note is not { IsTrashed: false } note || Pad != null) return;
        SaveNow();
        var pad = new SketchPad(Dark) { Discard = () => Ask("Discard sketch?", "Your drawing won\u2019t be added to the note.", "Discard", ContentDialogButton.Close) };
        pad.Done += async picture =>
        {
            ClosePad();
            if (picture != null) await AddPhotos(note, [async () => { await Task.CompletedTask; return new MemoryStream(picture).AsRandomAccessStream(); }], sketch: true);
        };
        PadHost.Children.Add(pad);
        PadHost.Visibility = Visibility.Visible;
        Motion.Fade(PadHost);
    }

    private void ClosePad()
    {
        PadHost.Visibility = Visibility.Collapsed;
        PadHost.Children.Clear();
        if (_note is { IsChecklist: false }) Editor.FocusText(); else TitleBox.Focus(FocusState.Programmatic);
    }

    // ---- Sharing as a picture ------------------------------------------------------------------------

    private async void OnSharePicture(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        SaveNow();
        if (!ShareCard.Fits(note)) { Say(note.IsBlank ? "There\u2019s nothing in this note to share yet" : "This note is too long to fit in a picture"); return; }
        var form = await ShareForm(note);
        var dialog = new ContentDialog { Title = "Share as a picture", Content = form.Content, PrimaryButtonText = "Share", SecondaryButtonText = "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary };
        byte[]? picture = null;
        async void Take(ContentDialog d, ContentDialogButtonClickEventArgs a)
        {
            var wait = a.GetDeferral(); // It has to be on the screen to make a picture of it.
            try { picture = await form.Take(); }
            finally { wait.Complete(); }
        }
        dialog.PrimaryButtonClick += Take;
        dialog.SecondaryButtonClick += Take;
        var answer = await Show(dialog);
        if (picture == null) return;
        var name = FileName(note);
        if (answer == ContentDialogResult.Primary) await SharePicture(picture, name);
        else if (answer == ContentDialogResult.Secondary)
        {
            var picker = new FileSavePicker(AppWindow.Id) { SuggestedFileName = name, SuggestedStartLocation = PickerLocationId.PicturesLibrary };
            picker.FileTypeChoices.Add("Picture", [".png"]);
            if (await picker.PickSaveFileAsync() is not { } file) return;
            try { await File.WriteAllBytesAsync(file.Path, picture); Say($"Saved as {Path.GetFileName(file.Path)}"); }
            catch (Exception x) when (x is IOException or UnauthorizedAccessException) { Say(x.Message); }
        }
    }

    private static string FileName(Note note)
    {
        var name = new string([.. note.Title.Trim().Where(c => !char.IsControl(c) && !Path.GetInvalidFileNameChars().Contains(c))]).Trim(' ', '.');
        return name.Length == 0 ? "Neatly note" : name.Length > 60 ? name[..60].Trim() : name;
    }

    /// <summary>The picture with its choices, and a way to take it.</summary>
    internal async Task<(FrameworkElement Content, Func<Task<byte[]>> Take)> ShareForm(Note note)
    {
        var photo = note.Photos.Count > 0 ? await Decode(note.Photos[0], width: ShareCard.Width * 2) : null;
        var labels = note.LabelIds.Select(Store.LabelById).OfType<Label>().ToList();
        var place = new Border { HorizontalAlignment = HorizontalAlignment.Center };
        var view = new ScrollViewer { Content = place, MaxHeight = 420, Padding = new(0, 0, 14, 0) };
        var backdrop = new ToggleSwitch { Header = "Background", IsOn = true, OnContent = "", OffContent = "", MinWidth = 0 };
        var date = new ToggleSwitch { Header = "Date", IsOn = true, OnContent = "", OffContent = "", MinWidth = 0 };
        void Lay() => place.Child = ShareCard.Of(note, labels, photo, Dark, backdrop.IsOn, date.IsOn);
        backdrop.Toggled += (_, _) => Lay();
        date.Toggled += (_, _) => Lay();
        Lay();
        var copy = new Button { Content = "Copy", VerticalAlignment = VerticalAlignment.Bottom, Padding = new(18, 6, 18, 6), Margin = new(0, 0, 0, 4) };
        copy.Click += async (_, _) => { var png = await Take(); var p = new DataPackage(); p.SetBitmap(await Streamed(png)); Clipboard.SetContent(p); Clipboard.Flush(); copy.Content = "Copied"; };
        async Task<byte[]> Take()
        {
            // Three times the size, whatever this screen's scale is, so it's sharp on a phone.
            var (pixels, width, height) = await Picture.Of(place.Child, (int)Math.Round(ShareCard.Width * 3 / place.XamlRoot.RasterizationScale));
            return await Picture.Png(pixels, width, height);
        }
        return (new StackPanel { Spacing = 14, Width = ShareCard.Width + 20, Children = { view, new StackPanel { Orientation = Orientation.Horizontal, Spacing = 24, Children = { backdrop, date, copy } } } }, Take);
    }

    private static async Task<RandomAccessStreamReference> Streamed(byte[] bytes)
    {
        var stream = new InMemoryRandomAccessStream();
        await stream.WriteAsync(bytes.AsBuffer());
        stream.Seek(0);
        return RandomAccessStreamReference.CreateFromStream(stream);
    }

    /// <summary>Opens Windows' own sharing window. Apps are given a file, which is removed next time.</summary>
    private async Task SharePicture(byte[] picture, string name)
    {
        var folder = Path.Combine(Path.GetTempPath(), "Neatly shared");
        try
        {
            if (Directory.Exists(folder)) Directory.Delete(folder, true);
            Directory.CreateDirectory(folder);
            var path = Path.Combine(folder, name + ".png");
            await File.WriteAllBytesAsync(path, picture);
            var file = await StorageFile.GetFileFromPathAsync(path);
            var window = WinRT.Interop.WindowNative.GetWindowHandle(this);
            var manager = DataTransferManagerInterop.GetForWindow(window);
            void Give(DataTransferManager m, DataRequestedEventArgs e)
            {
                manager.DataRequested -= Give;
                e.Request.Data.Properties.Title = name;
                e.Request.Data.SetStorageItems((List<IStorageItem>)[file]);
                e.Request.Data.SetBitmap(RandomAccessStreamReference.CreateFromFile(file));
            }
            manager.DataRequested += Give;
            DataTransferManagerInterop.ShowShareUIForWindow(window);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException) { Say("Couldn\u2019t open sharing. Save the picture instead."); }
    }
}

/// <summary>A page a note links to, ready to show.</summary>
/// <param name="Ratio">The picture's width divided by its height, or 0 if there's none that can be shown large.</param>
public sealed record SeenPage(LinkPreview Page, ImageBrush? Picture, int Size, double Ratio);
