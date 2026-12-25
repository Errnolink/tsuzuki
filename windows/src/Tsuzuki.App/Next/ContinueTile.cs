using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Library;

namespace Tsuzuki.App.Next;

public sealed partial class ContinueTile : Button
{
    private static Style? tileStyle;

    private readonly CoverImage cover = new() { DecodeWidth = 168 };
    private readonly Border coverFrame;
    private readonly AspectBox aspect;
    private readonly TextBlock title = new()
    {
        Style = StyleOf("TzBodyStrong"),
        TextTrimming = TextTrimming.CharacterEllipsis,
        TextWrapping = TextWrapping.Wrap,
        MaxLines = 2,
        Height = Tz.Size.Control,
        VerticalAlignment = VerticalAlignment.Top,
        Margin = new Thickness(0, Tz.Space.Small, 0, 0),
    };
    private readonly TextBlock sub = new()
    {
        Style = StyleOf("TzCaption"),
        Foreground = Brush("TextFillColorSecondaryBrush"),
        TextTrimming = TextTrimming.CharacterEllipsis,
        MaxLines = 1,
        Margin = new Thickness(0, Tz.Space.Tiny, 0, 0),
    };
    private readonly Grid progress;

    public ContinueTile()
    {
        Style = tileStyle ??= (Style)Microsoft.UI.Xaml.Markup.XamlReader.Load(
            """
            <Style xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" TargetType="Button">
              <Setter Property="Background" Value="Transparent" />
              <Setter Property="BorderThickness" Value="0" />
              <Setter Property="Padding" Value="0" />
              <Setter Property="HorizontalAlignment" Value="Left" />
              <Setter Property="HorizontalContentAlignment" Value="Left" />
              <Setter Property="VerticalContentAlignment" Value="Top" />
              <Setter Property="Template">
                <Setter.Value>
                  <ControlTemplate TargetType="Button">
                    <ContentPresenter Content="{TemplateBinding Content}" />
                  </ControlTemplate>
                </Setter.Value>
              </Setter>
            </Style>
            """);

        coverFrame = new Border
        {
            CornerRadius = Design.Tz.Radius("TzCoverRadius"),
            BorderBrush = Brush("CardStrokeColorDefaultBrush"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Background = Brush("TzCardBackground"),
        };
        aspect = new AspectBox { Ratio = 1.5 };
        aspect.Children.Add(cover);

        var coverGrid = new Grid();
        coverGrid.Children.Add(aspect);

        progress = new Grid
        {
            Height = Tz.Size.Progress,
            CornerRadius = Design.Tz.Radius("TzHairlineRadius"),
            Background = Brush("TzChipCount"),
            Margin = new Thickness(0, Tz.Space.Compact, 0, 0),
            Opacity = 0,
            ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition() },
        };
        progress.Children.Add(new Border { Background = Brush("AccentFillColorDefaultBrush"), CornerRadius = new CornerRadius(Design.Tz.Radius("TzHairlineRadius").TopLeft, 0, 0, Design.Tz.Radius("TzHairlineRadius").TopLeft) });

        var text = new StackPanel();
        text.Children.Add(title);
        text.Children.Add(sub);
        text.Children.Add(progress);

        coverFrame.Child = coverGrid;
        var root = new StackPanel();
        root.Children.Add(coverFrame);
        root.Children.Add(text);
        Content = root;

        Width = Tz.Measure.Short;
        coverFrame.Width = Tz.Measure.Short;
        VerticalAlignment = VerticalAlignment.Bottom;
        cover.ImageLoaded += (_, _) => ApplyRatio();

        Click += (_, _) => Open();

        var menu = new MenuFlyout();
        var resume = new MenuFlyoutItem { Text = "Continue", Icon = new FontIcon { Glyph = Icons.Play, FontFamily = LibraryActions.Symbols } };
        resume.Click += (_, _) => Open();
        var details = new MenuFlyoutItem { Text = "Open details", Icon = new FontIcon { Glyph = Icons.Info, FontFamily = LibraryActions.Symbols } };
        details.Click += (_, _) => _ = Log.Guard("feed-shelf-details", () => Entry is { } entry ? AppNav.OpenDetailsAsync(entry.MangaId, coverFrame) : Task.CompletedTask);
        menu.Items.Add(resume);
        menu.Items.Add(details);
        ContextFlyout = menu;
    }

    public ContinueEntry? Entry { get; private set; }

    public FrameworkElement CoverElement => coverFrame;

    public void Bind(ContinueEntry entry)
    {
        Entry = entry;
        cover.SourceId = entry.CoverSource;
        if (cover.Url != entry.ThumbnailUrl)
        {
            cover.Url = entry.ThumbnailUrl;
        }
        else if (entry.ThumbnailUrl is not null && !cover.HasSource)
        {
            cover.Reload();
        }
        ApplyRatio();
        title.Text = entry.Title;
        ToolTipService.SetToolTip(title, entry.Title);
        var chapter = entry.ChapterNumber >= 0 ? "Ch. " + Format.ChapterNumber(entry.ChapterNumber) : entry.ChapterName;
        sub.Text = chapter;
        if (HomeContinueCard.Fraction(entry) is { } fraction)
        {
            progress.ColumnDefinitions[0].Width = new GridLength(fraction, GridUnitType.Star);
            progress.ColumnDefinitions[1].Width = new GridLength(1 - fraction, GridUnitType.Star);
            progress.Opacity = 1;
        }
        else
        {
            progress.Opacity = 0;
        }
        var page = entry.PageCount is > 0 ? $"page {entry.LastPageRead + 1} of {entry.PageCount}" : $"page {entry.LastPageRead + 1}";
        AutomationProperties.SetName(this, $"Continue {entry.Title}, {chapter}, {page}");
    }

    private void ApplyRatio()
    {
        var ratio = CoverImage.RatioOf(cover.Url) is { } widthOverHeight and > 0 ? 1 / widthOverHeight : 1.5;
        if (Math.Abs(aspect.Ratio - ratio) > 0.001)
        {
            aspect.Ratio = ratio;
            aspect.InvalidateMeasure();
        }
    }

    private void Open() =>
        _ = Log.Guard("feed-shelf-open", () => Entry is { } entry
            ? MangaActions.OpenChapterAsync(entry.MangaId, entry.ChapterId, coverFrame)
            : Task.CompletedTask);

    private static Style StyleOf(string key) => (Style)Application.Current.Resources[key];

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];
}
