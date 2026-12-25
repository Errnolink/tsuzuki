using Tsuzuki.Core.Reader;

namespace Tsuzuki.Presentation;

public sealed class TitleNumberMoves(AppSettings settings, ReaderProfiles profiles)
{
    public void Move(long from, long to)
    {
        if (settings.Unreadable || profiles.Unreadable) throw new IOException("The saved reading choices can't be read right now.");
        if (profiles.Get(from) is { } profile) profiles.Set(to, profile);
        else profiles.Remove(to);
        profiles.Save();
        if (settings.PreferredGroups.TryGetValue(from, out var group)) settings.PreferredGroups[to] = group;
        else settings.PreferredGroups.Remove(to);
        SaveSettings();
    }

    public void Forget(long from)
    {
        profiles.Remove(from);
        profiles.Save();
        settings.PreferredGroups.Remove(from);
        SaveSettings();
    }

    private void SaveSettings()
    {
        if (!settings.TrySave()) throw new IOException("The settings couldn't be saved.");
    }
}
