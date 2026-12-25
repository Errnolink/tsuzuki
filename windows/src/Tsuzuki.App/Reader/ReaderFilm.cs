using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Reader;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Reader;

public sealed partial class ReaderPage
{
    private List<FilmItem> film = [];
    private bool filmDirty;

    private void NoticeLandscape(int page)
    {
        if (!landscapePages.Add(page) || layout != ReaderLayout.Double || filmDirty) return;
        filmDirty = true;
        DispatcherQueue.TryEnqueue(() =>
        {
            filmDirty = false;
            if (current != this || pages.Count == 0 || layout != ReaderLayout.Double) return;
            RebuildFilm();
            HighlightFilm(index);
        });
    }

    private void RebuildFilm()
    {
        CancelPreview();
        filmRepeater!.ItemsSource = null;
        filmFactory!.Reset();
        if (layout == ReaderLayout.Strip || pages.Count == 0) return;
        film = FilmItem.Build(pages.Count, layout == ReaderLayout.Double ? Planner() : null, rightToLeft);
        filmRepeater.ItemsSource = film;
    }

    private void HighlightFilm(int first)
    {
        if (filmScroll?.Visibility != Visibility.Visible || filmRepeater?.ItemsSource is null) return;
        var at = FilmIndex(first);
        filmFactory!.Select(at);
        var element = filmRepeater.GetOrCreateElement(at);
        element.StartBringIntoView(new BringIntoViewOptions { HorizontalAlignmentRatio = .5, AnimationDesired = !Motion.Reduced });
    }

    private int FilmIndex(int page)
    {
        var low = 0;
        var high = film.Count - 1;
        while (low < high)
        {
            var mid = (low + high + 1) / 2;
            if (film[mid].First <= page) low = mid;
            else high = mid - 1;
        }
        return low;
    }

    private sealed partial class FilmFactory(ReaderPage owner, NextThumbnails cache) : IElementFactory
    {
        private readonly Stack<FilmTile> pool = new();
        private readonly Dictionary<int, FilmTile> active = [];
        private int selected = -1;
        public UIElement GetElement(ElementFactoryGetArgs args)
        {
            var item = (FilmItem)args.Data;
            var at = owner.FilmIndex(item.First);
            var tile = pool.TryPop(out var recycled) ? recycled : new FilmTile(owner);
            active[at] = tile;
            tile.Bind(item, at, cache, selected == at);
            return tile;
        }

        public void RecycleElement(ElementFactoryRecycleArgs args)
        {
            var tile = (FilmTile)args.Element;
            if (active.GetValueOrDefault(tile.At) == tile) active.Remove(tile.At);
            tile.Clear();
            pool.Push(tile);
        }

        public void Reset()
        {
            foreach (var tile in active.Values) tile.Clear();
            active.Clear();
            selected = -1;
        }

        public void Select(int at)
        {
            if (selected == at) return;
            active.GetValueOrDefault(selected)?.Select(false);
            selected = at;
            active.GetValueOrDefault(at)?.Select(true);
        }
    }

    private sealed partial class FilmTile : Button
    {
        private readonly ReaderPage owner;
        private readonly Image left = new() { Stretch = Stretch.Uniform };
        private readonly Image right = new() { Stretch = Stretch.Uniform };
        private readonly FontIcon missed = new() { Glyph = Icons.RotateCcw, FontFamily = (FontFamily)Application.Current.Resources["TzIconFont"], FontSize = Tz.Icon.Medium, Foreground = Theme.Brush("TzOnImage"), Visibility = Visibility.Collapsed };
        private readonly Grid pair = new() { FlowDirection = FlowDirection.LeftToRight };
        private readonly Border ring = new() { BorderThickness = new Thickness(Tz.Space.Tiny), CornerRadius = Tz.Radius("TzControlRadius"), BorderBrush = Theme.Brush("AccentFillColorDefaultBrush") };
        private FilmItem item;
        private int version;
        private NextThumbnails? cache;
        public int At { get; private set; }

        public FilmTile(ReaderPage owner)
        {
            this.owner = owner;
            Height = Tz.Size.FilmHeight;
            Padding = BorderThickness = new Thickness(0);
            HorizontalContentAlignment = HorizontalAlignment.Stretch;
            VerticalContentAlignment = VerticalAlignment.Stretch;
            pair.ColumnDefinitions.Add(new ColumnDefinition());
            pair.ColumnDefinitions.Add(new ColumnDefinition());
            pair.Children.Add(left);
            pair.Children.Add(right);
            pair.Children.Add(missed);
            Grid.SetColumn(right, 1);
            Grid.SetColumnSpan(missed, 2);
            ring.Child = pair;
            Content = ring;
            Click += (_, _) => owner.JumpToPage(item.First);
        }

        private bool selected;

        public void Select(bool value)
        {
            selected = value;
            ring.BorderBrush = value ? Theme.Brush("AccentFillColorDefaultBrush") : null;
            Opacity = value || IsPointerOver || FocusState == FocusState.Keyboard ? 1 : .42;
            if (value && missed.Visibility == Visibility.Visible) LoadPages();
        }
        public void Clear()
        {
            version++;
            left.Source = right.Source = null;
            missed.Visibility = Visibility.Collapsed;
        }
        public void Bind(FilmItem value, int at, NextThumbnails pictures, bool current)
        {
            Clear();
            item = value;
            At = at;
            cache = pictures;
            Select(current);
            Width = Tz.Size.FilmWidth * (item.Right.HasValue || owner.landscapePages.Contains(item.First) ? 2 : 1);
            pair.ColumnDefinitions[1].Width = item.Right.HasValue ? new GridLength(1, GridUnitType.Star) : new GridLength(0);
            left.HorizontalAlignment = item.Right.HasValue ? HorizontalAlignment.Right : HorizontalAlignment.Center;
            right.HorizontalAlignment = HorizontalAlignment.Left;
            LoadPages();
        }

        private void LoadPages()
        {
            missed.Visibility = Visibility.Collapsed;
            AutomationProperties.SetName(this, item.Label);
            ToolTipService.SetToolTip(this, null);
            Load(left, item.Left, version);
            if (item.Right is int other) Load(right, other, version);
            void Load(Image target, int page, int binding) => _ = Log.Guard("film image", async () =>
            {
                var decoded = await cache!.GetAsync(page);
                if (version != binding) return;
                if (decoded is null)
                {
                    missed.Visibility = Visibility.Visible;
                    AutomationProperties.SetName(this, item.Label + ", didn't load");
                    ToolTipService.SetToolTip(this, $"Page {page + 1} didn't load");
                    return;
                }
                target.Source = decoded.Slices[0].Source;
                if (decoded.Landscape)
                {
                    owner.NoticeLandscape(page);
                    Width = Tz.Size.FilmWidth * 2;
                }
            });
        }
    }
}
