using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.Windows.Storage.Pickers;
using Neatly.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics.Imaging;
using Windows.Storage;
using Windows.Storage.Streams;
using Windows.System;

namespace NeatlyApp;

/// <summary>The open note's photos: above the text, as on Android. Click one to see it full size.</summary>
public sealed partial class MainWindow
{
    private const int PhotoHeight = 168;
    private static readonly string[] PhotoTypes = [".jpg", ".jpeg", ".png", ".webp", ".heic", ".gif", ".bmp"];
    private (Note? Note, string Names) _photosShown;

    private void BuildPhotos(bool afresh = false)
    {
        var names = _note?.Photos ?? [];
        var now = (_note, string.Join("|", names));
        if (now == _photosShown && !afresh) return;
        if (_photosShown.Note != _note) CloseViewer();
        _photosShown = now;
        PhotoStrip.Children.Clear();
        PhotoScroll.Visibility = names.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (_note is not { } note) return;
        for (var i = 0; i < names.Count; i++)
        {
            var (name, index) = (names[i], i);
            var image = new Image { Height = PhotoHeight, MaxWidth = 480, Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Center };
            var b = new Button { Content = image, Padding = new(0), CornerRadius = new(8), Height = PhotoHeight + 2, MinWidth = 72, Style = (Style)Application.Current.Resources["SubtleButtonStyle"] };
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
            if (!note.IsTrashed) { menu.Items.Add(new MenuFlyoutSeparator()); Add("Remove", "\uE74D", () => RemovePhoto(note, name)); }
            b.ContextFlyout = menu;
            PhotoStrip.Children.Add(b);
            _ = Fill(image, b, name);
        }
    }

    private async Task Fill(Image image, Button button, string name)
    {
        if (await Decode(name, (int)(PhotoHeight * (Root.XamlRoot?.RasterizationScale ?? 1))) is { } bitmap) { image.Source = bitmap; return; }
        button.Content = NoPhoto();
        button.Style = (Style)Application.Current.Resources["DefaultButtonStyle"];
        button.IsEnabled = !_sync.On;
        AutomationProperties.SetName(button, MissingText);
    }

    private string MissingText => _sync.On ? "This photo hasn't arrived yet" : "This photo is missing";
    private StackPanel NoPhoto() => new()
    {
        Spacing = 8, Padding = new(16), VerticalAlignment = VerticalAlignment.Center,
        Children = { new FontIcon { Glyph = "\uE8B9", FontSize = 24 }, new TextBlock { Text = MissingText, TextWrapping = TextWrapping.Wrap, MaxWidth = 150, HorizontalTextAlignment = TextAlignment.Center } },
    };

    /// <summary>Null if the photo isn't here or Windows can't show it.</summary>
    internal async Task<BitmapImage?> Decode(string name, int height = 0)
    {
        if (await Task.Run(() => Store.Photos.Read(name)) is not { } bytes) return null;
        try
        {
            var bitmap = new BitmapImage { DecodePixelHeight = height };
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

    internal void ShowPhoto(Note note, int index)
    {
        var flip = new FlipView { Background = null };
        foreach (var name in note.Photos)
        {
            var image = new Image { Stretch = Stretch.Uniform, Margin = new(48) };
            AutomationProperties.SetName(image, $"Photo {flip.Items.Count + 1} of {note.Photos.Count}");
            var page = new Grid { Children = { image } };
            flip.Items.Add(page);
            async Task Load() { if (await Decode(name) is { } b) image.Source = b; else page.Children[0] = NoPhoto(); }
            _ = Load();
        }
        flip.SelectedIndex = index;
        Viewer.Children.Insert(0, flip);
        Viewer.Visibility = Visibility.Visible;
        flip.Tapped += (_, e) => { if (e.OriginalSource is not Image) CloseViewer(); };
        flip.Focus(FocusState.Programmatic);
    }

    private void OnCloseViewer(object sender, RoutedEventArgs e) => CloseViewer();
    private void OnViewerKey(object sender, KeyRoutedEventArgs e) { if (e.Key == VirtualKey.Escape) { e.Handled = true; CloseViewer(); } }
    internal void CloseViewer()
    {
        if (Viewer.Visibility == Visibility.Collapsed) return;
        Viewer.Visibility = Visibility.Collapsed;
        Viewer.Children.RemoveAt(0);
        PhotoStrip.Children.OfType<Button>().FirstOrDefault()?.Focus(FocusState.Programmatic);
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

    internal async Task AddPhotos(Note note, List<Func<Task<IRandomAccessStream>>> pictures)
    {
        List<string> names = [];
        foreach (var open in pictures)
        {
            try
            {
                using var stream = await open();
                var image = await Shrink(stream);
                names.Add(await Task.Run(() => Store.Photos.Add(image)));
            }
            catch (Exception e) when (e is COMException or InvalidDataException or ArgumentException || IsStorageError(e)) { /* Counted below. */ }
        }
        // It may have been deleted while they were being read.
        if (names.Count > 0 && Store.Notes.Contains(note) && !note.IsTrashed && Act(note, () => Store.AddPhotos(note, names))) BuildPhotos();
        if (names.Count < pictures.Count) Say(pictures.Count == 1 ? "That photo couldn't be added" : $"{pictures.Count - names.Count} of the photos couldn't be added");
    }

    internal void RemovePhoto(Note note, string name)
    {
        var index = note.Photos.ToList().IndexOf(name);
        if (index < 0 || !Act(note, () => Store.RemovePhoto(note, name))) return;
        BuildPhotos();
        Say("Photo removed", () => { if (Store.Notes.Contains(note) && Act(note, () => Store.PutBackPhoto(note, name, index))) BuildPhotos(); });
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
    internal static async Task<byte[]> Shrink(IRandomAccessStream source)
    {
        var decoder = await BitmapDecoder.CreateAsync(source);
        var scale = Math.Min(1.0, 2048.0 / Math.Max(decoder.PixelWidth, decoder.PixelHeight));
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
