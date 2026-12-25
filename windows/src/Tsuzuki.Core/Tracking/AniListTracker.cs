using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Proto;

namespace Tsuzuki.Core.Tracking;

// AniList allows 90 requests a minute, but only 30 for now, and stops short bursts without giving a number for them.
// 3 at once and then one every 2.25 s are 29 in the fullest minute. https://docs.anilist.co/guide/rate-limiting, read 25 December 2026.
public sealed class AniListTracker(HttpClient http, ITrackerCredentials credentials, string? app, TimeProvider? clock = null)
    : BrowserTracker(http, credentials, app, clock, 3, TimeSpan.FromSeconds(2.25))
{
    private const string Api = "https://graphql.anilist.co";
    private const string MediaFields = "id title{userPreferred} coverImage{large} chapters description(asHtml:false)";
    private const string EntryFields = "id status progress private score(format:POINT_100) startedAt{year month day} completedAt{year month day} media{chapters title{userPreferred}}";
    public const int Reading = 1;
    public const int Completed = 2;
    public const int Paused = 3;
    public const int Dropped = 4;
    public const int Planned = 5;
    public const int Rereading = 6;

    private static readonly (int Status, string Api, string Label)[] States =
    [
        (Reading, "CURRENT", "Reading"),
        (Completed, "COMPLETED", "Completed"),
        (Paused, "PAUSED", "Paused"),
        (Dropped, "DROPPED", "Dropped"),
        (Planned, "PLANNING", "Plan to read"),
        (Rereading, "REPEATING", "Rereading"),
    ];

    public override int Id => TrackerIds.AniList;
    public override string Name => "AniList";
    public override Uri Redirect { get; } = new("tsuzuki://anilist-auth");
    public override IReadOnlyList<TrackStatus> Statuses { get; } = [.. States.Select(s => new TrackStatus(s.Status, s.Label))];
    public override int ReadingStatus => Reading;
    public override int CompletedStatus => Completed;
    public override int PlanStatus => Planned;
    public override int MaxScore => 100;

    public override IReadOnlyList<TrackScore> Scores => Session?.ScoreFormat switch
    {
        "POINT_10" => Range(10, 10),
        "POINT_10_DECIMAL" => Range(100, 1),
        "POINT_5" => [.. new[] { 0, 10, 30, 50, 70, 90 }.Select(n => new TrackScore(n, ScoreText(n)))],
        "POINT_3" => [.. new[] { 0, 35, 60, 85 }.Select(n => new TrackScore(n, ScoreText(n)))],
        _ => Range(100, 1),
    };

    public override string ScoreText(double score) => score <= 0 ? "-" : Session?.ScoreFormat switch
    {
        "POINT_10" => ((int)(score / 10)).ToString(CultureInfo.CurrentCulture),
        "POINT_10_DECIMAL" => (score / 10).ToString("0.0", CultureInfo.CurrentCulture),
        "POINT_5" => Stars(score) + " ★",
        "POINT_3" => score <= 35 ? "😦" : score <= 60 ? "😐" : "😊",
        _ => score.ToString("0", CultureInfo.CurrentCulture),
    };

    public override BrowserSignIn StartSignIn(string state) =>
        new(new Uri($"https://anilist.co/api/v2/oauth/authorize?client_id={Uri.EscapeDataString(App!)}&response_type=token&state={Uri.EscapeDataString(state)}"), null);

    public override async Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default)
    {
        var data = await QueryAsync(
            "query($search:String){Page(perPage:20){media(search:$search,type:MANGA,format_not_in:[NOVEL]){" + MediaFields + "}}}",
            new JsonObject { ["search"] = query }, ct).ConfigureAwait(false);
        return Media(data);
    }

    public override async Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default)
    {
        if (!int.TryParse(externalId, NumberStyles.None, CultureInfo.InvariantCulture, out var id))
        {
            return null;
        }
        var data = await QueryAsync(
            "query($id:Int){Page(perPage:1){media(id:$id,type:MANGA){" + MediaFields + "}}}",
            new JsonObject { ["id"] = id }, ct).ConfigureAwait(false);
        return Media(data).FirstOrDefault();
    }

    public override async Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default)
    {
        var track = new BackupTracking { SyncId = Id, MediaId = result.RemoteId, Title = result.Title, TrackingUrl = Link(result.RemoteId), TotalChapters = result.TotalChapters, Status = Planned };
        if (await RefreshAsync(track, ct).ConfigureAwait(false) is { } listed)
        {
            return listed;
        }
        var data = await QueryAsync(
            "mutation($mediaId:Int,$status:MediaListStatus){SaveMediaListEntry(mediaId:$mediaId,status:$status){id}}",
            new JsonObject { ["mediaId"] = result.RemoteId, ["status"] = "PLANNING" }, ct).ConfigureAwait(false);
        track.LibraryId = Number(data["SaveMediaListEntry"]?["id"]);
        return track;
    }

    public override async Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
    {
        var user = Session is { } session ? long.Parse(session.User, CultureInfo.InvariantCulture) : throw new TrackerSignInException("Sign in to AniList first.");
        var data = await QueryAsync(
            "query($user:Int,$media:Int){Viewer{mediaListOptions{scoreFormat}} Page(perPage:1){mediaList(userId:$user,type:MANGA,mediaId:$media){" + EntryFields + "}}}",
            new JsonObject { ["user"] = user, ["media"] = TrackerIds.RemoteId(track) }, ct).ConfigureAwait(false);
        RememberScoreFormat(Text(data["Viewer"]?["mediaListOptions"]?["scoreFormat"]));
        if (data["Page"]?["mediaList"] is not JsonArray list)
        {
            throw Unreadable();
        }
        if (list.Count == 0 || list[0] is not JsonObject entry)
        {
            return null;
        }
        var copy = track.Clone();
        copy.LibraryId = Number(entry["id"]);
        copy.Status = States.FirstOrDefault(s => s.Api == Text(entry["status"])) is { Status: > 0 } state ? state.Status : throw Unreadable();
        copy.LastChapterRead = Number(entry["progress"]);
        copy.Score = (float)Real(entry["score"]);
        copy.Private = Flag(entry["private"]);
        copy.StartedReadingDate = TrackDates.Of((int)Number(entry["startedAt"]?["year"]), (int)Number(entry["startedAt"]?["month"]), (int)Number(entry["startedAt"]?["day"]));
        copy.FinishedReadingDate = TrackDates.Of((int)Number(entry["completedAt"]?["year"]), (int)Number(entry["completedAt"]?["month"]), (int)Number(entry["completedAt"]?["day"]));
        copy.TotalChapters = Number(entry["media"]?["chapters"]) is > 0 and var total ? (int)total : copy.TotalChapters;
        copy.Title = Text(entry["media"]?["title"]?["userPreferred"]) is { Length: > 0 } title ? title : copy.Title;
        return copy;
    }

    public override async Task UpdateAsync(BackupTracking track, BackupTracking? remote, CancellationToken ct = default)
    {
        var fields = new List<(string Name, string Type, JsonNode Value)> { ("mediaId", "Int", TrackerIds.RemoteId(track)) };
        if (remote is null || (int)remote.LastChapterRead != (int)track.LastChapterRead)
        {
            fields.Add(("progress", "Int", (int)track.LastChapterRead));
        }
        if (remote is null || remote.Status != track.Status)
        {
            fields.Add(("status", "MediaListStatus", States.First(s => s.Status == track.Status).Api));
        }
        if (remote is null ? track.Score > 0 : remote.Score != track.Score)
        {
            fields.Add(("scoreRaw", "Int", (int)Math.Round(track.Score)));
        }
        if (track.StartedReadingDate > 0 && remote is not { StartedReadingDate: > 0 })
        {
            fields.Add(("startedAt", "FuzzyDateInput", Fuzzy(track.StartedReadingDate)));
        }
        if (track.FinishedReadingDate > 0 && remote is not { FinishedReadingDate: > 0 })
        {
            fields.Add(("completedAt", "FuzzyDateInput", Fuzzy(track.FinishedReadingDate)));
        }
        if (remote is null && track.Private)
        {
            fields.Add(("private", "Boolean", true));
        }
        await QueryAsync(
            "mutation(" + string.Join(',', fields.Select(f => $"${f.Name}:{f.Type}")) + "){SaveMediaListEntry(" + string.Join(',', fields.Select(f => $"{f.Name}:${f.Name}")) + "){id}}",
            new JsonObject(fields.Select(f => KeyValuePair.Create<string, JsonNode?>(f.Name, f.Value))), ct).ConfigureAwait(false);
    }

    private protected override Task<TrackerTokens> RedeemAsync(string app, IReadOnlyDictionary<string, string> reply, string? verifier, CancellationToken ct)
    {
        if (!reply.TryGetValue("access_token", out var token) || token.Length == 0)
        {
            throw new TrackerSignInException("AniList sent no sign-in back.");
        }
        var lasts = reply.TryGetValue("expires_in", out var text) && long.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out var seconds) && seconds is > 0 and < 315360000
            ? TimeSpan.FromSeconds(seconds)
            : TimeSpan.FromDays(365);
        return Task.FromResult(new TrackerTokens(token, null, Time.GetUtcNow() + lasts));
    }

    private protected override async Task<TrackerPerson> WhoAsync(string token, CancellationToken ct)
    {
        var body = await CallAsAsync(token, () => Request("query{Viewer{id name mediaListOptions{scoreFormat}}}", []), ct).ConfigureAwait(false);
        var viewer = body?["data"]?["Viewer"];
        return Number(viewer?["id"]) is > 0 and var id
            ? new TrackerPerson(id.ToString(CultureInfo.InvariantCulture), Text(viewer?["name"]) ?? "AniList user " + id, Text(viewer?["mediaListOptions"]?["scoreFormat"]))
            : throw Unreadable();
    }

    private protected override bool TokenRefused(HttpStatusCode status, JsonNode? body) =>
        status == HttpStatusCode.Unauthorized
        || body?["errors"] is JsonArray errors && errors.Any(e => Text(e?["message"]) is { } message
            && (message.Contains("invalid token", StringComparison.OrdinalIgnoreCase) || message.Contains("unauthorized", StringComparison.OrdinalIgnoreCase)));

    private protected override bool Failed(HttpStatusCode status, JsonNode? body) =>
        base.Failed(status, body) || body?["errors"] is JsonArray { Count: > 0 };

    private async Task<JsonNode> QueryAsync(string query, JsonObject variables, CancellationToken ct) =>
        (await CallAsync(() => Request(query, variables), ct).ConfigureAwait(false))?["data"] ?? throw Unreadable();

    private static HttpRequestMessage Request(string query, JsonObject variables) => new(HttpMethod.Post, Api)
    {
        Content = new StringContent(new JsonObject { ["query"] = query, ["variables"] = variables.DeepClone() }.ToJsonString(), Encoding.UTF8, "application/json"),
    };

    private static List<TrackSearchResult> Media(JsonNode data) =>
        [.. (data["Page"]?["media"] as JsonArray ?? []).Where(m => Number(m?["id"]) > 0).Select(m => new TrackSearchResult(
            Number(m!["id"]),
            Text(m["title"]?["userPreferred"]) ?? string.Empty,
            Link(Number(m["id"])),
            Text(m["coverImage"]?["large"]),
            (int)Number(m["chapters"]),
            Text(m["description"])))];

    private static string Link(long id) => "https://anilist.co/manga/" + id.ToString(CultureInfo.InvariantCulture);

    private static JsonObject Fuzzy(long epochMs)
    {
        var day = TrackDates.Day(epochMs);
        return new JsonObject { ["year"] = day.Year, ["month"] = day.Month, ["day"] = day.Day };
    }

    private static int Stars(double score) => score < 30 ? 1 : score < 50 ? 2 : score < 70 ? 3 : score < 90 ? 4 : 5;

    private IReadOnlyList<TrackScore> Range(int steps, int size) =>
        [.. Enumerable.Range(0, steps + 1).Select(n => new TrackScore(n * size, ScoreText(n * size)))];
}
