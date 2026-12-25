namespace Tsuzuki.Presentation;

public sealed class ToastEntry(string? key)
{
    public string? Key { get; } = key;

    public bool Paused { get; internal set; }

    internal double RemainingMs { get; set; }
}

public sealed class ToastQueue
{
    public const int Capacity = 3;

    private readonly List<ToastEntry> entries = [];

    public IReadOnlyList<ToastEntry> Entries => entries;

    public event Action<ToastEntry>? Expired;

    public (ToastEntry Entry, ToastEntry? Evicted) Enqueue(string? key, double ttlMs)
    {
        var existing = key is null ? null : entries.FirstOrDefault(e => e.Key == key);
        if (existing is not null)
        {
            existing.RemainingMs = ttlMs;
            existing.Paused = false;
            return (existing, null);
        }
        var entry = new ToastEntry(key) { RemainingMs = ttlMs };
        entries.Add(entry);
        ToastEntry? evicted = null;
        while (entries.Count > Capacity)
        {
            evicted = entries[0];
            entries.RemoveAt(0);
        }
        return (entry, evicted);
    }

    public void Remove(ToastEntry entry) => entries.Remove(entry);

    public void Pause(ToastEntry entry) => entry.Paused = true;

    public void Resume(ToastEntry entry, double ttlMs)
    {
        entry.Paused = false;
        entry.RemainingMs = ttlMs;
    }

    public void Tick(double deltaMs)
    {
        List<ToastEntry>? done = null;
        for (var i = entries.Count - 1; i >= 0; i--)
        {
            var entry = entries[i];
            if (entry.Paused)
            {
                continue;
            }
            entry.RemainingMs -= deltaMs;
            if (entry.RemainingMs <= 0)
            {
                entries.RemoveAt(i);
                (done ??= []).Add(entry);
            }
        }
        if (done is not null)
        {
            done.Reverse();
            foreach (var entry in done)
            {
                Expired?.Invoke(entry);
            }
        }
    }
}
