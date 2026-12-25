using System.Globalization;
using System.Net;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Proto;

namespace Tsuzuki.Core.Tracking;

// MyAnimeList publishes no limit and answers 403 when it is asked too much. 5 at once and then one a second are our own careful choice.
// "Common status codes" in https://myanimelist.net/apiconfig/references/api/v2, read 25 December 2026.
public sealed class MyAnimeListTracker(HttpClient http, ITrackerCredentials credentials, string? app, TimeProvider? clock = null)
    : BrowserTracker(http, credentials, app, clock, 5, TimeSpan.FromSeconds(1))
{
    private const string Api = "https://api.myanimelist.net/v2";
    private const string OAuth = "https://myanimelist.net/v1/oauth2/";
    private const string MediaFields = "id,title,num_chapters,main_picture,synopsis,media_type";
    public const int Reading = 1;
    public const int Completed = 2;
    public const int OnHold = 3;
    public const int Dropped = 4;
    public const int Planned = 6;
    public const int Rereading = 7;

    private static readonly (int Status, string Api, string Label)[] States =
    [
        (Reading, "reading", "Reading"),
        (Completed, "completed", "Completed"),
        (OnHold, "on_hold", "On hold"),
        (Dropped, "dropped", "Dropped"),
        (Planned, "plan_to_read", "Plan to read"),
        (Rereading, "reading", "Rereading"),
    ];

    public override int Id => TrackerIds.MyAnimeList;
    public override string Name => "MyAnimeList";
    public override Uri Redirect { get; } = new("tsuzuki://myanimelist-auth");
    public override IReadOnlyList<TrackStatus> Statuses { get; } = [.. States.Select(s => new TrackStatus(s.Status, s.Label))];
    public override int ReadingStatus => Reading;
    public override int CompletedStatus => Completed;
    public override int PlanStatus => Planned;
    public override int MaxScore => 10;

    public override BrowserSignIn StartSignIn(string state)
    {
        var verifier = TrackerSignInDesk.RandomToken(96);
        return new(new Uri(OAuth + "authorize?response_type=code&client_id=" + Uri.EscapeDataString(App!)
            + "&code_challenge=" + verifier + "&code_challenge_method=plain&state=" + Uri.EscapeDataString(state)
            + "&redirect_uri=" + Uri.EscapeDataString(Redirect.OriginalString)), verifier);
    }

    public override async Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default)
    {
        var text = query.Trim();
        if (text.Length < 3)
        {
            throw new HttpRequestException("MyAnimeList needs at least 3 letters.");
        }
        var asked = Uri.EscapeDataString(text.Length > 64 ? text[..64] : text);
        var body = await GetAsync($"/manga?q={asked}&limit=20&nsfw=true&fields={MediaFields}", ct).ConfigureAwait(false);
        return [.. (body?["data"] as JsonArray ?? []).Select(d => d?["node"]).Where(n => Number(n?["id"]) > 0 && Text(n?["media_type"]) is not ("novel" or "light_novel")).Select(n => Media(n!))];
    }

    public override async Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default)
    {
        if (!int.TryParse(externalId, NumberStyles.None, CultureInfo.InvariantCulture, out var id))
        {
            return null;
        }
        try
        {
            var node = await GetAsync($"/manga/{id}?fields={MediaFields}", ct).ConfigureAwait(false);
            return Number(node?["id"]) > 0 ? Media(node!) : null;
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.NotFound)
        {
            return null;
        }
    }

    public override async Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default)
    {
        var track = new BackupTracking { SyncId = Id, MediaId = result.RemoteId, Title = result.Title, TrackingUrl = Link(result.RemoteId), TotalChapters = result.TotalChapters, Status = Planned };
        if (await RefreshAsync(track, ct).ConfigureAwait(false) is { } listed)
        {
            return listed;
        }
        await PutAsync(result.RemoteId, new() { ["status"] = "plan_to_read" }, ct).ConfigureAwait(false);
        return track;
    }

    public override async Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
    {
        var node = await GetAsync($"/manga/{TrackerIds.RemoteId(track)}?fields=title,num_chapters,my_list_status{{start_date,finish_date}}", ct).ConfigureAwait(false);
        if (Number(node?["id"]) <= 0)
        {
            throw Unreadable();
        }
        if (node!["my_list_status"] is not JsonObject { Count: > 0 } entry)
        {
            return null;
        }
        var copy = track.Clone();
        copy.Status = Flag(entry["is_rereading"]) ? Rereading
            : States.FirstOrDefault(s => s.Api == Text(entry["status"])) is { Status: > 0 } state ? state.Status : throw Unreadable();
        copy.LastChapterRead = Number(entry["num_chapters_read"]);
        copy.Score = Number(entry["score"]);
        copy.StartedReadingDate = Date(Text(entry["start_date"]));
        copy.FinishedReadingDate = Date(Text(entry["finish_date"]));
        copy.TotalChapters = Number(node["num_chapters"]) is > 0 and var total ? (int)total : copy.TotalChapters;
        copy.Title = Text(node["title"]) is { Length: > 0 } title ? title : copy.Title;
        return copy;
    }

    public override Task UpdateAsync(BackupTracking track, BackupTracking? remote, CancellationToken ct = default)
    {
        var form = new Dictionary<string, string>();
        if (remote is null || (int)remote.LastChapterRead != (int)track.LastChapterRead)
        {
            form["num_chapters_read"] = ((int)track.LastChapterRead).ToString(CultureInfo.InvariantCulture);
        }
        if (remote is null || remote.Status != track.Status)
        {
            form["status"] = States.First(s => s.Status == track.Status).Api;
            form["is_rereading"] = track.Status == Rereading ? "true" : "false";
        }
        if (remote is null ? track.Score > 0 : remote.Score != track.Score)
        {
            form["score"] = ((int)Math.Round(track.Score)).ToString(CultureInfo.InvariantCulture);
        }
        if (track.StartedReadingDate > 0 && remote is not { StartedReadingDate: > 0 })
        {
            form["start_date"] = TrackDates.Day(track.StartedReadingDate).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        }
        if (track.FinishedReadingDate > 0 && remote is not { FinishedReadingDate: > 0 })
        {
            form["finish_date"] = TrackDates.Day(track.FinishedReadingDate).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        }
        return PutAsync(TrackerIds.RemoteId(track), form, ct);
    }

    private protected override async Task<TrackerTokens> RedeemAsync(string app, IReadOnlyDictionary<string, string> reply, string? verifier, CancellationToken ct)
    {
        if (!reply.TryGetValue("code", out var code) || code.Length == 0)
        {
            throw new TrackerSignInException("MyAnimeList sent no sign-in back.");
        }
        var (status, body) = await TokenAsync(new()
        {
            ["client_id"] = app,
            ["grant_type"] = "authorization_code",
            ["code"] = code,
            ["code_verifier"] = verifier ?? string.Empty,
            ["redirect_uri"] = Redirect.OriginalString,
        }, ct).ConfigureAwait(false);
        return Tokens(status, body) ?? throw ((int)status >= 500
            ? new HttpRequestException($"MyAnimeList answered with an error ({(int)status}).", null, status)
            : new TrackerSignInException("MyAnimeList refused the sign-in."));
    }

    private protected override async Task<TrackerTokens?> RenewAsync(TrackerSession session, CancellationToken ct)
    {
        var (status, body) = await TokenAsync(new()
        {
            ["client_id"] = session.App,
            ["grant_type"] = "refresh_token",
            ["refresh_token"] = session.Refresh!,
        }, ct).ConfigureAwait(false);
        if (Tokens(status, body) is { } tokens)
        {
            return tokens;
        }
        var refused = status == HttpStatusCode.Unauthorized
            || status == HttpStatusCode.BadRequest && Text(body?["error"]) is "invalid_grant" or "invalid_client" or "unauthorized_client";
        return refused ? null : throw new HttpRequestException($"MyAnimeList couldn't renew the sign-in ({(int)status}).", null, status);
    }

    private protected override async Task<TrackerPerson> WhoAsync(string token, CancellationToken ct)
    {
        var body = await CallAsAsync(token, () => new HttpRequestMessage(HttpMethod.Get, Api + "/users/@me"), ct).ConfigureAwait(false);
        return Number(body?["id"]) is > 0 and var id
            ? new TrackerPerson(id.ToString(CultureInfo.InvariantCulture), Text(body?["name"]) ?? "MyAnimeList user " + id)
            : throw Unreadable();
    }

    private protected override bool TokenRefused(HttpStatusCode status, JsonNode? body) => status == HttpStatusCode.Unauthorized;

    private Task<(HttpStatusCode Status, JsonNode? Body)> TokenAsync(Dictionary<string, string> form, CancellationToken ct) =>
        SendAsync(() => new HttpRequestMessage(HttpMethod.Post, OAuth + "token") { Content = new FormUrlEncodedContent(form) }, null, ct);

    private TrackerTokens? Tokens(HttpStatusCode status, JsonNode? body)
    {
        if (status != HttpStatusCode.OK || Text(body?["access_token"]) is not { Length: > 0 } token)
        {
            return null;
        }
        var lasts = Number(body!["expires_in"]) is > 0 and < 315360000 and var seconds ? seconds : 3600;
        return new TrackerTokens(token, Text(body["refresh_token"]) is { Length: > 0 } refresh ? refresh : null, Time.GetUtcNow() + TimeSpan.FromSeconds(lasts));
    }

    private Task<JsonNode?> GetAsync(string path, CancellationToken ct) => CallAsync(() => new HttpRequestMessage(HttpMethod.Get, Api + path), ct);

    private Task PutAsync(long id, Dictionary<string, string> form, CancellationToken ct) =>
        CallAsync(() => new HttpRequestMessage(HttpMethod.Put, $"{Api}/manga/{id}/my_list_status") { Content = new FormUrlEncodedContent(form) }, ct);

    private static TrackSearchResult Media(JsonNode node) => new(
        Number(node["id"]),
        Text(node["title"]) ?? string.Empty,
        Link(Number(node["id"])),
        Text(node["main_picture"]?["large"]) ?? Text(node["main_picture"]?["medium"]),
        (int)Number(node["num_chapters"]),
        Text(node["synopsis"]));

    private static string Link(long id) => "https://myanimelist.net/manga/" + id.ToString(CultureInfo.InvariantCulture);

    private static long Date(string? text)
    {
        var parts = (text ?? string.Empty).Split('-').Select(p => int.TryParse(p, NumberStyles.None, CultureInfo.InvariantCulture, out var n) ? n : 0).ToList();
        return TrackDates.Of(parts[0], parts.ElementAtOrDefault(1), parts.ElementAtOrDefault(2));
    }
}
