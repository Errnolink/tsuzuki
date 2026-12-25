using System.Net;
using System.Text.Json;

namespace Tsuzuki.Core.Sources.MangaDex;



public sealed class MangaDexClient
{
    public const string ApiBaseUrl = "https://api.mangadex.org";
    public const string CdnBaseUrl = "https://uploads.mangadex.org";
    public const string UserAgent = "Tsuzuki/0.2 (Windows; +https://github.com/Errnolink/tsuzuki)";

    private readonly SourceHttp http;
    // About 5 requests a second per address for the whole API, and 40 a minute for /at-home/server. The background shares are our own choice.
    // https://api.mangadex.org/docs/2-limitations/, read 25 December 2026.
    private readonly PaceRule atHome = PaceRule.InAny(TimeSpan.FromMinutes(1), requests: 40, background: 30);

    public MangaDexClient(HttpClient http, Func<int, TimeSpan>? retryDelay = null, TimeProvider? clock = null)
    {
        this.http = new SourceHttp(http, MangaDexIds.SourceName, retryDelay, clock);
        Pace = new SitePace(MangaDexIds.SourceName, PaceRule.InAny(TimeSpan.FromSeconds(1), requests: 5, background: 2), clock);
    }

    public SitePace Pace { get; }

    public async Task<T?> GetAsync<T>(string path, CancellationToken ct = default, TimeSpan? patience = null) where T : class
    {
        var turn = Pace.NextTurn(path.StartsWith("/at-home/", StringComparison.Ordinal) ? atHome : null);
        using var response = await http.SendAsync(() =>
        {
            var request = new HttpRequestMessage(HttpMethod.Get, ApiBaseUrl + path);
            request.Headers.UserAgent.ParseAdd(UserAgent);
            return request;
        }, turn, patience, ct).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NoContent)
        {
            return null;
        }
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(ct);
        limit.CancelAfter(patience ?? Timeout.InfiniteTimeSpan);
        try
        {
            await using var body = await response.Content.ReadAsStreamAsync(limit.Token).ConfigureAwait(false);
            return (T?)await JsonSerializer.DeserializeAsync(body, typeof(T), MangaDexJsonContext.Default, limit.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException ex) when (limit.IsCancellationRequested && !ct.IsCancellationRequested)
        {
            throw new HttpRequestException($"MangaDex timed out for {path}", ex);
        }
        catch (JsonException ex)
        {
            throw new HttpRequestException($"MangaDex returned an unreadable response for {path}", ex);
        }
    }

}
