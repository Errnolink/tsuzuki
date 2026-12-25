using System.Numerics;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;

namespace Tsuzuki.App.Next;

public sealed partial class CoverTile : Button
{
    private static Style? tileStyle;

    internal static Style BareStyle => tileStyle ??= (Style)Microsoft.UI.Xaml.Markup.XamlReader.Load(
            """
            <Style xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" TargetType="Button">
              <Setter Property="Background" Value="Transparent" />
              <Setter Property="Padding" Value="0" />
              <Setter Property="UseSystemFocusVisuals" Value="True" />
              <Setter Property="FocusVisualMargin" Value="-4" />
              <Setter Property="HorizontalAlignment" Value="Stretch" />
              <Setter Property="HorizontalContentAlignment" Value="Stretch" />
              <Setter Property="VerticalContentAlignment" Value="Top" />
              <Setter Property="Template">
                <Setter.Value>
                  <ControlTemplate TargetType="Button">
                    <ContentPresenter Content="{TemplateBinding Content}" HorizontalContentAlignment="Stretch" VerticalContentAlignment="{TemplateBinding VerticalContentAlignment}" />
                  </ControlTemplate>
                </Setter.Value>
              </Setter>
            </Style>
            """);
    private static Style? roundStyle;
    private readonly Border coverFrame;
    private readonly CoverImage cover;
    private readonly CoverSlot coverSlot;
    private readonly Border badge;
    private readonly TextBlock badgeText;
    private readonly Border missing;
    private readonly Border check;
    private readonly Grid progress;
    private readonly Grid overlay;
    private readonly Button continueButton;
    private readonly Button moreButton;
    private readonly TextBlock title;
    private readonly TextBlock caption;
    private bool hovered;
    private readonly TextBlock ghostTitle;
    private readonly TextBlock overlayTitle;
    private readonly GradientStop overlayShade = new() { Offset = 1 };
    private bool selectionActive;
    private bool selected;
    private bool showTitle = true;

    public CoverTile()
    {
        Style = BareStyle;
        cover = new CoverImage { DecodeWidth = 320 };

        badgeText = new TextBlock
        {
            FontSize = Tz.Type.Caption * Tz.RenderScale,
            FontWeight = FontWeights.SemiBold,
            Foreground = LibraryActions.Brush("TextOnAccentFillColorPrimaryBrush"),
            TextLineBounds = TextLineBounds.Tight,
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
        };
        badge = new Border
        {
            Background = LibraryActions.Brush("AccentFillColorDefaultBrush"),
            CornerRadius = Design.Tz.Radius("TzPillRadius"),
            Padding = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0),
            MinWidth = Tz.Size.Badge,
            MinHeight = Tz.Size.Badge,
            HorizontalAlignment = HorizontalAlignment.Right,
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, Tz.Space.Compact, Tz.Space.Compact, 0),
            Child = badgeText,
        };

        missing = new Border
        {
            Margin = new Thickness(0, 0, Tz.Space.XSmall, 0),
            VerticalAlignment = VerticalAlignment.Center,
            Child = new FontIcon { Glyph = Icons.Puzzle, FontFamily = LibraryActions.Symbols, FontSize = Tz.Icon.Medium, Foreground = LibraryActions.Brush("TextFillColorSecondaryBrush") },
        };
        ToolTipService.SetToolTip(missing, "Source not on this PC");
        AutomationProperties.SetName(missing, "Source not on this PC");

        check = new Border
        {
            Margin = new Thickness(0, 0, Tz.Space.XSmall, 0),
            Width = Tz.Size.GlyphBox,
            Height = Tz.Size.GlyphBox,
            VerticalAlignment = VerticalAlignment.Center,
            CornerRadius = Design.Tz.Radius("TzPillRadius"),
            Background = LibraryActions.Brush("TzAccent"),
            Visibility = Visibility.Collapsed,
            Child = new FontIcon
            {
                Glyph = Icons.Check,
                FontFamily = LibraryActions.Symbols,
                FontSize = Tz.Icon.Small,
                Foreground = LibraryActions.Brush("TzOnAccent"),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            },
        };

        progress = new Grid
        {
            Height = Tz.Size.Progress,
            VerticalAlignment = VerticalAlignment.Bottom,
            Background = LibraryActions.Brush("TzOnImageScrim"),
            IsHitTestVisible = false,
            ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition() },
        };
        progress.Children.Add(new Border { Background = LibraryActions.Brush("AccentFillColorDefaultBrush") });

        continueButton = Round(Icons.Play, "Continue", Tz.Size.ControlSmall, play: true);
        continueButton.HorizontalAlignment = HorizontalAlignment.Left;
        continueButton.Click += (_, _) => _ = Log.Guard("next-tile-continue", () => Data is { } data ? MangaActions.ContinueAsync(data.MangaId, coverFrame) : Task.CompletedTask);
        moreButton = Round(Icons.More, "More actions", Tz.Size.ControlSmall, play: false);
        moreButton.HorizontalAlignment = HorizontalAlignment.Right;
        moreButton.Click += (_, _) => ShowActions(moreButton, null);

        overlay = new Grid
        {
            Opacity = 0,
            IsHitTestVisible = false,
            Padding = new Thickness(Tz.Space.Small, 0, Tz.Space.Small, Tz.Space.Small),
            Background = new LinearGradientBrush
            {
                StartPoint = new Windows.Foundation.Point(0, 0.45),
                EndPoint = new Windows.Foundation.Point(0, 1),
                GradientStops =
                {
                    new GradientStop { Color = Microsoft.UI.Colors.Transparent, Offset = 0 },
                    overlayShade,
                },
            },
            OpacityTransition = Motion.Reduced ? null : new ScalarTransition { Duration = TimeSpan.FromMilliseconds(167) },
        };
        overlay.Children.Add(continueButton);
        overlay.Children.Add(moreButton);
        overlayTitle = new TextBlock
        {
            Style = LibraryActions.Style("TzBodyStrong"),
            Foreground = LibraryActions.Brush("TzOnImage"),
            FontSize = Tz.Type.Small,
            LineHeight = Tz.Type.SmallLine,
            TextWrapping = TextWrapping.Wrap,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 3,
            VerticalAlignment = VerticalAlignment.Bottom,
            Margin = new Thickness(0, 0, 0, Tz.Size.ControlSmall + Tz.Space.Compact),
            Visibility = Visibility.Collapsed,
        };
        overlay.Children.Add(overlayTitle);
        ghostTitle = new TextBlock
        {
            Style = LibraryActions.Style("TzBody"),
            Foreground = LibraryActions.Brush("TextFillColorSecondaryBrush"),
            TextAlignment = TextAlignment.Center,
            TextWrapping = TextWrapping.Wrap,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 4,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(Tz.Space.Small),
            Visibility = Visibility.Collapsed,
        };
        ShadeOverlay();

        var coverGrid = new Grid();
        coverGrid.Children.Add(ghostTitle);
        coverGrid.Children.Add(cover);
        coverGrid.Children.Add(overlay);
        coverGrid.Children.Add(progress);
        coverGrid.Children.Add(badge);

        coverFrame = new Border
        {
            CornerRadius = Design.Tz.Radius("TzCoverRadius"),
            BorderBrush = LibraryActions.Brush("CardStrokeColorDefaultBrush"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Background = LibraryActions.Brush("TzCardBackground"),
            Child = coverGrid,
            TranslationTransition = new Vector3Transition { Duration = TimeSpan.FromMilliseconds(167) },
        };

        coverSlot = new CoverSlot(coverFrame, cover);

        title = new TextBlock
        {
            Style = LibraryActions.Style("TzBodyStrong"),
            FontSize = Tz.Type.Small * Tz.RenderScale,
            LineHeight = Tz.Type.SmallLine * Tz.TextScale,
            MinHeight = Tz.TitleHeight,
            TextWrapping = TextWrapping.Wrap,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = Tz.TitleLines,
            Margin = new Thickness(0, Tz.Space.Compact, 0, 0),
        };
        caption = new TextBlock
        {
            Style = LibraryActions.Style("TzCaption"),
            Foreground = LibraryActions.Brush("TextFillColorSecondaryBrush"),
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 1,
        };

        var marks = new StackPanel { Orientation = Orientation.Horizontal, Children = { check, missing } };
        var captionRow = new Grid
        {
            ColumnDefinitions = { new ColumnDefinition { Width = GridLength.Auto }, new ColumnDefinition() },
        };
        Grid.SetColumn(caption, 1);
        captionRow.Children.Add(marks);
        captionRow.Children.Add(caption);

        var root = new StackPanel();
        root.Children.Add(coverSlot);
        root.Children.Add(title);
        root.Children.Add(captionRow);
        Content = root;

        PointerEntered += (_, _) => Hover(true);
        PointerExited += (_, _) => Hover(false);
        PointerCanceled += (_, _) => Hover(false);
        GotFocus += (_, _) => Hover(true);
        LostFocus += (_, _) => Hover(IsPointerOver);
        Click += OnClick;
        ContextRequested += (_, e) =>
        {
            e.Handled = true;
            ShowActions(this, e);
        };
    }

    public static readonly DependencyProperty DataProperty = DependencyProperty.Register(
        nameof(Data), typeof(TileData), typeof(CoverTile), new PropertyMetadata(null, (d, _) => ((CoverTile)d).Bind()));

    public TileData? Data
    {
        get => (TileData?)GetValue(DataProperty);
        set => SetValue(DataProperty, value);
    }

    public FrameworkElement CoverElement => coverFrame;

    public bool ShowTitle
    {
        get => showTitle;
        set
        {
            if (showTitle == value)
            {
                return;
            }
            showTitle = value;
            title.Visibility = caption.Visibility = value ? Visibility.Visible : Visibility.Collapsed;
            overlayTitle.Visibility = ghostTitle.Visibility = value ? Visibility.Collapsed : Visibility.Visible;
            ShadeOverlay();
        }
    }

    private void ShadeOverlay()
    {
        var shade = (Windows.UI.Color)Application.Current.Resources["TzOnImageScrimBase"];
        shade.A = showTitle ? (byte)0x73 : (byte)0xD9;
        overlayShade.Color = shade;
    }

    public void SetCoverRatio(double ratio) => coverSlot.SetSlotRatio(ratio);

    public event EventHandler<CoverTile>? Clicked;

    public bool SelectionActive
    {
        get => selectionActive;
        set
        {
            selectionActive = value;
            if (value)
            {
                Hover(false);
            }
            else if (selected)
            {
                Selected = false;
            }
            UpdateSelectionStatus();
        }
    }

    public bool Selected
    {
        get => selected;
        set
        {
            if (selected == value)
            {
                return;
            }
            selected = value;
            check.Visibility = value ? Visibility.Visible : Visibility.Collapsed;
            if (value)
            {
                Hover(false);
            }
            UpdateSelectionStatus();
        }
    }

    private void UpdateSelectionStatus()
    {
        AutomationProperties.SetItemStatus(this, selected ? "selected" : selectionActive ? "not selected" : string.Empty);
    }

    private LibraryEntry? Entry => Data?.Tag as LibraryEntry;

    private void Bind()
    {
        if (Data is not { } data)
        {
            return;
        }
        title.Text = data.Title;
        overlayTitle.Text = data.Title;
        ghostTitle.Text = data.Title;
        caption.Text = data.Caption;
        ToolTipService.SetToolTip(title, data.Title);
        cover.SourceId = data.CoverSource;
        if (cover.Url != data.ThumbnailUrl)
        {
            cover.Url = data.ThumbnailUrl;
        }
        else if (data.ThumbnailUrl is not null && !cover.HasSource)
        {
            cover.Reload();
        }
        badge.Visibility = data.Badge > 0 ? Visibility.Visible : Visibility.Collapsed;
        badgeText.Text = data.Badge > 999 ? "999+" : data.Badge.ToString();
        missing.Visibility = data.SourceMissing ? Visibility.Visible : Visibility.Collapsed;
        coverSlot.FitFrame();
        var (read, total) = Entry is { } entry ? LibraryActions.Progress(entry) : (0, 0);
        if (read > 0 && read < total)
        {
            progress.ColumnDefinitions[0].Width = new GridLength(read, GridUnitType.Star);
            progress.ColumnDefinitions[1].Width = new GridLength(total - read, GridUnitType.Star);
            progress.Visibility = Visibility.Visible;
        }
        else
        {
            progress.Visibility = Visibility.Collapsed;
        }
        var name = data.Title;
        if (data.Badge > 0)
        {
            name += $", {data.Badge} unread";
        }
        if (data.Caption.Length > 0)
        {
            name += ", " + data.Caption;
        }
        if (data.SourceMissing)
        {
            name += ", source not on this PC";
        }
        AutomationProperties.SetName(this, name);
        Hover(!selectionActive && (IsPointerOver || FocusState != FocusState.Unfocused));
    }

    private void OnClick(object sender, RoutedEventArgs e)
    {
        if (ReferenceEquals(e.OriginalSource, continueButton) || ReferenceEquals(e.OriginalSource, moreButton) || Data is null)
        {
            return;
        }
        Clicked?.Invoke(this, this);
    }

    private void ShowActions(FrameworkElement target, ContextRequestedEventArgs? e)
    {
        if (Data is { } data)
        {
            LibraryActions.ShowFlyout(target, e, data.MangaId, data.Title, Entry, coverFrame);
        }
    }

    private void Hover(bool on)
    {
        on &= !selectionActive;
        if (on == hovered)
        {
            return;
        }
        hovered = on;
        overlay.Opacity = on ? 1 : 0;
        overlay.IsHitTestVisible = on;
        if (Motion.Reduced)
        {
            return;
        }
        if (on && coverFrame.Shadow is null)
        {
            coverFrame.Shadow = new ThemeShadow();
        }
        coverFrame.Translation = on ? new Vector3(0, -3, 16) : Vector3.Zero;
    }

    private static Button Round(string glyph, string label, double size, bool play)
    {
        roundStyle ??= (Style)Microsoft.UI.Xaml.Markup.XamlReader.Load(
            """
            <Style xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" TargetType="Button">
              <Setter Property="Padding" Value="0" />
              <Setter Property="IsTabStop" Value="False" />
              <Setter Property="BorderThickness" Value="0" />
              <Setter Property="Template">
                <Setter.Value>
                  <ControlTemplate TargetType="Button">
                    <Grid x:Name="Root" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" Background="{TemplateBinding Background}" CornerRadius="{TemplateBinding CornerRadius}">
                      <VisualStateManager.VisualStateGroups>
                        <VisualStateGroup x:Name="CommonStates">
                          <VisualState x:Name="Normal" />
                          <VisualState x:Name="PointerOver">
                            <VisualState.Setters>
                              <Setter Target="Root.Opacity" Value="0.88" />
                            </VisualState.Setters>
                          </VisualState>
                          <VisualState x:Name="Pressed">
                            <VisualState.Setters>
                              <Setter Target="Root.Opacity" Value="0.72" />
                            </VisualState.Setters>
                          </VisualState>
                        </VisualStateGroup>
                      </VisualStateManager.VisualStateGroups>
                      <ContentPresenter HorizontalAlignment="Center" VerticalAlignment="Center" Content="{TemplateBinding Content}" Foreground="{TemplateBinding Foreground}" />
                    </Grid>
                  </ControlTemplate>
                </Setter.Value>
              </Setter>
            </Style>
            """);
        var button = new Button
        {
            Style = roundStyle,
            Width = size,
            Height = size,
            CornerRadius = Design.Tz.Radius("TzPillRadius"),
            VerticalAlignment = VerticalAlignment.Bottom,
            Background = play ? LibraryActions.Brush("TzText") : LibraryActions.Brush("TzOnImageScrim"),
            Foreground = play ? LibraryActions.Brush("TzBackground") : LibraryActions.Brush("TzOnImage"),
            Content = LibraryActions.Glyph(glyph, play ? Tz.Icon.Small : Tz.Icon.Medium),
        };
        AutomationProperties.SetName(button, label);
        ToolTipService.SetToolTip(button, label);
        return button;
    }
}
