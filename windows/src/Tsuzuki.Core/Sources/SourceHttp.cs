using System.Net;

namespace Tsuzuki.Core.Sources;

public sealed class SourceBlockedException(string sourceName, Uri url, HttpStatusCode status)
    : HttpRequestException($"{sourceName} is blocking requests from this PC right now ({(int)status} challenge for {url})", null, status)
{
    public string SourceName { get; } = sourceName;
}

public sealed class SourceHttp
{
    public const int MaxRetries = 3;

    private static readonly TimeSpan ReleaseMargin = TimeSpan.FromMilliseconds(250);

    private readonly HttpClient http;
    private readonly string sourceName;
    private readonly Func<int, TimeSpan> retryDelay;
    private readonly TimeProvider time;

    public SourceHttp(HttpClient http, string sourceName, Func<int, TimeSpan>? retryDelay = null, TimeProvider? clock = null)
    {
        this.http = http;
        this.sourceName = sourceName;
        this.retryDelay = retryDelay ?? (attempt => TimeSpan.FromSeconds(1 << attempt));
        time = clock ?? TimeProvider.System;
    }

    public async Task<HttpResponseMessage> SendAsync(Func<HttpRequestMessage> create, SitePace.Turn turn, TimeSpan? patience = null, CancellationToken ct = default)
    {
        for (var attempt = 0; ; attempt++)
        {
            await turn.WaitAsync(ct).ConfigureAwait(false);
            using var request = create();
            var url = request.RequestUri!;
            var response = await AnswerAsync(request, patience, ct).ConfigureAwait(false);
            if (response.IsSuccessStatusCode)
            {
                return response;
            }
            TimeSpan wait;
            using (response)
            {
                var status = response.StatusCode;
                if (await IsChallengeAsync(response, ct).ConfigureAwait(false))
                {
                    throw new SourceBlockedException(sourceName, url, status);
                }
                wait = retryDelay(attempt);
                if (status == HttpStatusCode.TooManyRequests || AskedPause.ByServerError(response))
                {
                    turn.Pause(AskedPause.From(response, time.GetUtcNow()) is { } asked && asked > TimeSpan.Zero ? asked + ReleaseMargin : wait);
                    wait = TimeSpan.Zero;
                }
                var retryable = status == HttpStatusCode.TooManyRequests || (int)status >= 500;
                if (!retryable || attempt >= MaxRetries)
                {
                    throw new HttpRequestException($"{sourceName} returned {(int)status} for {url}", null, status);
                }
            }
            await Task.Delay(wait, time, ct).ConfigureAwait(false);
        }
    }

    public async Task<string> GetStringAsync(Func<HttpRequestMessage> create, SitePace.Turn turn, CancellationToken ct = default)
    {
        using var response = await SendAsync(create, turn, ct: ct).ConfigureAwait(false);
        return await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
    }

    private async Task<HttpResponseMessage> AnswerAsync(HttpRequestMessage request, TimeSpan? patience, CancellationToken ct)
    {
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(ct);
        limit.CancelAfter(patience ?? Timeout.InfiniteTimeSpan);
        try
        {
            return await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, limit.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException ex) when (limit.IsCancellationRequested && !ct.IsCancellationRequested)
        {
            throw new HttpRequestException($"{sourceName} timed out for {request.RequestUri}", ex);
        }
    }

    private static async Task<bool> IsChallengeAsync(HttpResponseMessage response, CancellationToken ct)
    {
        if (response.Headers.NonValidated.TryGetValues("cf-mitigated", out var mitigated)
            && mitigated.Any(v => v.Equals("challenge", StringComparison.OrdinalIgnoreCase)))
        {
            return true;
        }
        if (response.StatusCode is not (HttpStatusCode.Forbidden or HttpStatusCode.ServiceUnavailable))
        {
            return false;
        }
        var body = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        return body.Contains("<title>Just a moment", StringComparison.OrdinalIgnoreCase)
            || body.Contains("challenge-platform/h/", StringComparison.Ordinal);
    }
}
