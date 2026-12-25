namespace Tsuzuki.Core.Sources;

public abstract class PaceRule
{
    internal abstract TimeSpan FreeAt(bool background);

    internal abstract void Take(TimeSpan now);

    public static PaceRule InAny(TimeSpan window, int requests, int background) => new Window(window, requests, background);

    public static PaceRule OneEach(TimeSpan spacing, int burst, int keptForReader) => new Spacing(spacing, burst, keptForReader);

    private sealed class Window(TimeSpan window, int requests, int background) : PaceRule
    {
        private readonly Queue<TimeSpan> sent = new();

        internal override TimeSpan FreeAt(bool behind)
        {
            var most = behind ? background : requests;
            return sent.Count < most ? TimeSpan.Zero : sent.ElementAt(sent.Count - most) + window;
        }

        internal override void Take(TimeSpan now)
        {
            sent.Enqueue(now);
            if (sent.Count > requests)
            {
                sent.Dequeue();
            }
        }
    }

    private sealed class Spacing(TimeSpan spacing, int burst, int keptForReader) : PaceRule
    {
        private TimeSpan full = TimeSpan.Zero;

        internal override TimeSpan FreeAt(bool behind) => full - (burst - 1 - (behind ? keptForReader : 0)) * spacing;

        internal override void Take(TimeSpan now) => full = (full > now ? full : now) + spacing;
    }
}
