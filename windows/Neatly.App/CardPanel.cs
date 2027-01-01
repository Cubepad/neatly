using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace NeatlyApp;

/// <summary>
/// The note cards, side by side as on Android: each is as tall as it needs to be, and goes under whichever column is
/// shortest. Headings go right across. Everything in here is laid out, so the window only adds cards as you get near them.
/// </summary>
public sealed partial class CardPanel : Panel
{
    private int _columns = 1;
    public int Columns { get => _columns; set { if (value != _columns) { _columns = value; InvalidateMeasure(); } } }

    private double _width; // What the cards were measured for.

    /// <summary>The cards have new places, or there are more or fewer of them.</summary>
    internal event Action? Arranged;

    /// <summary>Lays everything out this wide, and says how tall that makes it.</summary>
    private double Place(double width, Action<UIElement, Rect> put)
    {
        var each = Math.Floor(width / _columns);
        var bottoms = new double[_columns];
        foreach (var child in Children)
        {
            if (child is ContentControl { Content: RowGroup })
            {
                var under = bottoms.Max();
                put(child, new(0, under, width, child.DesiredSize.Height));
                Array.Fill(bottoms, under + child.DesiredSize.Height);
                continue;
            }
            var column = 0;
            for (var i = 1; i < _columns; i++) if (bottoms[i] < bottoms[column] - 1) column = i;
            put(child, new(column * each, bottoms[column], each, child.DesiredSize.Height));
            bottoms[column] += child.DesiredSize.Height;
        }
        return bottoms.Max();
    }

    protected override Size MeasureOverride(Size available)
    {
        var width = _width = double.IsFinite(available.Width) ? available.Width : 400;
        foreach (var child in Children) child.Measure(new(child is ContentControl { Content: RowGroup } ? width : Math.Floor(width / _columns), double.PositiveInfinity));
        return new(width, Place(width, (_, _) => { }));
    }

    protected override Size ArrangeOverride(Size final)
    {
        Place(_width, (child, place) => child.Arrange(place));
        Arranged?.Invoke();
        return final;
    }
}

/// <summary>Holds a card's photo. It's the photo's own shape, so nothing is cut off; only the very tallest and widest have space beside them.</summary>
public sealed partial class PhotoBox : Grid
{
    private const double Shortest = 56, Tallest = 720;

    /// <summary>The photo's width divided by its height.</summary>
    public double Ratio { get => (double)GetValue(RatioProperty); set => SetValue(RatioProperty, value); }
    public static readonly DependencyProperty RatioProperty = DependencyProperty.Register(nameof(Ratio), typeof(double), typeof(PhotoBox),
        new(4 / 3.0, (d, _) => ((PhotoBox)d).InvalidateMeasure()));

    protected override Size MeasureOverride(Size available)
    {
        var height = Math.Clamp(Math.Round(available.Width / Math.Max(0.01, Ratio)), Shortest, Tallest);
        base.MeasureOverride(new(available.Width, height));
        return new(available.Width, height);
    }
}

/// <summary>The list holds headings as well as notes.</summary>
public sealed partial class CardTemplates : DataTemplateSelector
{
    public DataTemplate? Note { get; set; }
    public DataTemplate? Heading { get; set; }
    protected override DataTemplate? SelectTemplateCore(object item) => item is RowGroup ? Heading : Note;
    protected override DataTemplate? SelectTemplateCore(object item, DependencyObject container) => SelectTemplateCore(item);
}

public sealed partial class CardStyles : StyleSelector
{
    public Style? Note { get; set; }
    public Style? Heading { get; set; }
    protected override Style? SelectStyleCore(object item, DependencyObject container) => item is RowGroup ? Heading : Note;
}
