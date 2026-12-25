namespace Tsuzuki.Core.Tracking;

internal static class TrackDates
{
    public static DateTime Day(long epochMs) => DateTimeOffset.FromUnixTimeMilliseconds(epochMs).LocalDateTime.Date;

    public static long Of(int year, int month, int day)
    {
        if (year is < 1 or > 9998)
        {
            return 0;
        }
        var month1 = Math.Clamp(month, 1, 12);
        var date = new DateTime(year, month1, Math.Clamp(day, 1, DateTime.DaysInMonth(year, month1)), 0, 0, 0, DateTimeKind.Local);
        return new DateTimeOffset(date).ToUnixTimeMilliseconds();
    }

    public static bool SameDay(long left, long right) => left > 0 && right > 0 && Day(left) == Day(right);
}
