#if DEBUG
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Neatly.Core;
using Windows.Graphics.Imaging;

namespace NeatlyApp;

/// <summary>
/// Takes pictures of the app with made-up notes, to see how it looks: Neatly.exe --pictures folder
/// Add "screens", "themes" or "film" for only some of them. The film shows how things move, a few frames of each.
/// </summary>
internal static class Pictures
{
    /// <summary>Windows leaves the material behind the window out of these, so they get a plain background in its place.</summary>
    public static async Task Take(UIElement what, string file)
    {
        var bare = what as Panel is { Background: null } none ? none : null;
        if (bare is { } p) p.Background = Palette.Theme("DeskSolidBrush", p.ActualTheme == ElementTheme.Dark);
        var target = new RenderTargetBitmap(); await target.RenderAsync(what);
        bare?.ClearValue(Panel.BackgroundProperty);
        var pixels = (await target.GetPixelsAsync()).ToArray();
        await File.WriteAllBytesAsync(file, await SyncCheck.Encode(pixels, target.PixelWidth, target.PixelHeight, BitmapAlphaMode.Premultiplied));
    }

    public static async Task Run(Action<MainWindow> opened, string to, string part)
    {
        Directory.CreateDirectory(to);
        var folder = Path.Combine(Path.GetTempPath(), "neatly-pictures-" + Guid.NewGuid());
        try
        {
            MainWindow.AnyWeb = new PretendWeb(await Lake(600, 400));
            var window = new MainWindow(folder); opened(window); window.Activate();
            var root = (FrameworkElement)window.Content; var store = window.Notes!;
            var scale = root.XamlRoot?.RasterizationScale ?? 1;
            void Size(int w, int h) => window.AppWindow.Resize(new((int)(w * scale), (int)(h * scale)));
            async Task Shot(string name) { await Task.Delay(450); // Until everything's stopped moving.
                 await Take(root, Path.Combine(to, name + ".png")); }
            async Task Both(string name)
            {
                root.RequestedTheme = ElementTheme.Light; await Shot(name);
                root.RequestedTheme = ElementTheme.Dark; await Shot(name + "-dark");
                root.RequestedTheme = ElementTheme.Light;
            }
            await Task.Delay(300); while (root.XamlRoot == null) await Task.Delay(50); scale = root.XamlRoot!.RasterizationScale; Size(1240, 800);
            bool Want(string p) => part == p || part == "all";
            if (Want("screens")) await Both("empty");

            string home = store.AddLabel("Home", "mint", "home").Id, work = store.AddLabel("Work", "sky", "work").Id, travel = store.AddLabel("Travel", "peach", "travel").Id;
            store.AddLabel("Recipes", "grape", "food"); store.AddLabel("Someday");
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
            store.AddPhotos(lake, [store.Photos.Add(await Lake()), store.Photos.Add(await Lake(700, 1050)), store.Photos.Add(await Lake(1500, 600))]);
            store.AddPhotos(Text("Phone wallpaper", "", "lavender"), [store.Photos.Add(await Lake(600, 1100))]);
            store.AddPhotos(Text("", "", "sky"), [store.Photos.Add(await Lake(900, 700))]);
            var only = Text("", "", "default"); store.AddPhotos(only, [store.Photos.Add(await Lake(1200, 800)), store.Photos.Add(await Lake())]); store.SetPinned(only, true);
            var trip = Text("Lisbon in spring", "# Things to do\n- Tram 28 before breakfast\n- **Pastéis** in Belém, twice\n- Sunset at the *Miradouro da Graça*\n\n## Where we're staying\nA small flat near ==Alfama==, up four flights of stairs.\n> Pack light!\nWifi code: `alfama-1974` by the door\n\n1. Book the train to Sintra\n2. Check in online at https://flytap.com", "peach", travel, home);
            store.SetPinned(trip, true); store.SetPinned(shop, true);
            var now = DateOnly.FromDateTime(DateTime.Now);
            shop.SetIndent(shop.Items[3], 1); (shop.Items[2].Due, shop.Items[4].Due) = (now.AddDays(1), now.AddDays(-1));
            shop.InsertItem(5).Text = "Olive oil, the good one from the market if they still have it"; shop.Items[5].Due = now.AddDays(12); store.Save(shop);
            window.BuildNav(); window.SaveNow(); window.New(false); window.Trash(window.OpenNote!); // Shows everything above.
            if (Want("screens") || part == "remind")
            {
                foreach (var set in (bool[])[false, true])
                {
                    store.SetReminder(trip, set ? NoteStore.Now + 90_000_000 : null, set ? "daily" : "none"); window.SaveNow(); window.Open(trip);
                    var ask = window.RemindMe(trip); ask.Hide(); await Task.Delay(400);
                    // Inside the window for a moment, because nothing that's open over it can be pictured while the PC is locked.
                    var inside = (ScrollViewer)ask.Content; ask.Content = null;
                    var panel = new Grid { Padding = new(16), Children = { inside }, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
                    ((Panel)root).Children.Add(panel); Canvas.SetZIndex(panel, 99); Grid.SetRowSpan(panel, 9); Grid.SetColumnSpan(panel, 9);
                    ((StackPanel)inside.Content).Children.OfType<Expander>().First().IsExpanded = set;
                    foreach (var dark in (bool[])[false, true]) { root.RequestedTheme = dark ? ElementTheme.Dark : ElementTheme.Light; await Task.Delay(500); await Take(panel, Path.Combine(to, $"remind{(set ? "-set" : "")}{(dark ? "-dark" : "")}.png")); }
                    root.RequestedTheme = ElementTheme.Light; ((Panel)root).Children.Remove(panel);
                }
                store.SetReminder(trip, null);
            }
            // What a flyout or dialog holds, inside the window for a moment.
            async Task Inset(Func<FrameworkElement> make, string name)
            {
                foreach (var dark in (bool[])[false, true])
                {
                    root.RequestedTheme = dark ? ElementTheme.Dark : ElementTheme.Light; await Task.Delay(100);
                    var panel = new Grid { Padding = new(20), Children = { make() }, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
                    ((Panel)root).Children.Add(panel); Canvas.SetZIndex(panel, 99); Grid.SetRowSpan(panel, 9); Grid.SetColumnSpan(panel, 9);
                    await Task.Delay(500); await Take(panel, Path.Combine(to, $"{name}{(dark ? "-dark" : "")}.png"));
                    ((Panel)root).Children.Remove(panel);
                }
                root.RequestedTheme = ElementTheme.Light;
            }
            if (Want("screens") || part == "find")
            {
                window.Open(trip); await Both("labels");
                await Inset(() => window.LabelForm(store.LabelById(travel)).Content, "label-form");
                window.PickWith(shop, false); window.PickWith(only, false); await Both("picking");
                await Inset(() => { var t = window.LabelTicks(window.Picks, _ => false); t.Width = 240; return t; }, "pick-labels");
                window.StopPicking(); await Task.Delay(300);
                var hotel = Text("Hotel notes", "Ask about a late check-out.\nIt's ten minutes from the station, see [[Lisbon in spring]] for the rest.\nThe late train is the last one.", "sky", travel); window.SaveNow();
                window.Open(hotel); var ed = window.TextEditor; ed.FocusText(); await Task.Delay(300); ed.Box.Document.Selection.SetRange(27, 27); ed.Box.Document.Selection.TypeText(" See [["); await Task.Delay(300); await Both("link-list");
                ed.Undo(); ed.Box.Document.Selection.SetRange(75, 75); await Task.Delay(300); await Shot("link-open");
                window.OpenFind(true); window.FindWords.Text = "late"; window.ReplaceWords.Text = "early"; await Task.Delay(300); window.StepFound(1); await Both("find");
                Size(860, 600); await Shot("find-small"); Size(1240, 800); window.CloseFind(); window.Open(trip); await Both("linked-from");
                store.SaveTemplate(shop, "Weekly shop"); store.SaveTemplate(hotel, "Hotel"); await Inset(() => window.TemplateCards(_ => { }), "templates");
                store.DeleteForever([hotel]); window.SaveNow(); window.GoHome(); window.Open(trip);
                window.SearchBox.Text = "a"; await Both("search");
                window.Narrow(new() { Labels = new HashSet<string> { home, travel }, Colors = new HashSet<string> { "mint", "peach" }, Pinned = true }, null); await Both("search-filters");
                await Inset(window.FilterForm, "filter-form");
                window.SearchBox.Text = "zebra"; await Shot("search-nothing");
                window.Narrow(new(), null); window.SearchBox.Text = ""; await Task.Delay(200);
                Size(860, 600); window.Narrow(new() { Links = true }, null); await Shot("search-small"); window.PickAll(); await Shot("picking-small"); window.StopPicking(); window.Narrow(new(), null); Size(1240, 800);
            }
            if (part == "history")
            {
                window.Open(trip); await window.PressHistory(); await Task.Delay(700); await Shot("none");
                await Task.Delay(9000); await window.PressHistory(); await Task.Delay(700); await Shot("again");
                window.UndoLast(); window.ShowHelp(); await Shot("help-1"); window.OpenHelp(); await Shot("help-2");
            }
            if (part == "locked")
            {
                Hello.Pretend = _ => (HelloAnswer.Yes, [1, 2, 3]);
                window.GoToLocked(); await Both("locked-none");
                var code = store.MakeVault([1, 2, 3]); await Inset(() => { var f = window.CodeForm(code); f.Width = 400; return f; }, "code");
                window.GoToLocked(); await Both("locked-empty"); store.Lock(trip, false); store.Lock(shop, false); window.GoToLocked(); window.Open(trip); await Both("locked-open"); Size(860, 600); await Shot("locked-open-small");
                window.ShutLocked(); await Shot("locked-shut-small"); Size(1240, 800); await Both("locked-shut");
            }
            if (part == "more")
            {
                window.PreviewWeb = new PretendWeb(await Lake(600, 400));
                var links = Text("Trip links", "Look at these before we book:\nhttps://example.com/cabins\nhttps://trains.example.org/timetable\nhttps://gone.example.net/page", "default", travel);
                Text("", "https://example.com/cabins", "mint"); Text("Ask Sam", "https://example.com/lake", "default"); Text("", "https://trains.example.org/t", "default");
                window.SaveNow(); window.Open(links); root.RequestedTheme = ElementTheme.Light; await Task.Delay(1500); await Both("previews");
                Size(860, 600); await Shot("previews-small"); Size(1240, 800);
                window.Sketch(); await Both("sketch-empty"); var pad = window.Pad!; await Doodle(pad); await Both("sketch"); Size(860, 600); await Shot("sketch-small"); Size(1240, 800); await Task.Delay(400);
                await pad.Finish(); await Task.Delay(1200); await Shot("sketched");
                root.RequestedTheme = ElementTheme.Dark; await Task.Delay(300); window.Sketch(); await Doodle(window.Pad!); await Task.Delay(400); await Take(root, Path.Combine(to, "sketch-in-dark.png")); await window.Pad!.Finish(); await Task.Delay(600); root.RequestedTheme = ElementTheme.Light;
                window.Open(trip); await Task.Delay(300); await ShareOf(trip, "share-text"); await ShareOf(shop, "share-list"); await ShareOf(lake, "share-photo");
                foreach (var n in (Note[])[lake, shop]) { window.KeepOnTop(n); await Task.Delay(700); await Take(window.Smalls[^1].Content, Path.Combine(to, $"small-{n.Title.Split(' ')[0]}.png")); }
                root.RequestedTheme = ElementTheme.Dark; window.SaveNow(); await Task.Delay(300); foreach (var s in window.Smalls.ToList()) { s.Dress(); await Task.Delay(200); await Take(s.Content, Path.Combine(to, $"small-{s.Title.Split(' ')[0]}-dark.png")); s.Shut(); }
                root.RequestedTheme = ElementTheme.Light; window.QuickNote(); await Task.Delay(600); await Take(window.Smalls[0].Content, Path.Combine(to, "quick.png")); window.Smalls[0].Shut();
                window.ShowHelp(); await Both("help"); window.ShowSettings(true); await Task.Delay(300);
                window.Choices.BackupTo = @"C:\Users\Sam\OneDrive\Neatly backups"; window.Choices.SetBackupPassword("a pretend one"); window.Choices.BackupEvery = 1; window.Choices.BackedUpAt = DateTimeOffset.Now.AddHours(-3); window.SettingsPane.Update();
                window.SettingsPane.KeepTheme(new("my-1", "Fuchsia Pop", 330, 0.18)); await Both("my-theme"); window.ScrollSettings(1500); await Both("backups"); window.ScrollSettings(0);
                await Inset(() => new ThemeForm(null), "theme-form"); window.Choices.Colours = Themes.All[0]; window.ApplyColours();

                async Task ShareOf(Note n, string name)
                {
                    var form = await window.ShareForm(n); root.RequestedTheme = ElementTheme.Dark; await Task.Delay(50); var next = await window.ShareForm(n); root.RequestedTheme = ElementTheme.Light; await Task.Delay(50); var forms = new Queue<FrameworkElement>([form.Content, next.Content]);
                    await Inset(forms.Dequeue, name);
                    var panel = new Grid { Children = { (await window.ShareForm(n)) is var last ? last.Content : null! } }; ((Panel)root).Children.Add(panel); await Task.Delay(500);
                    await File.WriteAllBytesAsync(Path.Combine(to, name + "-result.png"), await last.Take()); ((Panel)root).Children.Remove(panel);
                }
            }
            if (Want("film")) await Film(window, to, trip, shop, lake, paint);
            if (Want("screens")) {
            window.Open(trip); await Both("note");
            window.Open(shop); await Both("list");
            window.StartDrag(shop, window.ItemAt(0), window.ItemTop(0)); window.DragTo(window.ItemTop(0) + 90); await Both("list-drag"); window.LetGo();
            var menu = window.PickDue(shop, window.ItemAt(0)); await Task.Delay(500); await Take((FrameworkElement)menu.Content, Path.Combine(to, "list-due.png")); menu.Hide();
            long In(double hours) => NoteStore.Now + (long)(hours * 3_600_000);
            store.SetReminder(lake, In(-3)); store.SetReminder(trip, In(0.5)); store.SetReminder(shop, In(20), "weekly"); store.SetReminder(paint, In(90)); window.Open(trip); window.GoToReminders(); window.GoHome();
            window.Open(shop); await Both("reminder");
            window.GoToReminders(); await Both("reminders"); window.GoHome();
            foreach (var n in (Note[])[lake, trip, shop, paint]) store.SetReminder(n, null);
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
            window.Open(trip); await Shot("reading"); window.CloseNote();
            window.PutBeside(true); window.Choices.Cards = CardLayout.Two; window.LayOut(); }
            window.Open(trip);
            if (Want("themes")) {
            foreach (var theme in Themes.All)
            {
                window.Choices.Colours = theme; window.ApplyColours();
                if (theme.Key is "Neatly") continue;
                await Both("theme-" + theme.Key);
            }
            window.Choices.Colours = Themes.Find("Ocean"); window.Choices.PureBlack = true; window.Choices.Mode = ElementTheme.Dark; window.ApplyColours(); await Shot("black");
            window.ShowSettings(true); await Shot("settings-black"); }
            window.RequestClose();
        }
        catch (Exception ex) { await File.WriteAllTextAsync(Path.Combine(to, "problem.txt"), ex.ToString()); }
        try { Directory.Delete(folder, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* It's only in the temporary folder. */ }
        Environment.Exit(0);
    }

    // ---- Film --------------------------------------------------------------------------------

    [StructLayout(LayoutKind.Sequential)] private struct Box { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] private struct Header { public int Size, Width, Height; public short Planes, Bits; public int Compression, ImageSize, X, Y, Used, Important; }
    [DllImport("user32.dll")] private static extern bool GetWindowRect(nint window, out Box box);
    [DllImport("user32.dll")] private static extern bool PrintWindow(nint window, nint to, uint flags);
    [DllImport("gdi32.dll")] private static extern nint CreateCompatibleDC(nint like);
    [DllImport("gdi32.dll")] private static extern nint CreateDIBSection(nint dc, in Header header, uint use, out nint bits, nint section, uint offset);
    [DllImport("gdi32.dll")] private static extern nint SelectObject(nint dc, nint thing);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(nint thing);
    [DllImport("gdi32.dll")] private static extern bool DeleteDC(nint dc);

    /// <summary>The window exactly as Windows shows it, with shadows and halfway through moving. RenderTargetBitmap has neither.</summary>
    private static (byte[] Pixels, int Width, int Height) Grab(nint window)
    {
        GetWindowRect(window, out var box); int w = box.Right - box.Left, h = box.Bottom - box.Top;
        var dc = CreateCompatibleDC(0);
        var bitmap = CreateDIBSection(dc, new Header { Size = Marshal.SizeOf<Header>(), Width = w, Height = -h, Planes = 1, Bits = 32 }, 0, out var bits, 0, 0);
        var was = SelectObject(dc, bitmap);
        PrintWindow(window, dc, 2); // Everything, including what the graphics card draws.
        var pixels = new byte[w * h * 4]; Marshal.Copy(bits, pixels, 0, pixels.Length);
        for (var i = 3; i < pixels.Length; i += 4) pixels[i] = 255;
        SelectObject(dc, was); DeleteObject(bitmap); DeleteDC(dc);
        return (pixels, w, h);
    }

    [DllImport("user32.dll")] private static extern bool ClientToScreen(nint window, ref Windows.Graphics.PointInt32 point);

    /// <summary>A little drawing of a cabin under the sun.</summary>
    internal static Task Doodle(SketchPad pad)
    {
        static Windows.Foundation.Point[] Arc(double x, double y, double r, double from, double to) => [.. Enumerable.Range(0, 25).Select(i => from + (to - from) * i / 24).Select(a => new Windows.Foundation.Point(x + r * Math.Cos(a), y + r * Math.Sin(a)))];
        pad.Draw([new(300, 380), new(300, 260), new(400, 180), new(500, 260), new(500, 380), new(300, 380)], 0, 1);
        pad.Draw([new(380, 380), new(380, 310), new(425, 310), new(425, 380)], 1, 0);
        pad.Draw(Arc(620, 160, 40, 0, Math.Tau), 6, 2); pad.Draw([new(620, 160)], 4, 2);
        pad.Draw([.. Enumerable.Range(0, 60).Select(i => new Windows.Foundation.Point(200 + i * 8, 400 + 8 * Math.Sin(i / 3.0)))], 3, 1);
        return Task.CompletedTask;
    }

    /// <summary>Two pages and one that isn't there.</summary>
    internal sealed class PretendWeb(byte[] picture) : HttpMessageHandler
    {
        public int Asked;
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage r, CancellationToken stop)
        {
            Interlocked.Increment(ref Asked);
            static HttpResponseMessage Page(string html) => new() { Content = new StringContent(html, System.Text.Encoding.UTF8, "text/html") };
            return Task.FromResult((r.RequestUri!.Host, r.RequestUri.AbsolutePath) switch
            {
                (_, "/lake.png") => new() { Content = new ByteArrayContent(picture) },
                ("example.com", _) => Page("<meta property='og:title' content='Lakeside cabins for two to six people'><meta property='og:description' content='Wood stoves, rowing boats and no wifi. Open from April.'><meta property='og:site_name' content='Cabin Club'><meta property='og:image' content='/lake.png'>"),
                ("trains.example.org", _) => Page("<title>Timetable: every train this spring, with changes at weekends</title>"),
                _ => new(System.Net.HttpStatusCode.NotFound),
            });
        }
    }

    /// <summary>What's really on the screen where something is, to compare with later. Its properties can say one thing and Windows show another.</summary>
    internal static byte[] Look(Window window, FrameworkElement e)
    {
        var handle = WinRT.Interop.WindowNative.GetWindowHandle(window);
        var (pixels, width, height) = Grab(handle);
        GetWindowRect(handle, out var box); var inside = new Windows.Graphics.PointInt32(); ClientToScreen(handle, ref inside);
        var place = e.TransformToVisual(null).TransformBounds(new(0, 0, e.ActualWidth, e.ActualHeight)); var scale = e.XamlRoot.RasterizationScale;
        int left = (int)(place.Left * scale) + inside.X - box.Left, right = Math.Min(width, left + (int)(place.Width * scale)), top = (int)(place.Top * scale) + inside.Y - box.Top, bottom = Math.Min(height, top + (int)(place.Height * scale));
        using var seen = new MemoryStream();
        for (var y = Math.Max(0, top); y < bottom; y++) seen.Write(pixels.AsSpan((y * width + left) * 4, (right - left) * 4));
        return seen.ToArray();
    }

    /// <summary>Whether two looks are the same to a person. Windows can smooth a letter differently the second time it draws it.</summary>
    internal static bool Same(byte[] a, byte[] b)
    {
        if (a.Length != b.Length) return false;
        var different = 0;
        for (var i = 0; i < a.Length; i += 4) if (!a.AsSpan(i, 4).SequenceEqual(b.AsSpan(i, 4))) different++;
        return different < a.Length / 4 / 200; // Half a percent. The outline alone is several.
    }

    private static async Task Film(MainWindow window, string to, Note trip, Note shop, Note lake, Note paint)
    {
        var handle = WinRT.Interop.WindowNative.GetWindowHandle(window);
        async Task Scene(string name, Action action, int ms = 420, int wait = 700)
        {
            await Task.Delay(wait);
            var clock = System.Diagnostics.Stopwatch.StartNew();
            action();
            var began = clock.ElapsedMilliseconds; // How long the window was too busy to draw.
            var frames = await Task.Run(() =>
            {
                var all = new List<(long At, (byte[] Pixels, int Width, int Height) Frame)>();
                while (clock.ElapsedMilliseconds < ms) { all.Add((clock.ElapsedMilliseconds, Grab(handle))); Thread.Sleep(20); }
                Thread.Sleep(Math.Max(0, 900 - ms)); all.Add((9999, Grab(handle)));
                return all;
            });
            foreach (var (at, f) in frames.Where((_, i) => i % Math.Max(1, frames.Count / 7) == 0 || i == frames.Count - 1))
                await File.WriteAllBytesAsync(Path.Combine(to, $"film-{name}-{at:0000}.png"), await SyncCheck.Encode(f.Pixels, f.Width, f.Height, BitmapAlphaMode.Straight));
            await File.AppendAllTextAsync(Path.Combine(to, "film.txt"), $"{name}: busy {began} ms, {frames.Count} frames\n");
        }
        window.Choices.Mode = ElementTheme.Light; window.ApplyColours();
        window.Open(trip);
        await Scene("deal", window.Deal, 700);
        await Scene("hover", () => window.Hover(shop, true), 300); window.Hover(shop, false);
        await Scene("open", () => window.Open(lake));
        await Scene("pin", () => window.SetPinned(lake, true));
        await Scene("section", () => window.ShowLabel("Home"));
        await Scene("section-back", () => window.ShowLabel(null));
        await Scene("trash", () => window.Trash(shop));
        window.UndoLast(); window.Open(paint); window.ShowSettings(true);
        await Scene("theme", () => window.PickTheme("Ember"), 700, 900);
        window.PickTheme("Neatly"); await Task.Delay(900);
        await Scene("settings-close", () => window.ShowSettings(false));
        window.Open(paint); await Scene("done", window.TickLast, 1300);
        await Scene("add", window.AddItemFirst);
        await Scene("empty", window.ShowNothing, 700);
        await Scene("hide", () => window.PutBeside(false));
        await Scene("read", () => window.Open(trip));
        await Scene("back", window.CloseNote);
        await Scene("show", () => window.PutBeside(true));
        window.Open(lake); await Scene("photo", () => window.ShowPhoto(lake, 0), 600);
        await Scene("photo-close", window.CloseViewer);
        window.SetPinned(lake, false);
    }

    /// <summary>A little landscape: sky, sun, hills and water.</summary>
    private static Task<byte[]> Lake(int w = 1200, int h = 800)
    {
        var p = new byte[w * h * 4];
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
