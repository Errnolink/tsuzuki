
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using System.Collections.Specialized;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Images;
using Tsuzuki.Presentation;
using VirtualKey = Windows.System.VirtualKey;

namespace Tsuzuki.App.Next;

public sealed class LibraryGrid : UserControl
{
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int key);

    private static bool IsKeyDown(int key) => (GetAsyncKeyState(key) & 0x8000) != 0;

    private const int VkShift = 0x10;
    private const int VkControl = 0x11;

    private readonly ScrollViewer scroller;
    private readonly ItemsRepeater repeater;
    private readonly TileLayout layout = new();
    private readonly TileFactory factory;
    private readonly LibrarySelection selection = new();
    private readonly DispatcherQueue dispatcher;
    private IReadOnlyList<TileData> itemsSource = [];
    private CoverRatioStore? ratioStore;
    private bool selectionActive;

    public event EventHandler<(TileData Item, FrameworkElement Cover)>? ItemInvoked;
    public event EventHandler? SelectionChanged;

    public LibraryGrid()
    {
        dispatcher = DispatcherQueue.GetForCurrentThread();
        factory = new TileFactory(dispatcher, TileBound, OnTileClicked, () => repeater.Focus(FocusState.Keyboard));
        repeater = new ItemsRepeater
        {
            Layout = layout,
            ItemTemplate = factory,
            Margin = new Thickness(Tz.Space.PageRegular, Tz.Space.Large, Tz.Space.PageRegular, Tz.Space.ListEnd),
            VerticalAlignment = VerticalAlignment.Top,
        };
        AutomationProperties.SetName(repeater, "Library titles");
        scroller = new ScrollViewer
        {
            Content = repeater,
            HorizontalScrollMode = ScrollMode.Disabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollMode = ScrollMode.Enabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        };
        Content = scroller;
        KeyDown += OnKeyDown;
    }

    public IReadOnlyList<TileData> ItemsSource
    {
        get => itemsSource;
        set
        {
            if (ReferenceEquals(itemsSource, value))
            {
                return;
            }
            if (itemsSource is INotifyCollectionChanged previous)
            {
                previous.CollectionChanged -= OnSourceChanged;
            }
            itemsSource = value ?? [];
            repeater.ItemsSource = itemsSource;
            if (itemsSource is INotifyCollectionChanged changed)
            {
                changed.CollectionChanged += OnSourceChanged;
            }
            layout.RatioAt = RatioForIndex;
            layout.Shape = (element, ratio) => ((CoverTile)element).SetCoverRatio(ratio);
            WireRatios();
            layout.InvalidateFull();
            PruneSelection(notify: false);
        }
    }

    public bool Titles
    {
        get => layout.Titles;
        set
        {
            if (layout.Titles == value)
            {
                return;
            }
            layout.Titles = value;
            foreach (var tile in factory.Live())
            {
                tile.ShowTitle = value;
            }
            layout.InvalidateFull();
        }
    }

    public double TileWidthSetting
    {
        get => layout.TileWidthSetting;
        set
        {
            if (Math.Abs(layout.TileWidthSetting - value) < 0.5)
            {
                return;
            }
            layout.TileWidthSetting = value;
            repeater.InvalidateMeasure();
        }
    }

    public void SetSidePadding(double pad)
    {
        repeater.Margin = new Thickness(pad, Tz.Space.XSmall, pad, Tz.Space.ListEnd);
    }

    public bool SelectionActive
    {
        get => selectionActive;
        set
        {
            if (selectionActive == value)
            {
                return;
            }
            selectionActive = value;
            if (!value)
            {
                selection.Clear();
            }
            ApplySelectionVisuals();
            SelectionChanged?.Invoke(this, EventArgs.Empty);
        }
    }

    public IReadOnlyList<TileData> SelectedItems
    {
        get
        {
            if (selection.Count == 0)
            {
                return [];
            }
            List<TileData> result = [];
            foreach (var data in itemsSource)
            {
                if (selection.IsSelected(data.MangaId))
                {
                    result.Add(data);
                }
            }
            return result;
        }
    }

    public void SelectAll()
    {
        List<long> ids = new(itemsSource.Count);
        foreach (var data in itemsSource)
        {
            ids.Add(data.MangaId);
        }
        selection.SelectAll(ids);
        ApplySelectionVisuals();
        SelectionChanged?.Invoke(this, EventArgs.Empty);
    }

    public void ClearSelection()
    {
        selection.Clear();
        ApplySelectionVisuals();
        SelectionChanged?.Invoke(this, EventArgs.Empty);
    }


    public IEnumerable<(CoverTile Tile, int Index)> RealizedTiles()
    {
        foreach (var tile in factory.Live())
        {
            var index = tile.Data is null ? -1 : IndexOfId(tile.Data.MangaId);
            if (index >= 0)
            {
                yield return (tile, index);
            }
        }
    }

    public IEnumerable<(CoverTile Tile, int Index)> RealizedTilesInVisualOrder()
    {
        var plan = layout.Plan;
        return RealizedTiles()
            .Where(pair => pair.Index < plan.Cells.Count)
            .OrderBy(pair => plan.Cells[pair.Index].Y)
            .ThenBy(pair => plan.Cells[pair.Index].X);
    }

    private double RatioForIndex(int index) =>
        index >= 0 && index < itemsSource.Count
            ? TileLayoutMath.CoverRatio(ratioStore?.Get(KeyOf(itemsSource[index].ThumbnailUrl)))
            : TileLayoutMath.DefaultCoverRatio;

    private static string? KeyOf(string? url) => url is null ? null : CoverRatioStore.CanonicalKey(url);

    private void WireRatios()
    {
        var store = Services.Engine?.Covers.Ratios;
        if (ReferenceEquals(store, ratioStore))
        {
            store?.EnsureLoaded();
            StartBackfill();
            return;
        }
        if (ratioStore is not null)
        {
            ratioStore.RatioLearned -= OnRatioLearned;
            ratioStore.BatchLearned -= OnRatioBatchLearned;
        }
        ratioStore = store;
        if (store is null)
        {
            return;
        }
        store.EnsureLoaded();
        store.RatioLearned += OnRatioLearned;
        store.BatchLearned += OnRatioBatchLearned;
        StartBackfill();
    }

    private void OnRatioLearned(object? sender, CoverRatioEntry entry) =>
        Ui.Enqueue(dispatcher, () => layout.InvalidateRatios(), "next-masonry-ratio");

    private void OnRatioBatchLearned(object? sender, IReadOnlyList<CoverRatioEntry> batch) =>
        Ui.Enqueue(dispatcher, () => layout.InvalidateRatios(), "next-masonry-ratio");

    private void StartBackfill()
    {
        if (Services.Engine is not { } engine || engine.Covers.Ratios is not { } store || itemsSource.Count == 0)
        {
            return;
        }
        List<(string Key, string Path)> items = [];
        foreach (var data in itemsSource)
        {
            if (data.ThumbnailUrl is not { } url || !Uri.TryCreate(url, UriKind.Absolute, out var uri))
            {
                continue;
            }
            var request = ImageRequest.Cover(data.CoverSource, uri);
            items.Add((CoverRatioStore.CanonicalKey(request.Key), engine.Covers.PathFor(request)));
        }
        if (items.Count > 0)
        {
            _ = store.BackfillAsync(items);
        }
    }

    private void OnSourceChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        layout.InvalidateFull();
        if (e.Action == NotifyCollectionChangedAction.Reset)
        {
            PruneSelection(notify: true);
        }
    }

    private void PruneSelection(bool notify)
    {
        if (selection.Count == 0)
        {
            return;
        }
        var keep = new HashSet<long>(itemsSource.Count);
        foreach (var data in itemsSource)
        {
            keep.Add(data.MangaId);
        }
        selection.Retain(keep);
        ApplySelectionVisuals();
        if (notify)
        {
            SelectionChanged?.Invoke(this, EventArgs.Empty);
        }
    }

    private void ApplySelectionVisuals()
    {
        foreach (var tile in factory.Live())
        {
            BindTileState(tile);
        }
    }

    private void BindTileState(CoverTile tile)
    {
        tile.SelectionActive = selectionActive;
        tile.Selected = selectionActive && tile.Data is { } data && selection.IsSelected(data.MangaId);
    }

    private void TileBound(CoverTile tile)
    {
        BindTileState(tile);
        tile.ShowTitle = layout.Titles;
    }

    private void OnTileClicked(CoverTile tile)
    {
        if (tile.Data is not { } data)
        {
            return;
        }
        if (selectionActive)
        {
            var index = IndexOfId(data.MangaId);
            var shift = IsKeyDown(VkShift);
            if (shift && index >= 0)
            {
                List<long> ids = new(itemsSource.Count);
                foreach (var item in itemsSource)
                {
                    ids.Add(item.MangaId);
                }
                selection.SelectRange(ids, data.MangaId);
            }
            else
            {
                selection.Toggle(data.MangaId);
            }
            ApplySelectionVisuals();
            SelectionChanged?.Invoke(this, EventArgs.Empty);
        }
        else
        {
            ItemInvoked?.Invoke(this, (data, tile.CoverElement));
        }
    }

    private void OnKeyDown(object sender, KeyRoutedEventArgs e)
    {
        var ctrl = IsKeyDown(VkControl);
        if (selectionActive && ctrl && e.Key == VirtualKey.A)
        {
            SelectAll();
            e.Handled = true;
            return;
        }
        if (FocusManager.GetFocusedElement(XamlRoot) is not CoverTile focused || focused.Data is null)
        {
            return;
        }
        var index = IndexOfId(focused.Data.MangaId);
        if (index < 0)
        {
            return;
        }
        var target = e.Key switch
        {
            VirtualKey.Left => layout.Plan.Neighbour(index, MasonryDirection.Left),
            VirtualKey.Right => layout.Plan.Neighbour(index, MasonryDirection.Right),
            VirtualKey.Up => layout.Plan.Neighbour(index, MasonryDirection.Up),
            VirtualKey.Down => layout.Plan.Neighbour(index, MasonryDirection.Down),
            _ => index,
        };
        if (target == index || target < 0 || target >= itemsSource.Count)
        {
            return;
        }
        foreach (var tile in factory.Live())
        {
            if (tile.Data is { } data && IndexOfId(data.MangaId) == target)
            {
                tile.Focus(FocusState.Keyboard);
                e.Handled = true;
                return;
            }
        }
    }

    private int IndexOfId(long mangaId)
    {
        for (var i = 0; i < itemsSource.Count; i++)
        {
            if (itemsSource[i].MangaId == mangaId)
            {
                return i;
            }
        }
        return -1;
    }

    private sealed class TileFactory(DispatcherQueue dispatcher, Action<CoverTile> onBind, Action<CoverTile> onClicked, Action onFocusLost) : IElementFactory
    {
        private readonly Stack<CoverTile> pool = [];
        private readonly HashSet<CoverTile> live = [];

        public IEnumerable<CoverTile> Live() => live;

        private readonly Queue<(CoverTile Tile, TileData Data)> pendingBinds = [];
        private bool bindsScheduled;

        public UIElement GetElement(ElementFactoryGetArgs args)
        {
            if (!pool.TryPop(out var tile))
            {
                tile = new CoverTile();
                tile.Clicked += (_, t) => onClicked(t);
            }
            if (tile.Parent is Panel parent)
            {
                parent.Children.Remove(tile);
            }
            live.Add(tile);
            pendingBinds.Enqueue((tile, (TileData)args.Data));
            ScheduleBinds();
            return tile;
        }

        private void ScheduleBinds()
        {
            if (bindsScheduled)
            {
                return;
            }
            bindsScheduled = true;
            dispatcher.TryEnqueue(ApplyBinds);
        }

        private void ApplyBinds()
        {
            bindsScheduled = false;
            while (pendingBinds.TryDequeue(out var entry))
            {
                if (!live.Contains(entry.Tile))
                {
                    continue;
                }
                entry.Tile.Data = entry.Data;
                onBind(entry.Tile);
            }
        }

        public void RecycleElement(ElementFactoryRecycleArgs args)
        {
            if (args.Element is not CoverTile tile)
            {
                return;
            }
            var hadFocus = tile.FocusState != FocusState.Unfocused;
            live.Remove(tile);
            if (args.Parent is Panel parent)
            {
                parent.Children.Remove(tile);
            }
            pool.Push(tile);
            if (hadFocus)
            {
                onFocusLost();
            }
        }
    }
}
