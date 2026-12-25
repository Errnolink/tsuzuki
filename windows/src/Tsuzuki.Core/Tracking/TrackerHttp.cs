using System.Net;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Tracking;

internal sealed class TrackerHttp(HttpClient http, SitePace pace, TimeProvider time)
{
    private static readonly TimeSpan ShortestPause = TimeSpan.FromSeconds(1);

    public async Task<HttpResponseMessage> SendAsync(Func<HttpRequestMessage> make, CancellationToken ct)
    {
        var turn = pace.NextTurn();
        var again = false;
        while (true)
        {
            await turn.WaitAsync(ct).ConfigureAwait(false);
            using var request = make();
            var response = await http.SendAsync(request, ct).ConfigureAwait(false);
            var refused = response.StatusCode == HttpStatusCode.TooManyRequests;
            if (!refused && !AskedPause.ByServerError(response))
            {
                return response;
            }
            var asked = AskedPause.From(response, time.GetUtcNow()) ?? TimeSpan.FromMinutes(1);
            var busy = pace.Pause(asked < ShortestPause ? ShortestPause : asked);
            if (!refused)
            {
                return response;
            }
            response.Dispose();
            if (again)
            {
                throw busy;
            }
            again = true;
        }
    }
}
