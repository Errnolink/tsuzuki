using System.Globalization;
using System.Net;

namespace Tsuzuki.Core.Sources;

internal static class AskedPause
{
    private const long LastUnixSecond = 253402300799;

    private static readonly TimeSpan Longest = TimeSpan.FromHours(6);

    public static bool ByServerError(HttpResponseMessage response) =>
        response.StatusCode == HttpStatusCode.ServiceUnavailable && response.Headers.RetryAfter is not null;

    public static TimeSpan? From(HttpResponseMessage response, DateTimeOffset now)
    {
        TimeSpan?[] asked =
        [
            response.Headers.RetryAfter is { } retry ? retry.Delta ?? retry.Date - now : null,
            Until(response, "X-RateLimit-Retry-After", now),
            Until(response, "X-RateLimit-Reset", now),
        ];
        var pause = asked.Max();
        return pause > Longest ? Longest : pause < TimeSpan.Zero ? TimeSpan.Zero : pause;
    }

    private static TimeSpan? Until(HttpResponseMessage response, string header, DateTimeOffset now) =>
        response.Headers.NonValidated.TryGetValues(header, out var values)
        && long.TryParse(values.FirstOrDefault(), NumberStyles.None, CultureInfo.InvariantCulture, out var at) && at <= LastUnixSecond
            ? DateTimeOffset.FromUnixTimeSeconds(at) - now
            : null;
}
