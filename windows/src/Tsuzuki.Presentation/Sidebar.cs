using Tsuzuki.Core.Library;

namespace Tsuzuki.Presentation;

public sealed record SidebarCategory(long? Uid, string Name);

public static class Sidebar
{
    public static bool InlineCategories(bool compact, bool expanded) => !compact && expanded;
    public static bool InlineSources(bool compact, bool expanded) => !compact && expanded;
    public static bool ShowLabel(bool compact) => !compact;
    public static IReadOnlyList<SidebarCategory> Categories(IReadOnlyList<CategoryInfo> categories, bool uncategorized)
    {
        var rows = new List<SidebarCategory>(categories.Count + 2) { new(null, "All") };
        foreach (var category in categories.OrderBy(c => c.Order)) rows.Add(new(category.Uid, category.Name));
        if (categories.Count > 0 && uncategorized) rows.Add(new(0, "Uncategorized"));
        return rows;
    }
}
