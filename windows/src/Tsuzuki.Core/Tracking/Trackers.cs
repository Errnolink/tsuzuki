using System.Globalization;
using Tsuzuki.Core.Proto;

namespace Tsuzuki.Core.Tracking;

public static class TrackerIds
{
    public const int MyAnimeList = 1;
    public const int AniList = 2;
    public const int Kitsu = 3;
    public const int MangaUpdates = 7;
    public const int Shikimori = 4;
    public const int Bangumi = 5;
    public const int MangaBaka = 11;
    public const int Comick = 12;
    public const int MdList = 60;

    /// <summary>The site behind a track. A list imported from Neko has the number 0 for MangaDex.</summary>
    public static int Service(BackupTracking track) =>
        track.SyncId == 0 && Uri.TryCreate(track.TrackingUrl, UriKind.Absolute, out var url) && url.Host.Contains("mangadex", StringComparison.OrdinalIgnoreCase)
            ? MdList
            : track.SyncId;

    public static string Label(BackupTracking track) =>
        Known(track.SyncId) || !Uri.TryCreate(track.TrackingUrl, UriKind.Absolute, out var url)
            ? Name(track.SyncId)
            : url.Host.Contains("mangadex", StringComparison.OrdinalIgnoreCase) ? "MangaDex MDList" : url.Host;

    public static long RemoteId(BackupTracking track) => track.MediaId != 0 ? track.MediaId : track.MediaIdInt;

    private static bool Known(int id) => id is MyAnimeList or AniList or Kitsu or MangaUpdates or Shikimori or Bangumi or 6 or 8 or 9 or MangaBaka or Comick or MdList;

    public static bool FollowsReading(int id) => id is MyAnimeList or AniList or Kitsu or MangaUpdates or Shikimori or Bangumi or MdList;

    public static string Name(int id) => id switch
    {
        MyAnimeList => "MyAnimeList",
        AniList => "AniList",
        Kitsu => "Kitsu",
        MangaUpdates => "MangaUpdates",
        Shikimori => "Shikimori",
        Bangumi => "Bangumi",
        6 => "Komga",
        8 => "Kavita",
        9 => "Suwayomi",
        MangaBaka => "MangaBaka",
        Comick => "Comick",
        MdList => "MangaDex MDList",
        _ => "Tracker " + id,
    };
}

public sealed record TrackStatus(int Value, string Label);

public sealed record TrackScore(double Value, string Label);

public sealed record TrackSearchResult(long RemoteId, string Title, string? Url, string? CoverUrl, int TotalChapters, string? Summary);

public interface ITrackerCredentials
{
    string? Read(int trackerId);
    void Write(int trackerId, string? secret);
}

public interface ITracker
{
    int Id { get; }
    string Name { get; }
    bool SignedIn { get; }
    string? Account => null;
    IReadOnlyList<TrackStatus> Statuses { get; }
    int ReadingStatus { get; }
    int CompletedStatus { get; }
    int PlanStatus { get; }
    int MaxScore { get; }
    IReadOnlyList<TrackScore> Scores => [.. Enumerable.Range(0, MaxScore + 1).Select(n => new TrackScore(n, n == 0 ? "-" : n.ToString(CultureInfo.InvariantCulture)))];

    string ScoreText(double score) => score > 0 ? score.ToString("0.#") : "-";
    void Logout();
    Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default);
    Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default);
    Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default);
    Task UpdateAsync(BackupTracking track, CancellationToken ct = default);
    Task UpdateAsync(BackupTracking track, BackupTracking? remote, CancellationToken ct = default) => UpdateAsync(track, ct);
}

public interface IPasswordTracker : ITracker
{
    Task LoginAsync(string username, string password, CancellationToken ct = default);
}

public sealed record BrowserSignIn(Uri Page, string? Verifier);

public interface IBrowserTracker : ITracker
{
    string? Unavailable { get; }
    bool NeedsNewSignIn { get; }
    Uri Redirect { get; }
    BrowserSignIn StartSignIn(string state);
    Task FinishSignInAsync(IReadOnlyDictionary<string, string> reply, string? verifier, CancellationToken ct = default);
}

public sealed class TrackerSignInException(string message) : Exception(message);
