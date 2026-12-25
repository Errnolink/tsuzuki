using Tsuzuki.Core.Library;

namespace Tsuzuki.Presentation;

public static class LibraryCheckText
{
    public static (string Title, string Body, bool Failed) For(UpdateRunResult result)
    {
        if (result.Checked == 0)
        {
            return ("Nothing to check", "No title in your library has a source on this PC.", false);
        }
        if (result.Failed == result.Checked)
        {
            return ("Couldn't check for new chapters", "No source answered. Check your connection, then try again.", true);
        }
        var title = result.NewChapters switch
        {
            0 when result.Failed > 0 => "No new chapters found",
            0 => "You're up to date",
            1 => "1 new chapter",
            _ => $"{result.NewChapters:N0} new chapters",
        };
        return (title, result.Failed > 0 ? $"{result.Failed:N0} of {result.Checked:N0} titles could not be checked" : $"Checked {result.Checked:N0} {(result.Checked == 1 ? "title" : "titles")}", false);
    }
}
