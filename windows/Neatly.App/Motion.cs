using System.Numerics;
using Microsoft.UI.Composition;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Hosting;
using Microsoft.UI.Xaml.Media;
using Windows.UI.ViewManagement;

namespace NeatlyApp;

/// <summary>
/// How things move. Everything starts quickly and settles gently, and ends exactly where the layout put it, so an
/// animation that's interrupted or never runs changes nothing. With "Animation effects" off in Windows, things only fade.
/// </summary>
internal static class Motion
{
    private static readonly UISettings Windows = new();
    public static bool On => Windows.AnimationsEnabled;

    /// <summary>Milliseconds: a reply to a click, something arriving, something travelling.</summary>
    public const int Quick = 140, Arrive = 260, Travel = 340;

    private static Compositor Maker => CompositionTarget.GetCompositorForCurrentThread();
    private static CompositionEasingFunction Settle(Compositor c) => c.CreateCubicBezierEasingFunction(new(0.16f, 1), new(0.3f, 1));

    private static void Start(UIElement e, KeyFrameAnimation a, string target, int ms, int after)
    {
        a.Target = target;
        a.Duration = TimeSpan.FromMilliseconds(ms);
        a.DelayTime = TimeSpan.FromMilliseconds(after);
        a.DelayBehavior = AnimationDelayBehavior.SetInitialValueBeforeDelay;
        e.StartAnimation(a);
    }

    public static void Fade(UIElement e, int ms = Arrive, int after = 0)
    {
        var a = Maker.CreateScalarKeyFrameAnimation();
        a.InsertKeyFrame(0, 0);
        a.InsertKeyFrame(1, 1, Settle(Maker)); // Not its own opacity: after FadeOut that's nothing, so it would stay invisible.
        Start(e, a, "Opacity", ms, after);
    }

    /// <summary>Moves something to its place from this far away.</summary>
    public static void Glide(UIElement e, double dx, double dy, int ms = Travel, int after = 0)
    {
        if (!On) return;
        var a = Maker.CreateVector3KeyFrameAnimation();
        a.InsertKeyFrame(0, e.Translation + new Vector3((float)dx, (float)dy, 0));
        a.InsertKeyFrame(1, e.Translation, Settle(Maker));
        Start(e, a, "Translation", ms, after);
    }

    /// <summary>Fades something in while it moves a short way to its place.</summary>
    public static void Enter(UIElement e, double dy = 14, double dx = 0, int after = 0)
    {
        Fade(e, Arrive, On ? after : 0);
        Glide(e, dx, dy, Travel, after);
    }

    /// <summary>A small bounce that says "done".</summary>
    public static void Pop(FrameworkElement e, float from = 0.7f)
    {
        if (!On) return;
        e.CenterPoint = new((float)e.ActualWidth / 2, (float)e.ActualHeight / 2, 0);
        var a = Maker.CreateSpringVector3Animation();
        a.Target = "Scale";
        a.InitialValue = new(from, from, 1);
        a.FinalValue = Vector3.One;
        a.DampingRatio = 0.55f;
        a.Period = TimeSpan.FromMilliseconds(55);
        e.StartAnimation(a);
    }

    /// <summary>Turns something from upright to an angle, overshooting a little, as when cards are fanned out.</summary>
    public static void Swing(UIElement e, float degrees, int after)
    {
        e.Rotation = degrees;
        if (!On) return;
        var a = Maker.CreateSpringScalarAnimation();
        a.Target = "Rotation";
        a.InitialValue = 0;
        a.FinalValue = degrees;
        a.DampingRatio = 0.55f;
        a.Period = TimeSpan.FromMilliseconds(75);
        a.DelayTime = TimeSpan.FromMilliseconds(after);
        a.DelayBehavior = AnimationDelayBehavior.SetInitialValueBeforeDelay;
        e.StartAnimation(a);
    }

    /// <summary>Fades something out, then does <paramref name="then"/>. What comes next should fade it in again.</summary>
    public static void FadeOut(UIElement e, Action then)
    {
        var batch = Maker.CreateScopedBatch(CompositionBatchTypes.Animation);
        var a = Maker.CreateScalarKeyFrameAnimation();
        a.InsertKeyFrame(1, 0);
        Start(e, a, "Opacity", Quick, 0);
        batch.Completed += (_, _) => then();
        batch.End();
    }

    /// <summary>Fades something out whenever it's hidden. Whatever shows it has to fade it in.</summary>
    public static void FadeWhenHidden(UIElement e)
    {
        var a = Maker.CreateScalarKeyFrameAnimation();
        a.Target = "Opacity";
        a.InsertKeyFrame(1, 0);
        a.Duration = TimeSpan.FromMilliseconds(Quick);
        ElementCompositionPreview.SetImplicitHideAnimation(e, a);
    }

    /// <summary>Opens something out from a smaller place, measured from its own corner. What's in it isn't stretched.</summary>
    public static void Grow(FrameworkElement e, global::Windows.Foundation.Rect from)
    {
        Fade(e, Quick);
        if (!On) return;
        var visual = ElementCompositionPreview.GetElementVisual(e);
        var clip = Maker.CreateRectangleClip(0, 0, (float)from.Width, (float)from.Height, new(8), new(8), new(8), new(8));
        visual.Clip = clip;
        var batch = Maker.CreateScopedBatch(CompositionBatchTypes.Animation);
        foreach (var (side, to) in (ReadOnlySpan<(string, double)>)[("Right", e.ActualWidth), ("Bottom", e.ActualHeight)])
        {
            var a = Maker.CreateScalarKeyFrameAnimation();
            a.InsertKeyFrame(1, (float)to, Settle(Maker));
            a.Duration = TimeSpan.FromMilliseconds(Travel + 60);
            clip.StartAnimation(side, a);
        }
        batch.Completed += (_, _) => { if (visual.Clip == clip) visual.Clip = null; };
        batch.End();
        Glide(e, from.X, from.Y, Travel + 60);
    }

    /// <summary>Uncovers something in a circle that grows from a point.</summary>
    public static Task Reveal(FrameworkElement e, Vector2 from)
    {
        var done = new TaskCompletionSource();
        var visual = ElementCompositionPreview.GetElementVisual(e);
        var circle = Maker.CreateEllipseGeometry();
        circle.Center = from;
        visual.Clip = Maker.CreateGeometricClip(circle);
        var reach = new Vector2(Math.Max(from.X, (float)e.ActualWidth - from.X), Math.Max(from.Y, (float)e.ActualHeight - from.Y)).Length();
        var a = Maker.CreateVector2KeyFrameAnimation();
        a.InsertKeyFrame(0, Vector2.Zero);
        a.InsertKeyFrame(1, new(reach + 4), Maker.CreateCubicBezierEasingFunction(new(0.4f, 0), new(0.2f, 1)));
        a.Duration = TimeSpan.FromMilliseconds(560);
        var batch = Maker.CreateScopedBatch(CompositionBatchTypes.Animation);
        circle.StartAnimation("Radius", a);
        batch.Completed += (_, _) => { visual.Clip = null; done.TrySetResult(); };
        batch.End();
        return done.Task;
    }

    /// <summary>Throws little sheets of paper in the notes' colours into the air: Android's ConfettiBurst, from the same sums.</summary>
    public static void Celebrate(FrameworkElement over, Vector2 from, bool dark)
    {
        if (!On || Palette.HighContrast) return;
        var r = new Random();
        var all = Maker.CreateContainerVisual();
        var reach = (float)Math.Min(over.ActualWidth, over.ActualHeight) * 0.7f;
        var colours = Palette.Colors.Where(c => c.Chroma > 0.03).Select(c => Palette.Tone(c.Hue, Math.Max(c.Chroma, 0.1), dark ? 72 : 76)).ToList();
        var steady = Maker.CreateLinearEasingFunction();
        const int Steps = 14, Length = 1600;
        for (var n = 0; n < 42; n++)
        {
            float width = 6 + r.NextSingle() * 7, height = width * (1 + r.NextSingle() * 0.5f);
            var sheet = Maker.CreateRoundedRectangleGeometry(); sheet.Size = new(width, height); sheet.CornerRadius = new(2);
            var shape = Maker.CreateSpriteShape(sheet); shape.FillBrush = Maker.CreateColorBrush(colours[r.Next(colours.Count)]);
            var piece = Maker.CreateShapeVisual(); piece.Size = new(width, height); piece.CenterPoint = new(width / 2, height / 2, 0);
            piece.Shapes.Add(shape);
            var angle = (r.NextSingle() * 300 - 240) * MathF.PI / 180;
            var speed = 0.45f + r.NextSingle() * 0.75f;
            var across = MathF.Cos(angle);
            if (from.X < over.ActualWidth * 0.3) across = MathF.Abs(across) * 1.25f - 0.08f; // From near the edge, throw them into the page.

            var path = Maker.CreateVector3KeyFrameAnimation();
            for (var i = 0; i <= Steps; i++)
            {
                // Fast start, drag, then gravity takes over.
                var t = i / (float)Steps; var far = (1 - (1 - t) * (1 - t)) * speed * reach;
                path.InsertKeyFrame(t, new(from.X + across * far, from.Y + MathF.Sin(angle) * far + t * t * (float)over.ActualHeight * 0.45f, 0), steady);
            }
            var turn = Maker.CreateScalarKeyFrameAnimation(); turn.InsertKeyFrame(1, r.NextSingle() * 720 - 360, steady);
            var fade = Maker.CreateScalarKeyFrameAnimation(); fade.InsertKeyFrame(0, 1); fade.InsertKeyFrame(0.75f, 1, steady); fade.InsertKeyFrame(1, 0, steady);
            path.Duration = turn.Duration = fade.Duration = TimeSpan.FromMilliseconds(Length);
            path.DelayTime = turn.DelayTime = fade.DelayTime = TimeSpan.FromMilliseconds(r.Next(90));
            path.DelayBehavior = AnimationDelayBehavior.SetInitialValueBeforeDelay;
            all.Children.InsertAtTop(piece);
            piece.StartAnimation("Offset", path); piece.StartAnimation("RotationAngleInDegrees", turn); piece.StartAnimation("Opacity", fade);
        }
        ElementCompositionPreview.SetElementChildVisual(over, all);
        var clear = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(Length + 200) };
        clear.Tick += (_, _) =>
        {
            clear.Stop();
            if (ElementCompositionPreview.GetElementChildVisual(over) == all) ElementCompositionPreview.SetElementChildVisual(over, null);
        };
        clear.Start();
    }
}

/// <summary>Three little notes, fanned out like a hand of cards. Shown where there's no note to show.</summary>
public sealed partial class NoteFan : Grid
{
    private static readonly (string Colour, float Angle, float X, float Y)[] Places = [("lavender", -13, -46, 8), ("peach", 12, 46, 8), ("default", 0, 0, 0)];

    public NoteFan()
    {
        (Width, Height) = (230, 156);
        foreach (var (_, _, x, y) in Places)
            Children.Add(new Border { Width = 96, Height = 122, CornerRadius = new(8), BorderThickness = new(1), Padding = new(12, 14, 12, 12), CenterPoint = new(48, 150, 0), Translation = new(x, y, 12), Shadow = new ThemeShadow(), HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center });
        ActualThemeChanged += (_, _) => Colour();
        Loaded += (_, _) => { Colour(); Play(); };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
    }

    internal void Colour()
    {
        var dark = ActualTheme == ElementTheme.Dark;
        for (var i = 0; i < Places.Length; i++)
        {
            var card = (Border)Children[i];
            card.Background = Palette.Brush(Places[i].Colour, dark) ?? Palette.Theme("CardBrush", dark);
            card.BorderBrush = Palette.Theme("CardStrokeBrush", dark);
            Border Line(double width, double height, string brush, double strength = 1) => new() { Width = width, Height = height, CornerRadius = new(height / 2), HorizontalAlignment = HorizontalAlignment.Left, Background = Palette.Theme(brush, dark), Opacity = strength };
            var lines = new StackPanel { Spacing = 8, Children = { Line(46, 7, "TealBrush") } };
            // The one in front is a list with something ticked. It says what Neatly is for.
            if (i < 2) foreach (var w in (double[])[66, 58, 70, 34]) lines.Children.Add(Line(w, 4, "QuietBrush", 0.35));
            else foreach (var (w, done) in (ReadOnlySpan<(double, bool)>)[(44, true), (50, false), (32, false)])
                lines.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7, Children = {
                    new Border { Width = 12, Height = 12, CornerRadius = new(3), BorderThickness = new(done ? 0 : 1.5), BorderBrush = Palette.Theme("QuietBrush", dark), Background = done ? Palette.Theme("TealBrush", dark) : null,
                        Child = done ? new FontIcon { Glyph = "\uE73E", FontSize = 8, Foreground = Palette.Theme("CardBrush", dark) } : null },
                    Centred(Line(w, 4, "QuietBrush", done ? 0.2 : 0.35)) } });
            card.Child = lines;
        }
        static Border Centred(Border b) { b.VerticalAlignment = VerticalAlignment.Center; return b; }
    }

    internal void Play()
    {
        for (var i = 0; i < Places.Length; i++)
        {
            Motion.Swing(Children[i], Places[i].Angle, 90);
            Motion.Glide(Children[i], -Places[i].X, 10, 460, 90);
        }
        Motion.Fade(this);
    }
}
