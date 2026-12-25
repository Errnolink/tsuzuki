using System.Net;
using System.Net.Http.Headers;
using System.Text.Json;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Tracking;

internal sealed record TrackerSession(string App, string Token, string? Refresh, DateTimeOffset Expires, string User, string UserName, string? ScoreFormat = null, bool Ended = false);

internal sealed record TrackerPerson(string Id, string Name, string? ScoreFormat = null);

internal sealed record TrackerTokens(string Token, string? Refresh, DateTimeOffset Expires);

public abstract class BrowserTracker : IBrowserTracker, ITrackerByIdLookup
{
    private static readonly TimeSpan RenewalPause = TimeSpan.FromMinutes(1);
    private static readonly TimeSpan RefusedPause = TimeSpan.FromMinutes(5);

    private readonly TrackerHttp http;
    private readonly ITrackerCredentials credentials;
    private readonly SitePace pace;
    private readonly SemaphoreSlim renewal = new(1, 1);
    private readonly object gate = new();
    private DateTimeOffset renewAgain = DateTimeOffset.MinValue;

    private protected BrowserTracker(HttpClient http, ITrackerCredentials credentials, string? app, TimeProvider? clock, int burst, TimeSpan spacing)
    {
        this.credentials = credentials;
        App = app;
        Time = clock ?? TimeProvider.System;
        pace = new SitePace(Name, PaceRule.OneEach(spacing, burst, keptForReader: 1), Time);
        this.http = new TrackerHttp(http, pace, Time);
    }

    public abstract int Id { get; }
    public abstract string Name { get; }
    public abstract Uri Redirect { get; }
    public abstract IReadOnlyList<TrackStatus> Statuses { get; }
    public abstract int ReadingStatus { get; }
    public abstract int CompletedStatus { get; }
    public abstract int PlanStatus { get; }
    public abstract int MaxScore { get; }
    public virtual IReadOnlyList<TrackScore> Scores => [.. Enumerable.Range(0, MaxScore + 1).Select(n => new TrackScore(n, ScoreText(n)))];

    public virtual string ScoreText(double score) => score > 0 ? score.ToString("0.#") : "-";

    public string? Unavailable => App is null ? "This build of Tsuzuki has no app ID for " + Name + ", so it can't sign in there." : null;

    public bool SignedIn => Session is { Ended: false } session && (session.Refresh is not null || session.Expires > Time.GetUtcNow());

    public bool NeedsNewSignIn => Session is not null && !SignedIn;

    public string? Account => Session?.User;

    private protected string? App { get; }

    private protected TimeProvider Time { get; }

    private protected TrackerSession? Session
    {
        get
        {
            if (credentials.Read(Id) is not { Length: > 0 } stored)
            {
                return null;
            }
            try
            {
                return JsonSerializer.Deserialize<TrackerSession>(stored);
            }
            catch (JsonException)
            {
                return null;
            }
        }
    }

    public abstract BrowserSignIn StartSignIn(string state);

    public async Task FinishSignInAsync(IReadOnlyDictionary<string, string> reply, string? verifier, CancellationToken ct = default)
    {
        var app = App ?? throw new TrackerSignInException(Unavailable!);
        var tokens = await RedeemAsync(app, reply, verifier, ct).ConfigureAwait(false);
        var person = await WhoAsync(tokens.Token, ct).ConfigureAwait(false);
        lock (gate)
        {
            ct.ThrowIfCancellationRequested();
            if (Session is { } earlier && earlier.User != person.Id)
            {
                throw new TrackerSignInException($"Tsuzuki is signed in to {Name} as {earlier.UserName}, and this is {person.Name}. Sign out first to change accounts.");
            }
            Write(new TrackerSession(app, tokens.Token, tokens.Refresh, tokens.Expires, person.Id, person.Name, person.ScoreFormat));
            renewAgain = DateTimeOffset.MinValue;
        }
    }

    public void Logout()
    {
        lock (gate)
        {
            credentials.Write(Id, null);
        }
    }

    public abstract Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default);
    public abstract Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default);
    public abstract Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default);
    public abstract Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default);
    public abstract Task UpdateAsync(BackupTracking track, BackupTracking? remote, CancellationToken ct = default);
    public Task UpdateAsync(BackupTracking track, CancellationToken ct = default) => UpdateAsync(track, null, ct);

    private protected abstract Task<TrackerTokens> RedeemAsync(string app, IReadOnlyDictionary<string, string> reply, string? verifier, CancellationToken ct);
    private protected abstract Task<TrackerPerson> WhoAsync(string token, CancellationToken ct);
    private protected abstract bool TokenRefused(HttpStatusCode status, JsonNode? body);
    private protected virtual Task<TrackerTokens?> RenewAsync(TrackerSession session, CancellationToken ct) => Task.FromResult<TrackerTokens?>(null);
    private protected virtual bool Failed(HttpStatusCode status, JsonNode? body) => (int)status is < 200 or > 299;

    private protected async Task<JsonNode?> CallAsync(Func<HttpRequestMessage> make, CancellationToken ct)
    {
        var refused = false;
        while (true)
        {
            var session = await LiveSessionAsync(ct).ConfigureAwait(false);
            var (status, body) = await SendAsync(make, session.Token, ct).ConfigureAwait(false);
            if (!TokenRefused(status, body))
            {
                return Checked(status, body);
            }
            if (refused)
            {
                throw End(session.Token);
            }
            refused = true;
            if (session.Refresh is not null)
            {
                await RenewOnceAsync(session.Token, ct).ConfigureAwait(false);
            }
            else
            {
                await Task.Delay(TimeSpan.FromSeconds(1), Time, ct).ConfigureAwait(false);
            }
        }
    }

    private protected async Task<JsonNode?> CallAsAsync(string token, Func<HttpRequestMessage> make, CancellationToken ct)
    {
        var (status, body) = await SendAsync(make, token, ct).ConfigureAwait(false);
        return TokenRefused(status, body)
            ? throw new TrackerSignInException(Name + " refused the sign-in.")
            : Checked(status, body);
    }

    private protected async Task<(HttpStatusCode Status, JsonNode? Body)> SendAsync(Func<HttpRequestMessage> make, string? token, CancellationToken ct)
    {
        using var response = await http.SendAsync(() =>
        {
            var request = make();
            if (token is not null)
            {
                request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
            }
            return request;
        }, ct).ConfigureAwait(false);
        return response.StatusCode == HttpStatusCode.Forbidden
            ? throw pace.Pause(RefusedPause)
            : (response.StatusCode, await ReadAsync(response, ct).ConfigureAwait(false));
    }

    private protected HttpRequestException Unreadable() => new(Name + " sent an answer Tsuzuki can't read.");

    private protected void RememberScoreFormat(string? format)
    {
        lock (gate)
        {
            if (format is not null && Session is { } session && session.ScoreFormat != format)
            {
                Write(session with { ScoreFormat = format });
            }
        }
    }

    private protected static string? Text(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    private protected static long Number(JsonNode? node) =>
        node is JsonValue value ? value.TryGetValue<long>(out var whole) ? whole : value.TryGetValue<double>(out var real) ? (long)real : 0 : 0;

    private protected static double Real(JsonNode? node) => node is JsonValue value && value.TryGetValue<double>(out var real) ? real : 0;

    private protected static bool Flag(JsonNode? node) => node is JsonValue value && value.TryGetValue<bool>(out var flag) && flag;

    private JsonNode? Checked(HttpStatusCode status, JsonNode? body) => Failed(status, body)
        ? throw new HttpRequestException($"{Name} answered with an error ({(int)status}).", null, status)
        : body;

    private async Task<TrackerSession> LiveSessionAsync(CancellationToken ct)
    {
        var session = Session ?? throw new TrackerSignInException("Sign in to " + Name + " first.");
        if (session.Ended)
        {
            throw NewSignInNeeded();
        }
        if (session.Expires > Time.GetUtcNow() + TimeSpan.FromSeconds(30))
        {
            return session;
        }
        if (session.Refresh is null)
        {
            throw End(session.Token);
        }
        return await RenewOnceAsync(session.Token, ct).ConfigureAwait(false);
    }

    private async Task<TrackerSession> RenewOnceAsync(string refusedToken, CancellationToken ct)
    {
        await renewal.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var session = Session ?? throw new TrackerSignInException("Sign in to " + Name + " first.");
            if (session.Ended)
            {
                throw NewSignInNeeded();
            }
            if (session.Token != refusedToken)
            {
                return session;
            }
            var now = Time.GetUtcNow();
            if (renewAgain > now)
            {
                throw new SiteBusyException(Name + " couldn't renew the sign-in just now.", renewAgain);
            }
            renewAgain = now + RenewalPause;
            using var order = RequestOrder.Reader();
            if (await RenewAsync(session, ct).ConfigureAwait(false) is not { } tokens)
            {
                throw End(session.Token);
            }
            lock (gate)
            {
                if (Session?.Token != refusedToken)
                {
                    throw new TrackerSignInException("Sign in to " + Name + " first.");
                }
                var renewed = session with { Token = tokens.Token, Refresh = tokens.Refresh ?? session.Refresh, Expires = tokens.Expires };
                Write(renewed);
                renewAgain = DateTimeOffset.MinValue;
                return renewed;
            }
        }
        finally
        {
            renewal.Release();
        }
    }

    private TrackerSignInException End(string token)
    {
        lock (gate)
        {
            if (Session is { } session && session.Token == token)
            {
                Write(session with { Ended = true });
            }
        }
        return NewSignInNeeded();
    }

    private TrackerSignInException NewSignInNeeded() => new(Name + " needs a new sign-in.");

    private void Write(TrackerSession session) => credentials.Write(Id, JsonSerializer.Serialize(session));

    private async Task<JsonNode?> ReadAsync(HttpResponseMessage response, CancellationToken ct)
    {
        var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(text))
        {
            return null;
        }
        try
        {
            return JsonNode.Parse(text);
        }
        catch (JsonException)
        {
            return response.IsSuccessStatusCode ? throw Unreadable() : null;
        }
    }
}
