using Tsuzuki.Core.Library;
using Tsuzuki.Core.Storage;

namespace Tsuzuki.Presentation;

public sealed record MergeUpdateNotice(string Title, string? Body, bool Failed);

public sealed class MergeUpdateViewModel(MergeUpdate update, ILibraryStore library, AppSettings settings, Func<long, long, Task> move, Func<long, Task>? forget = null)
{
    public const string Header = "Update merged titles";
    public const string Question = "Update merged titles?";
    public const string Explanation = "Each one becomes a single library entry with all its sources, reading progress and downloads. A backup is saved first.";
    public const string OtherDevices = "Update Tsuzuki on your other devices before this.";
    public const string Yes = "Update";
    public const string No = "Not now";

    public bool Running => update.Progress is not null;

    public async Task<bool> ShouldAskAsync()
    {
        if (settings.Unreadable || settings.MergeUpdateAnswered || Running)
        {
            return false;
        }
        if (await update.LeftAsync() > 0)
        {
            return true;
        }
        if (await library.HasFavouritesAsync())
        {
            Remember(true);
        }
        return false;
    }

    public async Task<string?> RowAsync()
    {
        if (update.Progress is { } at)
        {
            return $"{at.Done:N0} of {at.Total:N0}";
        }
        return await update.LeftAsync() switch
        {
            0 => null,
            1 => "1 title",
            var left => $"{left:N0} titles",
        };
    }

    public void Decline()
    {
        if (!Running)
        {
            Remember(true);
        }
    }

    public async Task<(MergeUpdateNotice? Notice, Exception? Error)> RunAsync()
    {
        if (Running)
        {
            return (null, null);
        }
        var before = settings.MergeUpdateAnswered;
        Remember(false);
        var result = await update.RunAsync(move, forget);
        if (result.Outcome is MergeUpdateOutcome.Done)
        {
            Remember(true);
        }
        else if (result.Outcome is MergeUpdateOutcome.DownloadsQueued or MergeUpdateOutcome.NoBackup)
        {
            Remember(before);
        }
        return (NoticeFor(result), result.Error);
    }

    public static MergeUpdateNotice? NoticeFor(MergeUpdateResult result) => result.Outcome switch
    {
        MergeUpdateOutcome.Done when result is { Updated: 0, Kept: 0 } => null,
        MergeUpdateOutcome.Done when result.Kept > 0 => new($"{result.Updated:N0} updated. {(result.Kept == 1 ? "1 stays as it was." : $"{result.Kept:N0} stay as they were.")}", null, false),
        MergeUpdateOutcome.Done => new(result.Updated == 1 ? "1 merged title updated" : $"{result.Updated:N0} merged titles updated", null, false),
        MergeUpdateOutcome.DownloadsQueued => new("Let your downloads finish first.", null, true),
        MergeUpdateOutcome.NoBackup => new("Couldn't save a backup, so nothing was changed.", null, true),
        MergeUpdateOutcome.Unfinished => new("Merged titles weren't all updated", $"{result.Updated:N0} updated. You can go on in Settings.", true),
        _ => null,
    };

    private void Remember(bool answered)
    {
        if (settings.MergeUpdateAnswered != answered)
        {
            settings.MergeUpdateAnswered = answered;
            settings.Save();
        }
    }
}
