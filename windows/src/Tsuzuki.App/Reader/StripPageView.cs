using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;

namespace Tsuzuki.App.Reader;

public sealed partial class StripPageView : Grid
{
    private readonly StackPanel slices = new();
    private readonly Border placeholder = new() { Background = Design.Theme.Brush("TzTonalFill") };
    private readonly TextBlock placeholderText = new() { Foreground = Design.Theme.Brush("TzOnImageSecondary"), FontSize = Tz.Type.Small, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
    private TappedEventHandler? retryHandler;

    public StripPageView()
    {
        placeholder.Child = placeholderText;
        Children.Add(placeholder);
        Children.Add(slices);
    }

    public int Page { get; private set; } = -1;
    public double Aspect { get; private set; } = 1.45;

    public void Prepare(int page, double width, double aspect)
    {
        DropRetry();
        Page = page;
        Aspect = aspect;
        Width = width;
        Height = width * aspect;
        slices.Children.Clear();
        placeholder.Visibility = Visibility.Visible;
        placeholderText.Text = (page + 1).ToString();
    }

    public void Clear()
    {
        DropRetry();
        Page = -1;
        slices.Children.Clear();
        placeholder.Visibility = Visibility.Visible;
        placeholderText.Text = string.Empty;
    }

    internal void Resize(double width)
    {
        Width = width;
        if (slices.Children.FirstOrDefault() is Grid footer)
        {
            footer.Width = width;
            return;
        }
        Height = width * Aspect;
        foreach (FrameworkElement slice in slices.Children)
        {
            slice.Height *= width / slice.Width;
            slice.Width = width;
        }
    }

    public void SetPage(DecodedPage page)
    {
        DropRetry();
        Aspect = page.Aspect;
        Height = Width * page.Aspect;
        slices.Children.Clear();
        var total = page.Slices.Sum(s => s.Height);
        foreach (var slice in page.Slices)
        {
            slices.Children.Add(new Image
            {
                Source = slice.Source,
                Stretch = Stretch.Fill,
                Width = Width,
                Height = Height * slice.Height / Math.Max(1, total),
            });
        }
        placeholder.Visibility = Visibility.Collapsed;
    }

    public void ShowError(Action retry)
    {
        DropRetry();
        placeholderText.Text = "Couldn't load page " + (Page + 1) + ". Click to retry.";
        placeholder.Visibility = Visibility.Visible;
        retryHandler = (_, e) =>
        {
            DropRetry();
            e.Handled = true;
            placeholderText.Text = (Page + 1).ToString();
            retry();
        };
        placeholder.Tapped += retryHandler;
    }

    private void DropRetry()
    {
        if (retryHandler is not null)
        {
            placeholder.Tapped -= retryHandler;
            retryHandler = null;
        }
    }

    public void ShowFooter(ChapterRow? next, Action goNext)
    {
        DropRetry();
        slices.Children.Clear();
        placeholder.Visibility = Visibility.Collapsed;
        Height = Tz.Measure.Menu;
        var res = Application.Current.Resources;
        var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, Spacing = Tz.Space.Small };
        stack.Children.Add(new TextBlock { Text = "END OF CHAPTER", Style = (Style)res["TzKicker"], Foreground = Design.Theme.Brush("TzOnImageSecondary"), HorizontalAlignment = HorizontalAlignment.Center });
        stack.Children.Add(new TextBlock
        {
            Text = next is null ? "You're all caught up" : "Up next: " + (next.ChapterNumber >= 0 ? "Chapter " + Format.ChapterNumber(next.ChapterNumber) : next.Name),
            Style = (Style)res["TzTitle"],
            Foreground = Design.Theme.Brush("TzOnImage"),
            HorizontalAlignment = HorizontalAlignment.Center,
        });
        if (next is not null)
        {
            var button = new Button { Style = (Style)res["TzAccentButton"], Content = "Next chapter", HorizontalAlignment = HorizontalAlignment.Center };
            button.Click += (_, _) => goNext();
            stack.Children.Add(button);
        }
        slices.Children.Add(new Grid { Height = Tz.Measure.Menu, Width = Width, Children = { stack } });
    }
}

public sealed partial class StripFactory(ReaderPage reader) : IElementFactory
{
    private readonly Stack<StripPageView> pool = new();
    private readonly Dictionary<int, StripPageView> realized = [];
    private readonly Dictionary<int, double> aspects = [];

    public double Width { get; set; } = 800;

    public UIElement GetElement(ElementFactoryGetArgs args)
    {
        var page = (int)args.Data;
        var view = pool.Count > 0 ? pool.Pop() : new StripPageView();
        view.Prepare(page, Width, aspects.GetValueOrDefault(page, 1.45));
        realized[page] = view;
        _ = BindAsync(view, page);
        return view;
    }

    private async Task BindAsync(StripPageView view, int page)
    {
        await reader.BindStripPageAsync(view, page);
        if (view.Page == page && (!aspects.TryGetValue(page, out var known) || known != view.Aspect))
        {
            aspects[page] = view.Aspect;
            reader.StripSizeKnown();
        }
    }

    public void RecycleElement(ElementFactoryRecycleArgs args)
    {
        if (args.Element is StripPageView view)
        {
            if (realized.TryGetValue(view.Page, out var owner) && owner == view)
            {
                realized.Remove(view.Page);
            }
            view.Clear();
            pool.Push(view);
        }
    }

    public Tsuzuki.Presentation.StripMap Measure(int count) => new(count, aspects);

    public void Resize(double width)
    {
        Width = width;
        foreach (var view in realized.Values) view.Resize(width);
    }

    public bool IsRealized(int page) => realized.ContainsKey(page);

    public int? PageAt(double y)
    {
        foreach (var (page, view) in realized)
        {
            var top = view.ActualOffset.Y;
            if (y >= top && y < top + view.ActualHeight)
            {
                return page;
            }
        }
        return null;
    }

    public void Reset()
    {
        realized.Clear();
        aspects.Clear();
    }
}
