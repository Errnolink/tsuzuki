using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Library;
using Tsuzuki.Presentation;
using Windows.Foundation;

namespace Tsuzuki.App.Next;

public sealed partial class HomeContinueCard : Button
{
    private readonly CoverImage cover = new() { DecodeWidth = 320 };
    private readonly TextBlock title = ShellTheme.Text(string.Empty, "TzCaption");
    private readonly TextBlock chapter = ShellTheme.Text(string.Empty, "TzCaption");
    private readonly Border shade = new();
    private readonly Border footer;
    private readonly CardPanel panel;
    private readonly Border card;
    private SolidColorBrush tint = new(CoverPalette.NeutralFooter.ToColor());

    public HomeContinueCard()
    {
        Style = CoverTile.BareStyle;
        HorizontalAlignment = HorizontalAlignment.Stretch;
        VerticalAlignment = VerticalAlignment.Stretch;
        VerticalContentAlignment = VerticalAlignment.Stretch;
        title.FontWeight = FontWeights.SemiBold;
        title.TextWrapping = TextWrapping.Wrap;
        title.MaxLines = Tz.TitleLines;
        title.Foreground = chapter.Foreground = ShellTheme.Brush("TzOnImage");
        title.TextAlignment = chapter.TextAlignment = TextAlignment.Center;
        chapter.Opacity = CoverPalette.FooterSecondary;
        chapter.TextWrapping = TextWrapping.Wrap;
        chapter.MaxLines = 2;
        footer = new Border { Child = shade };
        panel = new CardPanel(cover, footer, new StackPanel { Spacing = Tz.Space.Tiny, Children = { title, chapter } });
        card = new Border { CornerRadius = Tz.Radius("TzCardRadius"), Child = panel };
        Paint();
        Content = card;
        cover.ImageLoaded += (_, _) => ApplyRatio();
        PointerEntered += (_, _) => shade.Background = ShellTheme.Brush("TzCardShade");
        PointerExited += (_, _) => shade.Background = null;
        Click += (_, _) => _ = Log.Guard("home-continue", ContinueAsync);
        var menu = new MenuFlyout();
        var resume = new MenuFlyoutItem { Text = "Continue", Icon = ShellTheme.Glyph(Icons.Play) };
        resume.Click += (_, _) => _ = Log.Guard("home-continue", ContinueAsync);
        var details = new MenuFlyoutItem { Text = "Open details", Icon = ShellTheme.Glyph(Icons.Info) };
        details.Click += (_, _) => _ = Log.Guard("home-details", () => Entry is { } e ? AppNav.OpenDetailsAsync(e.MangaId, cover) : Task.CompletedTask);
        menu.Items.Add(resume);
        menu.Items.Add(details);
        ContextFlyout = menu;
    }

    public ContinueEntry? Entry { get; private set; }

    public FrameworkElement CoverElement => cover;

    internal (FrameworkElement Card, FrameworkElement Footer, TextBlock Title, TextBlock Chapter) Parts => (card, footer, title, chapter);

    // Behind a cover that fills the width the tint would show as a dark hairline at the rounded edge.
    private void Paint()
    {
        footer.Background = tint;
        card.Background = cover.Stretch == Stretch.Uniform ? tint : null;
    }

    private void ApplyRatio()
    {
        var url = Entry?.ThumbnailUrl;
        var ratio = CoverImage.RatioOf(url)
            ?? (url is not null && Services.Engine?.Covers.Ratios?.Get(CoverRatioStore.CanonicalKey(url)) is { } tall and > 0 ? 1 / tall : null);
        cover.Stretch = ResumeCardLayout.FillsWidth(ratio) ? Stretch.Fill : Stretch.Uniform;
        panel.Ratio = ratio;
        Paint();
    }

    public void Bind(ContinueEntry entry)
    {
        Entry = entry;
        cover.SourceId = entry.CoverSource;
        cover.Url = entry.ThumbnailUrl;
        ApplyRatio();
        title.Text = entry.Title;
        var label = ChapterLine(entry);
        chapter.Text = label;
        ToolTipService.SetToolTip(this, string.IsNullOrEmpty(entry.LastDevice) ? entry.Title : $"{entry.Title}\nLast read on {entry.LastDevice}");
        var place = entry.LastPageRead <= 0 ? "Start" : entry.PageCount is > 0
            ? $"Page {entry.LastPageRead + 1} of {entry.PageCount}" : $"Page {entry.LastPageRead + 1}";
        _ = Log.Guard("home-card-tint", async () =>
        {
            var color = await CoverColors.FooterAsync(entry.ThumbnailUrl, entry.CoverSource);
            if (Entry == entry)
            {
                tint = new SolidColorBrush(color.ToColor());
                Paint();
            }
        });
        AutomationProperties.SetName(this, $"Continue {entry.Title}, {label}, {place}");
    }

    private Task ContinueAsync() =>
        Entry is { } e ? MangaActions.OpenChapterAsync(e.MangaId, e.ChapterId, cover) : Task.CompletedTask;

    public static string ChapterLine(ContinueEntry e) =>
        e.ChapterNumber >= 0 ? "Chapter " + Format.ChapterNumber(e.ChapterNumber) : e.ChapterName;

    public static double? Fraction(ContinueEntry e) =>
        e.PageCount is int pages && pages > 0 && e.LastPageRead > 0 ? Math.Clamp((e.LastPageRead + 1) / (double)pages, 0, 1) : null;

    private sealed partial class CardPanel : Panel
    {
        private readonly FrameworkElement cover;
        private readonly FrameworkElement footer;
        private readonly FrameworkElement text;
        private double? ratio;

        public CardPanel(FrameworkElement cover, FrameworkElement footer, FrameworkElement text)
        {
            this.cover = cover;
            this.footer = footer;
            this.text = text;
            Children.Add(footer);
            Children.Add(cover);
            Children.Add(text);
        }

        public double? Ratio
        {
            set
            {
                if (ratio != value)
                {
                    ratio = value;
                    InvalidateMeasure();
                }
            }
        }

        protected override Size MeasureOverride(Size available)
        {
            var width = double.IsInfinity(available.Width) ? Tz.Layout.ShelfCover : available.Width;
            text.Measure(new Size(ResumeCardLayout.TextWidth(width, Tz.Space), double.PositiveInfinity));
            cover.Measure(new Size(width, ResumeCardLayout.CoverHeight(width, ratio)));
            footer.Measure(new Size(width, double.PositiveInfinity));
            return new Size(width, ResumeCardLayout.Height(width, ratio, text.DesiredSize.Height, Tz.Space));
        }

        protected override Size ArrangeOverride(Size final)
        {
            var parts = ResumeCardLayout.Arrange(final.Width, final.Height, ratio, text.DesiredSize.Height, Tz.Space);
            cover.Arrange(ContainerTransform.ToRect(parts.Cover));
            // Reaches under the cover, so rounding to device pixels cannot open a line between the two.
            footer.Arrange(ContainerTransform.ToRect(parts.Footer with { Y = parts.Footer.Y - Tz.Space.Tiny, Height = parts.Footer.Height + Tz.Space.Tiny }));
            text.Arrange(ContainerTransform.ToRect(parts.Text));
            return final;
        }
    }
}
