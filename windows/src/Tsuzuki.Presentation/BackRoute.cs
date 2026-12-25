namespace Tsuzuki.Presentation;

public enum BackStep
{
    None,
    CloseSheet,
    CloseTitle,
    PreviousPage,
}

public sealed class BackRoute(int capacity = 16)
{
    private readonly List<string> pages = [];

    public string? Previous => pages.Count > 1 ? pages[^2] : null;

    public void Visit(string page)
    {
        if (pages.Count > 0 && pages[^1] == page)
        {
            return;
        }
        if (Previous == page)
        {
            pages.RemoveAt(pages.Count - 1);
            return;
        }
        pages.Add(page);
        if (pages.Count > capacity)
        {
            pages.RemoveAt(0);
        }
    }

    public BackStep Next(bool sheetOpen, bool titleOpen) =>
        sheetOpen ? BackStep.CloseSheet
        : titleOpen ? BackStep.CloseTitle
        : Previous is not null ? BackStep.PreviousPage
        : BackStep.None;
}
