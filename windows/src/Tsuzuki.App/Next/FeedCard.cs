using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;

namespace Tsuzuki.App.Next;

public sealed record FeedChipItem(string Label, long ChapterId, int Page, bool Clickable);

public sealed record FeedCardItem(
    long MangaId,
    string Title,
    string? ThumbnailUrl,
    long Source,
    bool Merged,
    int UnreadCount,
    IReadOnlyList<FeedChipItem> Chips,
    IReadOnlyList<long> UnreadChapterIds,
    bool Read)
{
    public long CoverSource { get; init; } = Source;

    public string Signature =>
        $"{MangaId}|{Title}|{ThumbnailUrl}|{Merged}|{UnreadCount}|{Read}|{string.Join(";", Chips.Select(c => c.Label + (c.Clickable ? "!" : "")))}|{string.Join(";", UnreadChapterIds)}";

    public string AccessibleName => Read ? $"{Title}, read" : $"{Title}, {UnreadCount} unread chapters";
}

public sealed partial class FeedCard : Button
{
    private const long MangaDexSource = 2499283573021220255;

    private static readonly FontFamily Symbols = (FontFamily)Application.Current.Resources["TzIconFont"];

    private readonly CoverImage cover = new() { DecodeWidth = 96 };
    private readonly Border coverFrame;
    private readonly TextBlock title = new()
    {
        Style = StyleOf("TzBodyStrong"),
        FontSize = Tz.Type.Body,
        TextTrimming = TextTrimming.CharacterEllipsis,
        MaxLines = 1,
    };
    private readonly WrapPanel chips = new() { HorizontalSpacing = Tz.Space.Compact, VerticalSpacing = Tz.Space.Compact, Margin = new Thickness(0, Tz.Space.Compact, 0, 0) };
    private readonly Border badge = new()
    {
        Background = Brush("AccentFillColorDefaultBrush"),
        CornerRadius = Design.Tz.Radius("TzPillRadius"),
        Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0),
        Height = Tz.Size.Badge,
        MinWidth = Tz.Size.Badge,
        HorizontalAlignment = HorizontalAlignment.Right,
    };
    private readonly TextBlock badgeText = new()
    {
        Style = StyleOf("TzCaption"),
        FontSize = Tz.Type.Micro,
        FontWeight = Microsoft.UI.Text.FontWeights.Bold,
        Foreground = Brush("TextOnAccentFillColorPrimaryBrush"),
        LineHeight = 0,
        LineStackingStrategy = LineStackingStrategy.MaxHeight,
        TextLineBounds = Microsoft.UI.Xaml.TextLineBounds.Tight,
        HorizontalAlignment = HorizontalAlignment.Center,
        VerticalAlignment = VerticalAlignment.Center,
    };
    private readonly Border tag = new()
    {
        Background = Brush("TzTonalFill"),
        CornerRadius = Design.Tz.Radius("TzControlRadius"),
        Padding = new Thickness(Tz.Space.Compact, Tz.Space.Hairline, Tz.Space.Compact, Tz.Space.Tiny),
        HorizontalAlignment = HorizontalAlignment.Right,
    };
    private readonly TextBlock tagText = new()
    {
        Style = StyleOf("TzCaption"),
        FontSize = Tz.Type.Micro,
        FontWeight = Microsoft.UI.Text.FontWeights.Bold,
        Foreground = Brush("TextFillColorSecondaryBrush"),
    };
    private readonly List<Button> chipButtons = [];

    public FeedCard()
    {
        CornerRadius = Design.Tz.Radius("TzCardRadius");
        Padding = new Thickness(Tz.Space.Medium, Tz.Space.Small, Tz.Space.Medium, Tz.Space.Small);
        HorizontalContentAlignment = HorizontalAlignment.Stretch;
        HorizontalAlignment = HorizontalAlignment.Stretch;
        Resources["ButtonBackground"] = Brush("TzCardBackground");
        Resources["ButtonBackgroundPointerOver"] = Brush("CardBackgroundFillColorSecondaryBrush");
        Resources["ButtonBackgroundPressed"] = Brush("CardBackgroundFillColorSecondaryBrush");
        Resources["ButtonBorderBrush"] = Brush("CardStrokeColorDefaultBrush");
        Resources["ButtonBorderBrushPointerOver"] = Brush("CardStrokeColorDefaultBrush");
        Resources["ButtonBorderBrushPressed"] = Brush("CardStrokeColorDefaultBrush");
        BorderThickness = new Thickness(Tz.Space.Hairline);

        badge.Child = badgeText;
        tag.Child = tagText;
        coverFrame = new Border
        {
            Width = Tz.Layout.RowCover,
            Height = Tz.Layout.RowCoverHeight,
            CornerRadius = Design.Tz.Radius("TzCoverRadius"),
            BorderBrush = Brush("CardStrokeColorDefaultBrush"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Background = Brush("TzCardBackground"),
            Child = cover,
        };
        cover.Stretch = Stretch.Uniform;

        var main = new StackPanel();
        main.Children.Add(title);
        main.Children.Add(chips);

        var right = new StackPanel
        {
            VerticalAlignment = VerticalAlignment.Center,
            Spacing = Tz.Space.Small,
        };
        right.Children.Add(badge);
        right.Children.Add(tag);

        var grid = new Grid { ColumnSpacing = Tz.Space.Medium };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.Children.Add(coverFrame);
        Grid.SetColumn(main, 1);
        grid.Children.Add(main);
        Grid.SetColumn(right, 2);
        grid.Children.Add(right);

        Content = grid;
        Click += OnClick;
        var menu = new MenuFlyout();
        menu.Opening += (_, _) => FillMenu(menu);
        ContextFlyout = menu;
    }

    public FeedCardItem? Item { get; private set; }

    public FrameworkElement CoverElement => coverFrame;

    public event EventHandler<(FeedCardItem Item, FeedChipItem Chip, FrameworkElement Origin)>? ChipInvoked;

    public event EventHandler<FeedCardItem>? OpenDetails;

    public event EventHandler<FeedCardItem>? MarkRead;

    public void Bind(FeedCardItem item)
    {
        Item = item;
        cover.SourceId = item.CoverSource;
        if (cover.Url != item.ThumbnailUrl)
        {
            cover.Url = item.ThumbnailUrl;
        }
        else if (item.ThumbnailUrl is not null && !cover.HasSource)
        {
            cover.Reload();
        }
        title.Text = item.Title;
        ToolTipService.SetToolTip(title, item.Title);
        Opacity = item.Read ? 0.5 : 1;
        badgeText.Text = item.UnreadCount > 999 ? "999+" : item.UnreadCount.ToString();
        badge.Visibility = item.UnreadCount > 1 ? Visibility.Visible : Visibility.Collapsed;
        tag.Visibility = item.Read || (!item.Merged && item.Source != MangaDexSource) ? Visibility.Collapsed : Visibility.Visible;
        tagText.Text = item.Merged ? "Merged" : "MD";
        AutomationProperties.SetName(this, item.AccessibleName);
        FillChips(item);
    }

    private void FillChips(FeedCardItem item)
    {
        foreach (var chip in chipButtons)
        {
            chips.Children.Remove(chip);
        }
        chipButtons.Clear();
        foreach (var chip in item.Chips)
        {
            var label = new TextBlock
            {
                Text = chip.Label,
                Style = StyleOf("TzCaption"),
                FontSize = Tz.Type.Caption,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                LineHeight = 0,
                LineStackingStrategy = LineStackingStrategy.MaxHeight,
                TextLineBounds = Microsoft.UI.Xaml.TextLineBounds.Tight,
            };
            var button = new Button
            {
                Content = label,
                Padding = new Thickness(Tz.Space.Small, Tz.Space.Tiny, Tz.Space.Small, Tz.Space.XSmall),
                CornerRadius = Design.Tz.Radius("TzPillRadius"),
                MinWidth = 0,
                MinHeight = 0,
            };
            if (chip.Clickable)
            {
                button.Background = Brush("TzAccentSoft");
                button.BorderBrush = Brush("TzAccentSoft");
                button.Foreground = Brush("TzAccent");
                var captured = chip;
                button.Click += (_, _) => ChipInvoked?.Invoke(this, (item, captured, ChipSource(button)));
                AutomationProperties.SetName(button, $"Read {chip.Label} of {item.Title}");
            }
            else
            {
                button.IsEnabled = false;
                button.Foreground = Brush("TextFillColorSecondaryBrush");
            }
            chipButtons.Add(button);
            chips.Children.Add(button);
        }
    }

    private void OnClick(object sender, RoutedEventArgs e)
    {
        if (chipButtons.Contains(e.OriginalSource) || Item is null)
        {
            return;
        }
        OpenDetails?.Invoke(this, Item);
    }

    private FrameworkElement ChipSource(FrameworkElement chip) => ContainerTransform.IsShown(coverFrame) ? coverFrame : chip;

    private void FillMenu(MenuFlyout menu)
    {
        menu.Items.Clear();
        if (Item is not { } item)
        {
            return;
        }
        if (item.UnreadChapterIds.Count > 0)
        {
            var mark = new MenuFlyoutItem { Text = "Mark read", Icon = new FontIcon { Glyph = Icons.Check, FontFamily = Symbols } };
            mark.Click += (_, _) => MarkRead?.Invoke(this, item);
            menu.Items.Add(mark);
        }
        var details = new MenuFlyoutItem { Text = "Open details", Icon = new FontIcon { Glyph = Icons.Info, FontFamily = Symbols } };
        details.Click += (_, _) => OpenDetails?.Invoke(this, item);
        menu.Items.Add(details);
    }

    private static Style StyleOf(string key) => (Style)Application.Current.Resources[key];

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];
}
