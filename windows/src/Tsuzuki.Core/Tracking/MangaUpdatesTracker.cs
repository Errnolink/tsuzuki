using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Tracking;

public sealed class MangaUpdatesTracker(HttpClient client, ITrackerCredentials credentials, TimeProvider? clock = null) : IPasswordTracker, ITrackerByIdLookup
{
    // Search: about 2 requests a second per client. The site publishes no number for the rest, so everything keeps to this one.
    // "Acceptable Use Policy" in https://api.mangaupdates.com/openapi.yaml, read 25 December 2026.
    private readonly TrackerHttp http = new(client, new SitePace("MangaUpdates", PaceRule.InAny(TimeSpan.FromSeconds(1), requests: 2, background: 1), clock), clock ?? TimeProvider.System);
    private const string BaseUrl = "https://api.mangaupdates.com/v1";
    public const int Reading = 0;
    public const int Wish = 1;
    public const int Complete = 2;
    public const int Unfinished = 3;
    public const int OnHold = 4;

    public int Id => TrackerIds.MangaUpdates;
    public string Name => "MangaUpdates";
    public bool SignedIn => credentials.Read(Id) is { Length: > 0 };
    public int ReadingStatus => Reading;
    public int CompletedStatus => Complete;
    public int PlanStatus => Wish;
    public int MaxScore => 10;

    public IReadOnlyList<TrackStatus> Statuses { get; } =
    [
        new(Reading, "Reading"),
        new(Complete, "Complete"),
        new(OnHold, "On hold"),
        new(Unfinished, "Unfinished"),
        new(Wish, "Wish list"),
    ];

    public async Task LoginAsync(string username, string password, CancellationToken ct = default)
    {
        using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Put, BaseUrl + "/account/login")
        {
            Content = JsonContent.Create(new JsonObject { ["username"] = username, ["password"] = password }),
        }, ct).ConfigureAwait(false);
        var body = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var token = body?["context"]?["session_token"]?.GetValue<string>();
        if (!response.IsSuccessStatusCode || string.IsNullOrEmpty(token))
        {
            throw new TrackerSignInException(body?["reason"]?.GetValue<string>() ?? "MangaUpdates didn't accept that username and password.");
        }
        credentials.Write(Id, token);
    }

    public void Logout() => credentials.Write(Id, null);

    public async Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default)
    {
        var body = new JsonObject { ["search"] = query, ["filter_types"] = new JsonArray("drama cd", "novel") };
        using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Post, BaseUrl + "/series/search") { Content = JsonContent.Create(body) }, ct).ConfigureAwait(false);
        Check(response);
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var results = new List<TrackSearchResult>();
        foreach (var node in json?["results"]?.AsArray() ?? [])
        {
            if (node?["record"] is not JsonObject record || record["series_id"] is null)
            {
                continue;
            }
            results.Add(new TrackSearchResult(
                record["series_id"]!.GetValue<long>(),
                record["title"]?.GetValue<string>() ?? string.Empty,
                record["url"]?.GetValue<string>(),
                record["image"]?["url"]?["original"]?.GetValue<string>(),
                0,
                record["description"]?.GetValue<string>()));
        }
        return results;
    }

    public async Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default)
    {
        var id = externalId.Trim();
        if (id.Length == 0)
        {
            return null;
        }
        if (!id.All(char.IsAsciiDigit))
        {
            id = TrackerLinks.FromBase36(id).ToString(System.Globalization.CultureInfo.InvariantCulture);
        }
        using var response = await http.SendAsync(() => Authorized(HttpMethod.Get, "/series/" + Uri.EscapeDataString(id), null), ct).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NotFound)
        {
            return null;
        }
        Check(response);
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var seriesId = json?["series_id"]?.GetValue<long>();
        if (seriesId is null or 0)
        {
            return null;
        }
        return new TrackSearchResult(
            seriesId.Value,
            json["title"]?.GetValue<string>() ?? string.Empty,
            json["url"]?.GetValue<string>(),
            json["image"]?["url"]?["original"]?.GetValue<string>(),
            0,
            json["description"]?.GetValue<string>());
    }

    public async Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default)
    {
        var track = new BackupTracking { SyncId = Id, MediaId = result.RemoteId, Title = result.Title, TrackingUrl = result.Url ?? string.Empty, Status = Wish };
        if (await RefreshAsync(track, ct).ConfigureAwait(false) is { } listed)
        {
            return listed;
        }
        var body = new JsonArray(new JsonObject { ["series"] = new JsonObject { ["id"] = result.RemoteId }, ["list_id"] = Wish });
        using var response = await http.SendAsync(() => Authorized(HttpMethod.Post, "/lists/series", body), ct).ConfigureAwait(false);
        Check(response);
        return track;
    }

    public async Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
    {
        using var response = await http.SendAsync(() => Authorized(HttpMethod.Get, $"/lists/series/{TrackerIds.RemoteId(track)}", null), ct).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NotFound)
        {
            return null;
        }
        Check(response);
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var copy = track.Clone();
        copy.Status = json?["list_id"]?.GetValue<int>() ?? copy.Status;
        copy.LastChapterRead = json?["status"]?["chapter"]?.GetValue<int>() ?? 0;
        copy.Score = 0;
        if (json?["series"]?["title"]?.GetValue<string>() is { Length: > 0 } title)
        {
            copy.Title = title;
        }
        return copy;
    }

    public async Task UpdateAsync(BackupTracking track, CancellationToken ct = default)
    {
        var body = new JsonArray(new JsonObject
        {
            ["series"] = new JsonObject { ["id"] = TrackerIds.RemoteId(track) },
            ["list_id"] = track.Status,
            ["status"] = new JsonObject { ["chapter"] = (int)track.LastChapterRead },
        });
        using var response = await http.SendAsync(() => Authorized(HttpMethod.Post, "/lists/series/update", body), ct).ConfigureAwait(false);
        Check(response);
        if (track.Score > 0)
        {
            using var rated = await http.SendAsync(() => Authorized(HttpMethod.Put, $"/series/{TrackerIds.RemoteId(track)}/rating", new JsonObject { ["rating"] = track.Score }), ct).ConfigureAwait(false);
            Check(rated);
        }
    }

    private static void Check(HttpResponseMessage response)
    {
        if (response.StatusCode == HttpStatusCode.Unauthorized) throw new TrackerSignInException("Sign in to MangaUpdates first.");
        response.EnsureSuccessStatusCode();
    }

    private HttpRequestMessage Authorized(HttpMethod method, string path, JsonNode? body)
    {
        var token = credentials.Read(Id) ?? throw new TrackerSignInException("Sign in to MangaUpdates first.");
        var request = new HttpRequestMessage(method, BaseUrl + path);
        request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", token);
        if (body is not null)
        {
            request.Content = JsonContent.Create(body);
        }
        return request;
    }
}
