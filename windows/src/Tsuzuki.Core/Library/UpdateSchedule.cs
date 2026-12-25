namespace Tsuzuki.Core.Library;

public static class UpdateSchedule
{
    public static bool Due(DateTimeOffset now, DateTimeOffset last, int everyHours, bool canDownload) =>
        everyHours > 0 && canDownload && (last > now || now - last >= TimeSpan.FromHours(everyHours));
}
