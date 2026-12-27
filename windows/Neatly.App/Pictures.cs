#if DEBUG
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Neatly.Core;
using Windows.Graphics.Imaging;

namespace NeatlyApp;

/// <summary>Takes pictures of the app with made-up notes, to see how it looks: Neatly.exe --pictures folder</summary>
internal static class Pictures
{
    /// <summary>Windows leaves the material behind the window out of these, so they get a plain background in its place.</summary>
    public static async Task Take(UIElement what, string file)
    {
        if (what is Panel p) p.Background = Palette.Theme("DeskSolidBrush", p.ActualTheme == ElementTheme.Dark);
        var target = new RenderTargetBitmap(); await target.RenderAsync(what);
        var pixels = (await target.GetPixelsAsync()).ToArray();
        await File.WriteAllBytesAsync(file, await SyncCheck.Encode(pixels, target.PixelWidth, target.PixelHeight, BitmapAlphaMode.Premultiplied));
    }

    public static async Task Run(Action<MainWindow> opened, string to)
    {
        Directory.CreateDirectory(to);
        var folder = Path.Combine(Path.GetTempPath(), "neatly-pictures-" + Guid.NewGuid());
        try
        {
            var window = new MainWindow(folder); opened(window); window.Activate();
            var root = (FrameworkElement)window.Content; var store = window.Notes!;
            var scale = root.XamlRoot?.RasterizationScale ?? 1;
            void Size(int w, int h) => window.AppWindow.Resize(new((int)(w * scale), (int)(h * scale)));
            async Task Shot(string name) { await Task.Delay(250); await Take(root, Path.Combine(to, name + ".png")); }
            async Task Both(string name)
            {
                root.RequestedTheme = ElementTheme.Light; await Shot(name);
                root.RequestedTheme = ElementTheme.Dark; await Shot(name + "-dark");
                root.RequestedTheme = ElementTheme.Light;
            }
            await Task.Delay(300); scale = root.XamlRoot!.RasterizationScale; Size(1240, 800);
            await Both("empty");

            string home = store.AddLabel("Home").Id, work = store.AddLabel("Work").Id, travel = store.AddLabel("Travel").Id;
            store.AddLabel("Recipes");
            Note Text(string title, string text, string color, params string[] labels)
            {
                var n = store.Create(); (n.Title, n.Content, n.Color) = (title, text, color); store.Save(n);
                foreach (var l in labels) store.SetLabel(n, l, true);
                return n;
            }
            Note List(string title, string color, string[] items, int done, params string[] labels)
            {
                var n = store.Create(true); (n.Title, n.Color) = (title, color);
                for (var i = 0; i < items.Length; i++) { var item = i < n.Items.Count ? n.Items[i] : n.InsertItem(i); item.Text = items[i]; item.Checked = i < done; }
                store.Save(n);
                foreach (var l in labels) store.SetLabel(n, l, true);
                return n;
            }
            Text("Reading list", "The Overstory\nPiranesi\nA Psalm for the Wild-Built", "default");
            Text("", "Ask Sam about the spare key before Friday", "butter", home);
            var paint = List("Paint the hallway", "default", ["Measure the walls", "Buy primer", "Move the coat rack"], 3, home);
            Text("Standup", "**Shipped** the new onboarding\nNext: tidy up the settings page and write the release notes", "sky", work);
            var shop = List("Groceries", "mint", ["Oat milk", "Sourdough", "Tomatoes", "Basil", "Parmesan"], 2, home);
            var lake = Text("Weekend at the lake", "Cabin key is under the blue pot. Bring the big torch.", "default", travel);
            store.AddPhotos(lake, [store.Photos.Add(await Lake())]);
            var trip = Text("Lisbon in spring", "# Things to do\n- Tram 28 before breakfast\n- **Pastéis** in Belém, twice\n- Sunset at the *Miradouro da Graça*\n\n## Where we're staying\nA small flat near ==Alfama==, up four flights of stairs.\n> Pack light!\nWifi code: `alfama-1974` by the door\n\n1. Book the train to Sintra\n2. Check in online at https://flytap.com", "peach", travel, home);
            store.SetPinned(trip, true); store.SetPinned(shop, true);
            window.BuildNav(); window.SaveNow(); window.New(false); window.Trash(window.OpenNote!); // Shows everything above.
            window.Open(trip); await Both("note");
            window.Open(shop); await Both("list");
            window.Open(lake); await Both("photo");
            window.Open(paint); await Shot("done");
            window.ShowSync(true); await Both("sync"); window.ShowSync(false);
            window.ShowSettings(true); await Both("settings");
            window.ScrollSettings(700); await Shot("settings-2"); window.ScrollSettings(1500); await Shot("settings-3");
            window.ShowSettings(false);
            window.Open(trip); Size(860, 600); await Both("small");
            Size(1600, 1000); await Shot("large");
            window.Choices.Cards = CardLayout.One; window.LayOut(); Size(1240, 800); await Task.Delay(600); await Shot("one-column");
            window.PutBeside(false); window.Choices.Cards = CardLayout.Fill; window.LayOut(); await Both("hidden");
            window.Open(trip); await Shot("reading"); window.GoBack();
            window.PutBeside(true); window.Choices.Cards = CardLayout.Two; window.LayOut(); window.Open(trip);
            foreach (var theme in Themes.All)
            {
                window.Choices.Colours = theme; window.ApplyColours();
                if (theme.Key is "Neatly") continue;
                await Both("theme-" + theme.Key);
            }
            window.Choices.Colours = Themes.Find("Ocean"); window.Choices.PureBlack = true; window.Choices.Mode = ElementTheme.Dark; window.ApplyColours(); await Shot("black");
            window.ShowSettings(true); await Shot("settings-black");
            window.RequestClose();
        }
        catch (Exception ex) { await File.WriteAllTextAsync(Path.Combine(to, "problem.txt"), ex.ToString()); }
        try { Directory.Delete(folder, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* It's only in the temporary folder. */ }
        Environment.Exit(0);
    }

    /// <summary>A little landscape: sky, sun, hills and water.</summary>
    private static Task<byte[]> Lake()
    {
        const int w = 1200, h = 800; var p = new byte[w * h * 4];
        for (var y = 0; y < h; y++)
            for (var x = 0; x < w; x++)
            {
                double far = 390 - 70 * Math.Sin(x / 170.0) - 30 * Math.Sin(x / 61.0), near = 470 - 60 * Math.Sin(x / 230.0 + 2), t = y / (double)h;
                var sun = Math.Pow(x - 820, 2) + Math.Pow(y - 210, 2) < 4900;
                var (r, g, b) = y > 540 ? (90 + 60 * t + 8 * Math.Sin(y / 5.0), 150 + 30 * t, 175 + 10 * Math.Sin(y / 7.0)) : y > near ? (46, 92, 78.0) : y > far ? (98, 145, 135) : sun ? (255, 236, 190) : (250 - 60 * (1 - t), 200 + 40 * t, 190 + 30 * (1 - t));
                var i = (y * w + x) * 4;
                (p[i], p[i + 1], p[i + 2], p[i + 3]) = ((byte)b, (byte)g, (byte)r, 255);
            }
        return SyncCheck.Encode(p, w, h, BitmapAlphaMode.Straight);
    }
}
#endif
