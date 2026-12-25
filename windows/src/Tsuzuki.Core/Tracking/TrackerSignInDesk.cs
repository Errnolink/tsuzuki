using System.Buffers.Text;
using System.Security.Cryptography;
using System.Text;

namespace Tsuzuki.Core.Tracking;

public enum LinkReply
{
    NotForTrackers,
    Accepted,
    WrongSignIn,
    NothingWaiting,
}

public sealed class TrackerSignInDesk(TimeProvider? clock = null)
{
    public static readonly TimeSpan Limit = TimeSpan.FromMinutes(10);

    private readonly TimeProvider time = clock ?? TimeProvider.System;
    private readonly object gate = new();
    private readonly Dictionary<string, Waiting> waiting = new(StringComparer.OrdinalIgnoreCase);

    public event EventHandler? WrongReply;

    public static string RandomToken(int bytes) => Base64Url.EncodeToString(RandomNumberGenerator.GetBytes(bytes));

    public async Task SignInAsync(IBrowserTracker tracker, Func<Uri, Task<bool>> openBrowser, CancellationToken ct = default)
    {
        if (tracker.Unavailable is { } reason)
        {
            throw new TrackerSignInException(reason);
        }
        var state = RandomToken(32);
        var start = tracker.StartSignIn(state);
        var mine = new Waiting(state, time.GetUtcNow() + Limit);
        var place = tracker.Redirect.Host;
        lock (gate)
        {
            if (waiting.Remove(place, out var earlier))
            {
                earlier.Reply.TrySetException(new TrackerSignInException("A newer sign-in to " + tracker.Name + " took its place."));
            }
            waiting[place] = mine;
        }
        IReadOnlyDictionary<string, string> reply;
        try
        {
            if (!await openBrowser(start.Page).ConfigureAwait(false))
            {
                throw new TrackerSignInException("Windows couldn't open your browser.");
            }
            reply = await mine.Reply.Task.WaitAsync(Limit, time, ct).ConfigureAwait(false);
        }
        catch (TimeoutException)
        {
            throw new TrackerSignInException("The sign-in to " + tracker.Name + " took too long. Start it again.");
        }
        finally
        {
            lock (gate)
            {
                if (waiting.TryGetValue(place, out var current) && ReferenceEquals(current, mine))
                {
                    waiting.Remove(place);
                }
            }
        }
        if (reply.TryGetValue("error", out var error))
        {
            throw new TrackerSignInException(error == "access_denied"
                ? "You didn't allow Tsuzuki on " + tracker.Name + ". Nothing has changed."
                : tracker.Name + " refused the sign-in.");
        }
        await tracker.FinishSignInAsync(reply, start.Verifier, ct).ConfigureAwait(false);
    }

    public LinkReply Receive(string link)
    {
        if (!Uri.TryCreate(link, UriKind.Absolute, out var url)
            || !url.Scheme.Equals(LinkScheme.Name, StringComparison.OrdinalIgnoreCase)
            || !url.Host.EndsWith("-auth", StringComparison.OrdinalIgnoreCase))
        {
            return LinkReply.NotForTrackers;
        }
        var reply = Fields(url);
        Waiting? found;
        lock (gate)
        {
            if (!waiting.TryGetValue(url.Host, out found) || found.Until <= time.GetUtcNow())
            {
                return LinkReply.NothingWaiting;
            }
            if (!reply.TryGetValue("state", out var state) || !Same(state, found.State))
            {
                found = null;
            }
            else
            {
                waiting.Remove(url.Host);
            }
        }
        if (found is null)
        {
            WrongReply?.Invoke(this, EventArgs.Empty);
            return LinkReply.WrongSignIn;
        }
        found.Reply.TrySetResult(reply);
        return LinkReply.Accepted;
    }

    private static bool Same(string left, string right) =>
        CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(left), Encoding.UTF8.GetBytes(right));

    private static Dictionary<string, string> Fields(Uri url)
    {
        var fields = new Dictionary<string, string>();
        foreach (var part in (url.Query.TrimStart('?') + "&" + url.Fragment.TrimStart('#')).Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var cut = part.IndexOf('=');
            if (cut > 0)
            {
                fields.TryAdd(Decode(part[..cut]), Decode(part[(cut + 1)..]));
            }
        }
        return fields;
    }

    private static string Decode(string text) => Uri.UnescapeDataString(text.Replace('+', ' '));

    private sealed record Waiting(string State, DateTimeOffset Until)
    {
        public TaskCompletionSource<IReadOnlyDictionary<string, string>> Reply { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }
}
