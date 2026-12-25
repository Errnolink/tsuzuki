using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Tsuzuki.Core.Tracking;

namespace Tsuzuki.App.Design;

/// <summary>The logo of a tracking site, the same drawings as in the Android app (its res/drawable/brand_*).</summary>
public static class TrackerLogo
{
    public static Border Tile(int trackerId, string name)
    {
        var tile = new Border
        {
            Width = Tz.Size.ControlSmall,
            Height = Tz.Size.ControlSmall,
            CornerRadius = Tz.Radius("TzControlRadius"),
            Background = Theme.Brush("TzTonalFill"),
        };
        tile.Child = File(trackerId) is { } file
            ? new Border
            {
                CornerRadius = tile.CornerRadius,
                Background = new ImageBrush { ImageSource = new BitmapImage(new Uri("ms-appx:///Assets/Trackers/" + file + ".png")), Stretch = Stretch.UniformToFill },
            }
            : new TextBlock
            {
                Text = name.Trim() is { Length: > 0 } text ? text[..1].ToUpperInvariant() : "?",
                FontSize = Tz.Type.Body,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = Theme.Brush("TzTextSecondary"),
                TextLineBounds = TextLineBounds.Tight,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            };
        return tile;
    }

    private static string? File(int trackerId) => trackerId switch
    {
        TrackerIds.MyAnimeList => "myanimelist",
        TrackerIds.AniList => "anilist",
        TrackerIds.Kitsu => "kitsu",
        TrackerIds.Shikimori => "shikimori",
        TrackerIds.Bangumi => "bangumi",
        6 => "komga",
        TrackerIds.MangaUpdates => "mangaupdates",
        8 => "kavita",
        9 => "suwayomi",
        TrackerIds.MangaBaka => "mangabaka",
        TrackerIds.Comick => "comick",
        TrackerIds.MdList => "mangadex",
        _ => null,
    };
}
