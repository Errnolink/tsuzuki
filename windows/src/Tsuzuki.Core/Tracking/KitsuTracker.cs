using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Tracking;

public sealed class KitsuTracker(HttpClient client, ITrackerCredentials credentials, TimeProvider? clock = null) : IPasswordTracker, ITrackerByIdLookup
{
    // Kitsu publishes no limit for reading or for the library. Our own careful choice. Its server allows 15 password sign-ins a minute:
    // https://github.com/hummingbird-me/kitsu-server/blob/the-future/config/initializers/rack-attack.rb, read 25 December 2026.
    private readonly TrackerHttp http = new(client, new SitePace("Kitsu", PaceRule.OneEach(TimeSpan.FromSeconds(1), burst: 3, keptForReader: 1), clock), clock ?? TimeProvider.System);
    private const string ClientId = "dd031b32d2f56c990b1425efe6c42ad847e7fe3ab46bf1299f05ecd856bdb7dd";
    private const string ClientSecret = "54d7307928f63414defd96399fc31ba847961ceaecef3a5fd93144e960c0e151";
    private readonly TimeProvider time = clock ?? TimeProvider.System;
    private readonly SemaphoreSlim renewal = new(1, 1);
    private readonly Lock sessionGate = new();
    private const string BaseUrl = "https://kitsu.app/api/edge/";
    private const string LoginUrl = "https://kitsu.app/api/oauth/token";
    private const string JsonApi = "application/vnd.api+json";
    public const int Reading = 1;
    public const int Completed = 2;
    public const int OnHold = 3;
    public const int Dropped = 4;
    public const int Planned = 5;

    public int Id => TrackerIds.Kitsu;
    public string Name => "Kitsu";
    public bool SignedIn => Session() is not null;
    public int ReadingStatus => Reading;
    public int CompletedStatus => Completed;
    public int PlanStatus => Planned;
    public int MaxScore => 10;

    public IReadOnlyList<TrackStatus> Statuses { get; } =
    [
        new(Reading, "Reading"),
        new(Completed, "Completed"),
        new(OnHold, "On hold"),
        new(Dropped, "Dropped"),
        new(Planned, "Plan to read"),
    ];

    public async Task LoginAsync(string username, string password, CancellationToken ct = default)
    {
        var form = new Dictionary<string, string>
        {
            ["username"] = username,
            ["password"] = password,
            ["grant_type"] = "password",
            ["client_id"] = ClientId,
            ["client_secret"] = ClientSecret,
        };
        using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Post, LoginUrl) { Content = new FormUrlEncodedContent(form) }, ct).ConfigureAwait(false);
        var body = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var token = body?["access_token"]?.GetValue<string>();
        if (!response.IsSuccessStatusCode || string.IsNullOrEmpty(token))
        {
            throw new TrackerSignInException(body?["error_description"]?.GetValue<string>() ?? "Kitsu didn't accept that email and password.");
        }
        using var user = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Get, BaseUrl + "users?filter[self]=true")
        {
            Headers = { Authorization = new AuthenticationHeaderValue("Bearer", token) },
        }, ct).ConfigureAwait(false);
        if (user.StatusCode == HttpStatusCode.Unauthorized) throw SignInNeeded();
        user.EnsureSuccessStatusCode();
        var userId = (await user.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false))?["data"]?[0]?["id"]?.GetValue<string>()
            ?? throw new TrackerSignInException("Kitsu didn't return your account.");
        lock (sessionGate)
        {
            WriteSession(body!, token, userId, null);
        }
    }

    public void Logout()
    {
        lock (sessionGate) credentials.Write(Id, null);
    }

    public async Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default)
    {
        using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Get, BaseUrl + "manga?page[limit]=20&filter[text]=" + Uri.EscapeDataString(query)), ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        var results = new List<TrackSearchResult>();
        foreach (var node in json?["data"]?.AsArray() ?? [])
        {
            if (node is JsonObject item && Result(item) is { } result)
            {
                results.Add(result);
            }
        }
        return results;
    }

    public async Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default)
    {
        var path = externalId.All(char.IsAsciiDigit) ? "manga?filter[id]=" : "manga?filter[slug]=";
        using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Get, BaseUrl + path + Uri.EscapeDataString(externalId)), ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        return json?["data"]?.AsArray() is { Count: > 0 } items && items[0] is JsonObject item ? Result(item) : null;
    }

    private static TrackSearchResult? Result(JsonObject item)
    {
        if (!long.TryParse(item["id"]?.GetValue<string>(), out var id))
        {
            return null;
        }
        var attributes = item["attributes"];
        return new TrackSearchResult(
            id,
            attributes?["canonicalTitle"]?.GetValue<string>() ?? string.Empty,
            "https://kitsu.app/manga/" + id,
            attributes?["posterImage"]?["small"]?.GetValue<string>(),
            attributes?["chapterCount"] is JsonValue count && count.TryGetValue<int>(out var chapters) ? chapters : 0,
            attributes?["synopsis"]?.GetValue<string>());
    }

    public async Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default)
    {
        var track = new BackupTracking { SyncId = Id, MediaId = result.RemoteId, Title = result.Title, TrackingUrl = result.Url ?? string.Empty, TotalChapters = result.TotalChapters, Status = Planned };
        if (await RefreshAsync(track, ct).ConfigureAwait(false) is { } linked) return linked;
        var userId = Session()?.User ?? throw SignInNeeded();
        var body = new JsonObject
        {
            ["data"] = new JsonObject
            {
                ["type"] = "libraryEntries",
                ["attributes"] = new JsonObject { ["status"] = ApiStatus(Planned), ["progress"] = 0 },
                ["relationships"] = new JsonObject
                {
                    ["user"] = new JsonObject { ["data"] = new JsonObject { ["id"] = userId, ["type"] = "users" } },
                    ["media"] = new JsonObject { ["data"] = new JsonObject { ["id"] = result.RemoteId.ToString(), ["type"] = "manga" } },
                },
            },
        };
        using var created = await SendAsync(HttpMethod.Post, "library-entries", body, ct).ConfigureAwait(false);
        created.EnsureSuccessStatusCode();
        var made = await created.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        track.LibraryId = long.TryParse(made?["data"]?["id"]?.GetValue<string>(), out var libraryId) && libraryId > 0
            ? libraryId : throw new JsonException("Kitsu didn't return a library entry.");
        return track;
    }

    public async Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
    {
        var filter = track.LibraryId > 0 ? $"filter[id]={track.LibraryId}"
            : $"filter[manga_id]={TrackerIds.RemoteId(track)}&filter[user_id]={Session()?.User ?? throw SignInNeeded()}";
        using var response = await SendAsync(HttpMethod.Get, "library-entries?" + filter, null, ct).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        response.EnsureSuccessStatusCode();
        var json = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
        if (json?["data"]?.AsArray() is not { Count: > 0 } entries || entries[0] is not JsonObject entry)
        {
            return null;
        }
        var copy = track.Clone();
        Apply(copy, entry);
        return copy;
    }

    public Task UpdateAsync(BackupTracking track, CancellationToken ct = default) =>
        UpdateAsync(track, null, ct);

    public async Task UpdateAsync(BackupTracking track, BackupTracking? remote, CancellationToken ct = default)
    {
        if (remote is null || remote.LibraryId == 0)
        {
            remote = await BindAsync(new TrackSearchResult(TrackerIds.RemoteId(track), track.Title, track.TrackingUrl, null, track.TotalChapters, null), ct).ConfigureAwait(false);
        }
        track.LibraryId = remote.LibraryId;
        if (track.LibraryId <= 0) throw new JsonException("Kitsu didn't return a library entry.");
        var attributes = new JsonObject
        {
            ["status"] = ApiStatus(track.Status),
            ["progress"] = (int)track.LastChapterRead,
            ["ratingTwenty"] = track.Score > 0 ? Math.Clamp((int)Math.Round(track.Score * 2), 2, 20) : (int?)null,
        };
        if (track.StartedReadingDate > 0 && remote.StartedReadingDate == 0)
            attributes["startedAt"] = Date(track.StartedReadingDate);
        if (track.FinishedReadingDate > 0 && remote.FinishedReadingDate == 0)
            attributes["finishedAt"] = Date(track.FinishedReadingDate);
        var body = new JsonObject { ["data"] = new JsonObject { ["type"] = "libraryEntries", ["id"] = track.LibraryId.ToString(), ["attributes"] = attributes } };
        using var response = await SendAsync(HttpMethod.Patch, $"library-entries/{track.LibraryId}", body, ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
    }

    private static void Apply(BackupTracking track, JsonObject entry)
    {
        track.LibraryId = long.TryParse(entry["id"]?.GetValue<string>(), out var id) ? id : track.LibraryId;
        var attributes = entry["attributes"];
        track.Status = attributes?["status"]?.GetValue<string>() switch
        {
            "current" => Reading,
            "completed" => Completed,
            "on_hold" => OnHold,
            "dropped" => Dropped,
            _ => Planned,
        };
        track.LastChapterRead = attributes?["progress"]?.GetValue<int>() ?? 0;
        track.Score = int.TryParse(attributes?["ratingTwenty"]?.ToString(), out var twenty) ? twenty / 2f : 0;
        track.StartedReadingDate = ParseDate(attributes?["startedAt"]?.GetValue<string>());
        track.FinishedReadingDate = ParseDate(attributes?["finishedAt"]?.GetValue<string>());
    }

    private static string ApiStatus(int status) => status switch
    {
        Reading => "current",
        Completed => "completed",
        OnHold => "on_hold",
        Dropped => "dropped",
        _ => "planned",
    };

    private static long ParseDate(string? text) =>
        text is { Length: >= 10 } && DateOnly.TryParseExact(text.AsSpan(0, 10), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date)
            ? TrackDates.Of(date.Year, date.Month, date.Day) : 0;

    private static string Date(long epochMs) => TrackDates.Day(epochMs).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    private TrackerSession? Session()
    {
        var stored = credentials.Read(Id);
        if (string.IsNullOrEmpty(stored)) return null;
        if (stored.StartsWith('{')) return JsonSerializer.Deserialize<TrackerSession>(stored);
        var parts = stored.Split('\n');
        return parts is { Length: 2 } ? new TrackerSession(ClientId, parts[0], null, DateTimeOffset.MaxValue, parts[1], "") : null;
    }

    private TrackerSession WriteSession(JsonObject body, string token, string userId, string? refresh)
    {
        var expires = body["expires_in"]?.GetValue<long>() is { } seconds ? time.GetUtcNow().AddSeconds(seconds) : DateTimeOffset.MaxValue;
        var session = new TrackerSession(ClientId, token, body["refresh_token"]?.GetValue<string>() ?? refresh, expires, userId, "");
        credentials.Write(Id, JsonSerializer.Serialize(session));
        return session;
    }

    private static TrackerSignInException SignInNeeded() => new("Sign in to Kitsu first.");

    private async Task<TrackerSession> RenewAsync(TrackerSession expired, CancellationToken ct)
    {
        if (string.IsNullOrEmpty(expired.Refresh)) throw SignInNeeded();
        await renewal.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var current = Session() ?? throw SignInNeeded();
            if (current.User != expired.User) throw SignInNeeded();
            if (current.Token != expired.Token) return current;
            var form = new Dictionary<string, string>
            {
                ["grant_type"] = "refresh_token",
                ["refresh_token"] = expired.Refresh,
                ["client_id"] = ClientId,
                ["client_secret"] = ClientSecret,
            };
            using var response = await http.SendAsync(() => new HttpRequestMessage(HttpMethod.Post, LoginUrl) { Content = new FormUrlEncodedContent(form) }, ct).ConfigureAwait(false);
            if (response.StatusCode is HttpStatusCode.BadRequest or HttpStatusCode.Unauthorized) throw SignInNeeded();
            response.EnsureSuccessStatusCode();
            var body = await response.Content.ReadFromJsonAsync<JsonObject>(ct).ConfigureAwait(false);
            if (body?["access_token"]?.GetValue<string>() is not { Length: > 0 } token) throw SignInNeeded();
            lock (sessionGate)
            {
                if (Session()?.Token != expired.Token) throw SignInNeeded();
                return WriteSession(body, token, expired.User, expired.Refresh);
            }
        }
        finally
        {
            renewal.Release();
        }
    }

    private async Task<HttpResponseMessage> SendAsync(HttpMethod method, string path, JsonNode? body, CancellationToken ct)
    {
        var session = Session() ?? throw SignInNeeded();
        var renew = session.Expires <= time.GetUtcNow();
        if (renew) session = await RenewAsync(session, ct).ConfigureAwait(false);
        var response = await http.SendAsync(() => Authorized(session.Token, method, path, body), ct).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.Unauthorized) return response;
        response.Dispose();
        if (renew) throw SignInNeeded();
        session = await RenewAsync(session, ct).ConfigureAwait(false);
        response = await http.SendAsync(() => Authorized(session.Token, method, path, body), ct).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.Unauthorized) return response;
        response.Dispose();
        throw SignInNeeded();
    }

    private static HttpRequestMessage Authorized(string token, HttpMethod method, string path, JsonNode? body)
    {
        var request = new HttpRequestMessage(method, BaseUrl + path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (body is not null)
        {
            request.Content = new StringContent(body.ToJsonString(), Encoding.UTF8, JsonApi);
            request.Content.Headers.ContentType = new MediaTypeHeaderValue(JsonApi);
        }
        return request;
    }
}
