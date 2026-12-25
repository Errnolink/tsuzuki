using Microsoft.UI.Input;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;
using Windows.System;
using Windows.UI.Core;

namespace Tsuzuki.App.Next;

public sealed record ChapterRowClick(ChapterTableRow Row, bool Toggle, bool Range);

public sealed partial class ChapterTableRow : Button
{
    public static double RowHeight => Tz.Size.ChapterRow;

    private readonly CheckBox check = new() { MinWidth = 0, Width = Tz.Size.Badge, Padding = new Thickness(0), VerticalAlignment = VerticalAlignment.Center, IsTabStop = false };
    private readonly TextBlock title = new() { Style = DetailsTheme.Style("TzBody"), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 };
    private readonly Grid downloadMark = new() { Width = Tz.Size.GlyphBox, Height = Tz.Size.GlyphBox, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(Tz.Space.Small, 0, 0, 0), Visibility = Visibility.Collapsed };
    private readonly FontIcon trailing = new() { FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Small, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(Tz.Space.Small, 0, 0, 0), Foreground = DetailsTheme.Brush("TextFillColorTertiaryBrush") };
    private readonly TextBlock scanlator = new() { Style = DetailsTheme.Style("TzBody"), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1, Margin = new Thickness(0, 0, Tz.Space.Medium, 0) };
    private readonly TextBlock date = new() { Style = DetailsTheme.Style("TzBody"), VerticalAlignment = VerticalAlignment.Center };
    private readonly ReadingMark mark = new();
    private readonly StackPanel rowActions = new() { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Tiny, HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
    private readonly Border selectionFill = new() { CornerRadius = Design.Tz.Radius("TzControlRadius"), IsHitTestVisible = false, Visibility = Visibility.Collapsed };
    private readonly Button expander = new()
    {
        Width = Tz.Size.Chip,
        Height = Tz.Size.Chip,
        MinWidth = 0,
        MinHeight = 0,
        Padding = new Thickness(0),
        Margin = new Thickness(0, 0, Tz.Space.Compact, 0),
        VerticalAlignment = VerticalAlignment.Center,
        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
        BorderThickness = new Thickness(0),
        Visibility = Visibility.Collapsed,
    };
    private readonly FontIcon expanderIcon = new() { FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Tiny, Glyph = Icons.ChevronDown };
    private readonly Button download;
    private readonly Button toggleRead;
    private readonly Button more;
    private bool pointerOver;
    private bool selected;
    private bool selectionMode;

    private bool narrow;

    public void Fit(bool narrow)
    {
        this.narrow = narrow;
        if (Content is Grid grid)
        {
            ChapterColumns.Fit(grid, narrow);
        }
    }

    public ChapterTableRow()
    {
        Height = RowHeight;
        Padding = new Thickness(0);
        HorizontalAlignment = HorizontalAlignment.Stretch;
        HorizontalContentAlignment = HorizontalAlignment.Stretch;
        VerticalContentAlignment = VerticalAlignment.Stretch;
        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        BorderThickness = new Thickness(0);
        CornerRadius = Design.Tz.Radius("TzControlRadius");
        selectionFill.Background = DetailsTheme.Brush("SubtleFillColorSecondaryBrush");
        selectionFill.BorderBrush = DetailsTheme.Brush("AccentFillColorDefaultBrush");
        selectionFill.BorderThickness = new Thickness(Tz.Space.Tiny, 0, 0, 0);

        toggleRead = ActionButton(Icons.Check, "Mark as read");
        download = ActionButton(Icons.ArrowDownToLine, "Download");
        more = ActionButton(Icons.More, "More chapter actions");
        rowActions.Children.Add(toggleRead);
        rowActions.Children.Add(download);
        rowActions.Children.Add(more);
        toggleRead.Click += (_, _) => ToggleReadRequested?.Invoke(this, EventArgs.Empty);
        download.Click += (_, _) => DownloadRequested?.Invoke(this, EventArgs.Empty);
        more.Click += (_, _) => MenuRequested?.Invoke(this, more);
        check.Click += (_, _) => SelectRequested?.Invoke(this, new ChapterRowClick(this, Toggle: true, Range: false));
        expander.Content = expanderIcon;
        expander.Click += (_, _) => ExpandRequested?.Invoke(this, EventArgs.Empty);

        var titleCell = new Grid();
        titleCell.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        titleCell.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        titleCell.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        titleCell.Children.Add(title);
        Grid.SetColumn(trailing, 1);
        titleCell.Children.Add(trailing);
        Grid.SetColumn(downloadMark, 2);
        titleCell.Children.Add(downloadMark);
        titleCell.ColumnDefinitions[0].Width = new GridLength(1, GridUnitType.Star);
        titleCell.Margin = new Thickness(0, 0, Tz.Space.Medium, 0);

        var grid = ChapterColumns.Create();
        grid.Padding = new Thickness(Tz.Space.Medium, 0, Tz.Space.Small, 0);
        grid.Children.Add(selectionFill);
        Grid.SetColumnSpan(selectionFill, ChapterColumns.Count);
        selectionFill.Margin = new Thickness(-Tz.Space.Medium, Tz.Space.Tiny, -Tz.Space.Small, Tz.Space.Tiny);
        grid.Children.Add(mark);
        grid.Children.Add(check);
        Place(grid, titleCell, 1);
        var scanCell = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        scanCell.Children.Add(expander);
        scanCell.Children.Add(scanlator);
        Place(grid, scanCell, 2);
        Place(grid, date, 3);
        Place(grid, rowActions, 4);
        grid.Children.Add(ChapterColumns.Divider());
        Content = grid;

        PointerEntered += (_, _) => SetPointer(true);
        PointerExited += (_, _) => SetPointer(false);
        PointerCanceled += (_, _) => SetPointer(false);
        GotFocus += (_, _) => UpdateChrome();
        LostFocus += (_, _) => UpdateChrome();
        Click += (_, _) =>
        {
            var ctrl = Down(VirtualKey.Control);
            var shift = Down(VirtualKey.Shift);
            if (ctrl || shift || selectionMode)
            {
                SelectRequested?.Invoke(this, new ChapterRowClick(this, Toggle: !shift, Range: shift));
            }
            else
            {
                OpenRequested?.Invoke(this, EventArgs.Empty);
            }
        };
        PreviewKeyDown += OnPreviewKeyDown;
        ContextRequested += (_, e) =>
        {
            e.Handled = true;
            MenuRequested?.Invoke(this, this);
        };
    }

    public ChapterGroup? Group { get; private set; }

    public event EventHandler? OpenRequested;

    public event EventHandler? ExpandRequested;

    public event EventHandler<ChapterRowClick>? SelectRequested;

    public event EventHandler? ToggleReadRequested;

    public event EventHandler? DownloadRequested;

    public event EventHandler<FrameworkElement>? MenuRequested;

    private static bool Down(VirtualKey key) =>
        InputKeyboardSource.GetKeyStateForCurrentThread(key).HasFlag(CoreVirtualKeyStates.Down);

    private static void Place(Grid grid, FrameworkElement element, int column)
    {
        Grid.SetColumn(element, column);
        grid.Children.Add(element);
    }

    private void OnPreviewKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Space && (Down(VirtualKey.Control) || selectionMode))
        {
            e.Handled = true;
            SelectRequested?.Invoke(this, new ChapterRowClick(this, Toggle: !Down(VirtualKey.Shift), Range: Down(VirtualKey.Shift)));
        }
        else if (e.Key is VirtualKey.Up or VirtualKey.Down)
        {
            var target = FocusManager.FindNextElement(e.Key == VirtualKey.Up ? FocusNavigationDirection.Up : FocusNavigationDirection.Down, new FindNextElementOptions { SearchRoot = XamlRoot.Content });
            if (target is ChapterTableRow row)
            {
                e.Handled = true;
                row.Focus(FocusState.Keyboard);
                row.StartBringIntoView();
                if (Down(VirtualKey.Shift))
                {
                    row.SelectRequested?.Invoke(row, new ChapterRowClick(row, Toggle: false, Range: true));
                }
            }
        }
    }

    private Button ActionButton(string glyph, string name)
    {
        var button = new Button
        {
            Width = Tz.Size.ControlSmall,
            Height = Tz.Size.ControlSmall,
            MinHeight = 0,
            MinWidth = 0,
            Padding = new Thickness(0),
            CornerRadius = Design.Tz.Radius("TzControlRadius"),
            Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            BorderThickness = new Thickness(0),
            Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush"),
            Content = new FontIcon { Glyph = glyph, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Medium },
        };
        ToolTipService.SetToolTip(button, name);
        AutomationProperties.SetName(button, name);
        return button;
    }

    private void SetPointer(bool over)
    {
        pointerOver = over;
        UpdateChrome();
    }

    private void UpdateChrome()
    {
        var focused = FocusState != FocusState.Unfocused || rowActions.Children.OfType<Control>().Any(c => c.FocusState != FocusState.Unfocused);
        rowActions.Visibility = selectionMode ? Visibility.Collapsed : Visibility.Visible;
        toggleRead.Visibility = pointerOver || focused ? Visibility.Visible : Visibility.Collapsed;
        check.Visibility = pointerOver || focused || selectionMode ? Visibility.Visible : Visibility.Collapsed;
        mark.Opacity = check.Visibility == Visibility.Visible ? 0 : 1;
        selectionFill.Visibility = selected ? Visibility.Visible : Visibility.Collapsed;
    }

    public void SetSelection(bool isSelected, bool inSelectionMode)
    {
        selected = isSelected;
        selectionMode = inSelectionMode;
        check.IsChecked = isSelected;
        AutomationProperties.SetItemStatus(this, isSelected ? "Selected" : string.Empty);
        UpdateChrome();
    }

    public void Bind(ChapterGroup group, bool isSelected, bool inSelectionMode, bool expanded = false)
    {
        Group = group;
        pointerOver = false;
        Fit(narrow);
        var c = group.Primary;
        var read = group.Finished;
        var primaryText = DetailsTheme.Brush(read ? "TextFillColorSecondaryBrush" : "TextFillColorPrimaryBrush");
        var secondaryText = DetailsTheme.Brush("TextFillColorSecondaryBrush");

        var name = ChapterTitle(c);
        var label = c.ChapterNumber >= 0 ? "Chapter " + Format.ChapterNumber(c.ChapterNumber) : string.IsNullOrWhiteSpace(c.Name) ? "Chapter" : c.Name;
        title.Inlines.Clear();
        title.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run { Text = name is null ? label : $"{label}: {name}" });
        title.Margin = new Thickness(group.Nested ? 20 : 0, 0, 0, 0);
        title.FontWeight = read ? FontWeights.Normal : FontWeights.SemiBold;
        title.Foreground = primaryText;

        var scan = string.IsNullOrWhiteSpace(c.Scanlator) ? null : c.Scanlator!.Trim();
        scanlator.Text = group.Alternates.Count > 0
            ? scan is null ? $"{group.Alternates.Count + 1} copies" : $"{scan} +{group.Alternates.Count}"
            : scan ?? string.Empty;
        scanlator.Foreground = secondaryText;
        expander.Visibility = group.Alternates.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        expanderIcon.Glyph = expanded ? Icons.ChevronUp : Icons.ChevronDown;
        var copiesName = expanded ? "Hide other groups" : $"Show {group.Alternates.Count} other {(group.Alternates.Count == 1 ? "group" : "groups")}";
        ToolTipService.SetToolTip(expander, copiesName);
        AutomationProperties.SetName(expander, copiesName);
        date.Text = c.DateUpload > 0 ? Format.Relative(c.DateUpload) : string.Empty;
        date.Foreground = secondaryText;

        string state;
        if (read)
        {
            mark.Show(1);
            state = "read";
        }
        else if (group.Resume is { } copy)
        {
            var page = copy.LastPageRead;
            var total = copy.PageCount.GetValueOrDefault();
            var place = total > 0 ? $"Page {page + 1} of {total}" : $"Page {page + 1}";
            title.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run
            {
                Text = "\u2003" + place,
                FontSize = Tz.Type.Caption,
                FontWeight = FontWeights.Normal,
                Foreground = DetailsTheme.Brush("AccentTextFillColorPrimaryBrush"),
            });
            mark.Show(total > 0 ? Math.Clamp((page + 1d) / total, 0.05, 0.95) : 0.5);
            state = "in progress, " + place.ToLowerInvariant();
        }
        else
        {
            mark.Show(0);
            state = "unread";
        }

        if (!c.Readable)
        {
            trailing.Glyph = Icons.Puzzle;
            trailing.Visibility = Visibility.Visible;
            ToolTipService.SetToolTip(this, "Source not on this PC");
        }
        else if (c.ExternalUrl is not null)
        {
            trailing.Glyph = Icons.ExternalLink;
            trailing.Visibility = Visibility.Visible;
            ToolTipService.SetToolTip(this, "Opens on the publisher's site");
        }
        else
        {
            trailing.Visibility = Visibility.Collapsed;
            ToolTipService.SetToolTip(this, null);
        }

        var downloadState = BindDownload();
        var shortLabel = c.ChapterNumber >= 0 ? "Ch. " + Format.ChapterNumber(c.ChapterNumber) : label;
        AutomationProperties.SetName(this, string.Join(", ", new[] { label, name, scan, date.Text, state, downloadState }.Where(s => !string.IsNullOrWhiteSpace(s))));
        AutomationProperties.SetName(check, "Select " + shortLabel);
        var toggleName = read ? $"Mark {shortLabel} as unread" : $"Mark {shortLabel} as read";
        AutomationProperties.SetName(toggleRead, toggleName);
        ToolTipService.SetToolTip(toggleRead, read ? "Mark as unread" : "Mark as read");
        ((FontIcon)toggleRead.Content).Glyph = read ? Icons.Undo2 : Icons.Check;
        AutomationProperties.SetName(download, "Download " + shortLabel);
        AutomationProperties.SetName(more, $"More actions for {shortLabel}");
        SetSelection(isSelected, inSelectionMode);
    }

    public string? BindDownload()
    {
        downloadMark.Children.Clear();
        download.Visibility = Visibility.Collapsed;
        if (Group is not { } group)
        {
            downloadMark.Visibility = Visibility.Collapsed;
            return null;
        }
        var status = DownloadActions.StatusOf(group.Primary);
        (UIElement? mark, string? text) = status.State switch
        {
            Tsuzuki.Core.Downloads.ChapterDownloadState.Downloaded => ((UIElement?)new FontIcon { Glyph = Icons.ArrowDownToLine, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Small, Foreground = DetailsTheme.Brush("SystemFillColorSuccessBrush") }, "downloaded"),
            Tsuzuki.Core.Downloads.ChapterDownloadState.Downloading => (new ProgressRing { IsIndeterminate = status.PagesTotal == 0, Minimum = 0, Maximum = 1, Value = status.Progress, Width = Tz.Size.Glyph, Height = Tz.Size.Glyph }, "downloading"),
            Tsuzuki.Core.Downloads.ChapterDownloadState.Queued => (new FontIcon { Glyph = Icons.ArrowDownToLine, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Small, Foreground = DetailsTheme.Brush("TextFillColorTertiaryBrush") }, "queued for download"),
            Tsuzuki.Core.Downloads.ChapterDownloadState.Failed => (new FontIcon { Glyph = Icons.Alert, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Small, Foreground = DetailsTheme.Brush("SystemFillColorCautionBrush") }, "download failed"),
            _ => (null, null),
        };
        if (mark is null)
        {
            download.Visibility = group.Primary.Readable && group.Primary.ExternalUrl is null ? Visibility.Visible : Visibility.Collapsed;
            downloadMark.Visibility = Visibility.Collapsed;
            return null;
        }
        downloadMark.Children.Add(mark);
        downloadMark.Visibility = Visibility.Visible;
        ToolTipService.SetToolTip(downloadMark, char.ToUpperInvariant(text![0]) + text[1..]);
        return text;
    }

    private static string? ChapterTitle(ChapterRow c)
    {
        var name = c.Name;
        var dash = name.IndexOf(" - ", StringComparison.Ordinal);
        if (dash >= 0 && dash + 3 < name.Length)
        {
            return name[(dash + 3)..];
        }
        if (c.ChapterNumber < 0)
        {
            return null;
        }
        var label = "Chapter " + Format.ChapterNumber(c.ChapterNumber);
        if (name.Trim().Equals(label, StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }
        return name.StartsWith("Ch.", StringComparison.OrdinalIgnoreCase) || name.StartsWith("Vol.", StringComparison.OrdinalIgnoreCase) ? null : name;
    }
}

public sealed partial class ReadingMark : Grid
{
    private readonly Ellipse unread = new() { Width = Tz.Size.Mark, Height = Tz.Size.Mark, Fill = DetailsTheme.Brush("AccentFillColorDefaultBrush") };
    private readonly Ellipse track = new() { StrokeThickness = Tz.Space.Tiny, Stroke = DetailsTheme.Brush("ControlStrongStrokeColorDefaultBrush") };
    private readonly Ellipse arc = new() { StrokeThickness = Tz.Space.Tiny, Stroke = DetailsTheme.Brush("AccentFillColorDefaultBrush"), RenderTransformOrigin = new Windows.Foundation.Point(0.5, 0.5), RenderTransform = new RotateTransform { Angle = -90 } };

    public ReadingMark()
    {
        Width = Height = Tz.Size.Glyph;
        HorizontalAlignment = HorizontalAlignment.Left;
        VerticalAlignment = VerticalAlignment.Center;
        IsHitTestVisible = false;
        Children.Add(unread);
        Children.Add(track);
        Children.Add(arc);
    }

    public void Show(double read)
    {
        unread.Visibility = read <= 0 ? Visibility.Visible : Visibility.Collapsed;
        track.Visibility = arc.Visibility = read is > 0 and < 1 ? Visibility.Visible : Visibility.Collapsed;
        if (arc.Visibility == Visibility.Visible)
        {
            var around = Math.PI * (Width - Tz.Space.Tiny) / Tz.Space.Tiny;
            arc.StrokeDashArray = [read * around, around];
        }
    }
}

public static class ChapterColumns
{
    public const int Count = 5;
    private static readonly int[] Droppable = [2, 3];

    public static Thickness Outset => new(-Tz.Space.Medium, 0, -Tz.Space.Small, 0);

    public static Border Divider()
    {
        var line = new Border { Height = Tz.Space.Hairline, VerticalAlignment = VerticalAlignment.Bottom, Background = DetailsTheme.Brush("DividerStrokeColorDefaultBrush"), IsHitTestVisible = false };
        Grid.SetColumnSpan(line, Count);
        return line;
    }

    public static Grid Create()
    {
        var grid = new Grid();
        foreach (var width in Tz.Layout.ChapterColumns)
        {
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = Design.ColumnFit.Length(width) });
        }
        return grid;
    }

    public static Grid Header()
    {
        var grid = Create();
        grid.Padding = new Thickness(Tz.Space.Medium, 0, Tz.Space.Small, 0);
        grid.Margin = Outset;
        grid.MinHeight = Tz.Size.ControlSmall;
        grid.Children.Add(Divider());
        string[] labels = ["", "Chapter", "Group", "Released"];
        for (var i = 1; i < labels.Length; i++)
        {
            var text = new TextBlock { Text = labels[i], Style = DetailsTheme.Style("TzCaption"), Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush"), VerticalAlignment = VerticalAlignment.Center };
            // The first label starts on the gutter, above the reading marks.
            Grid.SetColumn(text, i == 1 ? 0 : i);
            Grid.SetColumnSpan(text, i == 1 ? 2 : 1);
            grid.Children.Add(text);
        }
        return grid;
    }

    public static void Fit(Grid grid, bool narrow) => Design.ColumnFit.Apply(grid, Tz.Layout.ChapterColumns, Droppable, narrow);
}

public sealed partial class ChapterTableFactory(Func<ChapterGroup, bool> isSelected, Func<bool> selectionMode, Func<ChapterGroup, bool> isExpanded, Func<bool> narrow, Action<ChapterTableRow> wire) : IElementFactory
{
    private readonly Stack<ChapterTableRow> pool = new();

    public UIElement GetElement(ElementFactoryGetArgs args)
    {
        if (!pool.TryPop(out var row))
        {
            row = new ChapterTableRow();
            wire(row);
        }
        var group = (ChapterGroup)args.Data;
        row.Fit(narrow());
        row.Bind(group, isSelected(group), selectionMode(), isExpanded(group));
        return row;
    }

    public void RecycleElement(ElementFactoryRecycleArgs args)
    {
        if (args.Element is ChapterTableRow row)
        {
            pool.Push(row);
        }
    }
}
