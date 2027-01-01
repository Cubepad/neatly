using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics.Imaging;
using Windows.Storage;
using Windows.Storage.Streams;
using Windows.System;

namespace NeatlyApp;

/// <summary>The open note's photos: the first across the top, the others small in its corner, as on Android. Click one to see it full size.</summary>
public sealed partial class MainWindow
{
    private const int ThumbWidth = 72, ThumbHeight = 54;
    private static readonly string[] PhotoTypes = [".jpg", ".jpeg", ".png", ".webp", ".heic", ".gif", ".bmp"];
    private (Note? Note, string Names) _photosShown;

    private void BuildPhotos(bool afresh = false)
    {
        var names = _note?.Photos ?? [];
        var now = (_note, string.Join("|", names));
        if (now == _photosShown && !afresh) return;
        if (_photosShown.Note != _note) CloseViewer();
        _photosShown = now;
        foreach (var b in _photoButtons) { Cover.Children.Remove(b); PhotoStrip.Children.Remove(b); }
        _photoButtons.Clear();
        Cover.Visibility = names.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        PhotoScroll.Visibility = names.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        FitCover();
        if (_note is not { } note) return;
        for (var i = 0; i < names.Count; i++)
        {
            var (name, index) = (names[i], i);
            var small = i == 0 ? new CornerRadius(0) : (CornerRadius)Application.Current.Resources["ControlCornerRadius"];
            var image = new Border { CornerRadius = small };
            var b = new Button
            {
                Content = image, CornerRadius = small, Padding = new(0), BorderThickness = new(0), Style = (Style)Application.Current.Resources["SubtleButtonStyle"],
                HorizontalAlignment = HorizontalAlignment.Stretch, VerticalAlignment = VerticalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch, VerticalContentAlignment = VerticalAlignment.Stretch,
            };
            if (i == 0) b.FocusVisualMargin = new(3); // There's no room for it outside.
            else (b.Width, b.Height, b.BorderThickness, b.BorderBrush, b.Background) = (ThumbWidth, ThumbHeight, new(2), new SolidColorBrush(Microsoft.UI.Colors.White), Themed("ChipBrush"));
            AutomationProperties.SetName(b, $"Photo {i + 1} of {names.Count}");
            b.Click += (_, _) => ShowPhoto(note, index);
            var menu = new MenuFlyout();
            void Add(string text, string glyph, Action action)
            {
                var item = new MenuFlyoutItem { Text = text, Icon = new FontIcon { Glyph = glyph } };
                item.Click += (_, _) => action();
                menu.Items.Add(item);
            }
            Add("View", "\uE740", () => ShowPhoto(note, index));
            Add("Save a copy", "\uE792", () => _ = SavePhoto(name));
            if (!note.IsTrashed && i > 0) Add("Make cover photo", "\uE734", () => MakeCover(note, name));
            if (!note.IsTrashed) { menu.Items.Add(new MenuFlyoutSeparator()); Add("Remove", "\uE74D", () => RemovePhoto(note, name)); }
            b.ContextFlyout = menu;
            _photoButtons.Add(b);
            if (i == 0) Cover.Children.Insert(0, b); else PhotoStrip.Children.Add(b);
            _ = Fill(image, b, name, cover: i == 0);
        }
    }

    /// <summary>The open note's photos in order, the cover first.</summary>
    private readonly List<Button> _photoButtons = [];

    /// <summary>The cover takes its share of the page's height, so there's always room to write under it.</summary>
    private void FitCover()
    {
        Cover.Height = Math.Round(Math.Clamp(Paper.ActualHeight * 0.32, 96, 300));
        PhotoScroll.MaxWidth = Math.Max(ThumbWidth, Paper.ActualWidth * 0.6);
    }

    private async Task Fill(Border image, Button button, string name, bool cover)
    {
        if (await Decode(name, cover ? 0 : (int)(ThumbHeight * 1.5 * (Root.XamlRoot?.RasterizationScale ?? 1))) is { } bitmap)
        {
            // A drawing is shown whole on its paper: with its edges cut off it might not make sense.
            var drawing = name.StartsWith("sk-", StringComparison.Ordinal);
            if (drawing) button.Background = new SolidColorBrush(SketchPad.Paper);
            image.Background = new ImageBrush { ImageSource = bitmap, Stretch = drawing && cover ? Stretch.Uniform : Stretch.UniformToFill };
            Motion.Fade(image);
            return;
        }
        button.Content = cover ? NoPhoto() : new FontIcon { Glyph = "\uE8B9", FontSize = 18, HorizontalAlignment = HorizontalAlignment.Center };
        button.IsEnabled = !_sync.On;
        AutomationProperties.SetName(button, MissingText);
    }

    private string MissingText => _sync.On ? "This photo hasn't arrived yet" : "This photo is missing";
    private StackPanel NoPhoto() => new()
    {
        Spacing = 8, Padding = new(16), VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center,
        Children = { new FontIcon { Glyph = "\uE8B9", FontSize = 24 }, new TextBlock { Text = MissingText, TextWrapping = TextWrapping.Wrap, MaxWidth = 150, HorizontalTextAlignment = TextAlignment.Center } },
    };

    /// <summary>Null if the photo isn't here or Windows can't show it.</summary>
    internal async Task<BitmapImage?> Decode(string name, int height = 0, int width = 0)
    {
        if (await Task.Run(() => Store.Photos.Read(name)) is not { } bytes) return null;
        try
        {
            var bitmap = new BitmapImage { DecodePixelHeight = height, DecodePixelWidth = width };
            await bitmap.SetSourceAsync(new MemoryStream(bytes).AsRandomAccessStream());
            return bitmap;
        }
        catch (Exception e) when (e is COMException or ArgumentException) { return null; }
    }

    internal void PhotosArrived(IReadOnlyList<string> names)
    {
        if (names.Count == 0) return;
        if (_note != null && _note.Photos.Any(names.Contains)) BuildPhotos(afresh: true);
        foreach (var (note, row) in _rows) if (note.Photos.Any(names.Contains)) row.ForgetPhoto();
        Refresh();
    }

    // ---- Full size -----------------------------------------------------------------------------

    private FlipView? Viewed => Viewer.Children[0] as FlipView;

    internal void ShowPhoto(Note note, int index)
    {
        CloseViewer();
        var names = note.Photos.ToList();
        var flip = new FlipView { Background = null };
        var lift = Lift("photo", ThumbOf(index)); // The photo grows from where it was.
        foreach (var _ in names)
        {
            var image = new Image { Stretch = Stretch.Uniform, Margin = new(48) };
            AutomationProperties.SetName(image, $"Photo {flip.Items.Count + 1} of {names.Count}");
            flip.Items.Add(new Grid { Children = { image } });
        }
        flip.SelectedIndex = index;

        // Only this photo and the ones either side, because each takes a lot of memory at full size.
        var loaded = new HashSet<int>();
        async Task Load(int i, ConnectedAnimation? grow = null)
        {
            if (i < 0 || i >= names.Count || !loaded.Add(i)) return;
            var page = (Grid)flip.Items[i];
            var photo = await Decode(names[i]);
            if (Viewed != flip || !loaded.Contains(i)) { grow?.Cancel(); return; }
            if (photo == null) { page.Children[0] = NoPhoto(); page.Children[0].SetValue(FrameworkElement.HorizontalAlignmentProperty, HorizontalAlignment.Center); grow?.Cancel(); return; }
            var image = (Image)page.Children[0];
            image.Source = photo;
            if (grow == null) return;
            flip.UpdateLayout();
            if (flip.SelectedIndex == i) grow.TryStart(image); else grow.Cancel();
        }
        void Turned()
        {
            var at = flip.SelectedIndex;
            if (at < 0) return;
            foreach (var i in loaded.Where(i => Math.Abs(i - at) > 2).ToList()) if (((Grid)flip.Items[i]).Children[0] is Image far) { far.Source = null; loaded.Remove(i); }
            for (var i = at - 1; i <= at + 1; i++) _ = Load(i);
            ViewerCount.Visibility = names.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
            ViewerCountText.Text = $"{at + 1} of {names.Count}";
        }

        Viewer.Children.Insert(0, flip);
        Viewer.Visibility = Visibility.Visible;
        Motion.Fade(Viewer);
        _ = Load(index, lift);
        Turned();
        flip.SelectionChanged += (_, _) => Turned();
        flip.Tapped += (_, e) => { if (IsOutside(e.OriginalSource, flip)) CloseViewer(); };
        flip.Loaded += (_, _) => flip.Focus(FocusState.Programmatic); // It can't have the keyboard until it's on the screen.
    }

    /// <summary>Whether a click was in the space around the photo, rather than on it or on one of the arrows.</summary>
    private static bool IsOutside(object clicked, FlipView flip)
    {
        for (var e = clicked as DependencyObject; e != null && e != flip; e = VisualTreeHelper.GetParent(e)) if (e is Image or ButtonBase) return false;
        return true;
    }

    private UIElement? ThumbOf(int index) => _photoButtons.ElementAtOrDefault(index) is { Content: Border { Background: ImageBrush } image } ? image : null;

    private void OnCloseViewer(object sender, RoutedEventArgs e) => CloseViewer();
    private void OnViewerKey(object sender, KeyRoutedEventArgs e) => e.Handled = ViewerKey(e.Key);

    internal bool ViewerKey(VirtualKey key)
    {
        if (Viewed is not { } flip) return false;
        var last = flip.Items.Count - 1;
        switch (key)
        {
            case VirtualKey.Escape: CloseViewer(); return true;
            case VirtualKey.Left or VirtualKey.Up or VirtualKey.PageUp: flip.SelectedIndex = Math.Max(0, flip.SelectedIndex - 1); return true;
            case VirtualKey.Right or VirtualKey.Down or VirtualKey.PageDown: flip.SelectedIndex = Math.Min(last, flip.SelectedIndex + 1); return true;
            case VirtualKey.Home: flip.SelectedIndex = 0; return true;
            case VirtualKey.End: flip.SelectedIndex = last; return true;
            default: return false;
        }
    }

    internal void CloseViewer()
    {
        if (Viewed is not { } flip) return;
        var at = flip.SelectedIndex;
        if (at > 0 && _photoButtons.ElementAtOrDefault(at) is { } b)
        {
            b.StartBringIntoView(new() { AnimationDesired = false }); // It may not be the one you opened.
            PhotoScroll.UpdateLayout();
        }
        var thumb = ThumbOf(at);
        var lift = thumb != null && (flip.SelectedItem as Grid)?.Children[0] is Image { Source: not null } seen ? Lift("photoBack", seen) : null;
        Viewer.Visibility = Visibility.Collapsed;
        Viewer.Children.Remove(flip);
        lift?.TryStart(thumb!);
        _photoButtons.ElementAtOrDefault(at)?.Focus(FocusState.Programmatic);
    }

    // ---- Adding, removing and saving -------------------------------------------------------------

    private async void OnAddPhoto(object sender, RoutedEventArgs e)
    {
        if (_note is not { } note) return;
        var picker = new FileOpenPicker(AppWindow.Id) { SuggestedStartLocation = PickerLocationId.PicturesLibrary };
        foreach (var t in PhotoTypes) picker.FileTypeFilter.Add(t);
        var files = await picker.PickMultipleFilesAsync();
        await AddPhotos(note, [.. files.Select(f => new Func<Task<IRandomAccessStream>>(async () => await (await StorageFile.GetFileFromPathAsync(f.Path)).OpenReadAsync()))]);
    }

    private void OnPhotoDrag(object sender, DragEventArgs e)
    {
        if (_note is not { IsTrashed: false } || !e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        e.AcceptedOperation = DataPackageOperation.Copy;
        e.DragUIOverride.Caption = "Add to note";
    }

    private async void OnPhotoDrop(object sender, DragEventArgs e)
    {
        if (_note is not { IsTrashed: false } note || !e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        var wait = e.GetDeferral();
        var files = (await e.DataView.GetStorageItemsAsync()).OfType<StorageFile>().Where(f => PhotoTypes.Contains(f.FileType.ToLowerInvariant())).ToList();
        wait.Complete();
        if (files.Count == 0) { Say("Only photos can be added to a note"); return; }
        await AddPhotos(note, [.. files.Select(f => new Func<Task<IRandomAccessStream>>(async () => await f.OpenReadAsync()))]);
    }

    private async void OnPhotoPasted(IRandomAccessStreamReference picture)
    {
        if (_note is { IsTrashed: false } note) await AddPhotos(note, [async () => await picture.OpenReadAsync()]);
    }

    internal async Task AddPhotos(Note note, List<Func<Task<IRandomAccessStream>>> pictures, bool sketch = false)
    {
        List<string> names = [];
        foreach (var open in pictures)
        {
            try
            {
                using var stream = await open();
                var image = await Shrink(stream);
                names.Add(await Task.Run(() => Store.AddPhoto(note, image, sketch)));
            }
            catch (Exception e) when (e is COMException or InvalidDataException or ArgumentException || IsStorageError(e)) { /* Counted below. */ }
        }
        // It may have been deleted while they were being read.
        if (names.Count > 0 && Store.Has(note) && !note.IsTrashed && Act(note, () => Store.AddPhotos(note, names))) BuildPhotos();
        if (names.Count < pictures.Count) Say(pictures.Count == 1 ? "That photo couldn't be added" : $"{pictures.Count - names.Count} of the photos couldn't be added");
    }

    internal void RemovePhoto(Note note, string name)
    {
        var index = note.Photos.ToList().IndexOf(name);
        if (index < 0 || !Act(note, () => Store.RemovePhoto(note, name))) return;
        BuildPhotos();
        Say("Photo removed", () => { if (Store.Has(note) && Act(note, () => Store.PutBackPhoto(note, name, index))) BuildPhotos(); });
    }

    internal void MakeCover(Note note, string name)
    {
        var before = note.Photos.ToList();
        if (!Act(note, () => Store.ArrangePhotos(note, [name, .. before.Where(p => p != name)]))) return;
        BuildPhotos();
        Say("Cover photo changed", () => { if (Store.Has(note) && Act(note, () => Store.ArrangePhotos(note, before))) BuildPhotos(); });
    }

    private async Task SavePhoto(string name)
    {
        if (Store.Photos.Read(name) is not { } image) { Say(MissingText); return; }
        var type = image[0] == 0xFF ? ".jpg" : ".png";
        var picker = new FileSavePicker(AppWindow.Id) { SuggestedFileName = "Photo" };
        picker.FileTypeChoices.Add("Picture", [type]);
        if (await picker.PickSaveFileAsync() is not { } file) return;
        try { await File.WriteAllBytesAsync(file.Path, image); Say($"Saved as {Path.GetFileName(file.Path)}"); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { Say(e.Message); }
    }

    /// <summary>
    /// The same as Android's ImageStore.compress: at most 2,048 pixels a side, as a JPEG, or a PNG if some
    /// of it is see-through. Saving it afresh leaves out where it was taken and other hidden details.
    /// </summary>
    internal static async Task<byte[]> Shrink(IRandomAccessStream source, int most = 2048)
    {
        var decoder = await BitmapDecoder.CreateAsync(source);
        var scale = Math.Min(1.0, (double)most / Math.Max(decoder.PixelWidth, decoder.PixelHeight));
        var transform = new BitmapTransform { ScaledWidth = Math.Max(1, (uint)(decoder.PixelWidth * scale)), ScaledHeight = Math.Max(1, (uint)(decoder.PixelHeight * scale)), InterpolationMode = BitmapInterpolationMode.Fant };
        var pixels = (await decoder.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Straight, transform, ExifOrientationMode.RespectExifOrientation, ColorManagementMode.ColorManageToSRgb)).DetachPixelData();
        var turned = decoder.OrientedPixelWidth != decoder.PixelWidth;
        var (width, height) = turned ? (transform.ScaledHeight, transform.ScaledWidth) : (transform.ScaledWidth, transform.ScaledHeight);
        var clear = await Task.Run(() => { for (var i = 3; i < pixels.Length; i += 4) if (pixels[i] < 255) return true; return false; });
        using var output = new InMemoryRandomAccessStream();
        var encoder = clear ? await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, output)
            : await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, output, new BitmapPropertySet { ["ImageQuality"] = new(0.88f, Windows.Foundation.PropertyType.Single) });
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, clear ? BitmapAlphaMode.Straight : BitmapAlphaMode.Ignore, width, height, 96, 96, pixels);
        await encoder.FlushAsync();
        var result = new byte[output.Size];
        output.Seek(0);
        await output.ReadAsync(result.AsBuffer(), (uint)result.Length, InputStreamOptions.None);
        return result;
    }
}
