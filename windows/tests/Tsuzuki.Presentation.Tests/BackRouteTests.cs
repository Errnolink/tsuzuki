using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class BackRouteTests
{
    [Fact]
    public void Escape_closes_what_is_on_top_before_it_leaves_the_page()
    {
        var route = new BackRoute();
        route.Visit("home");
        route.Visit("library");

        Assert.Equal(BackStep.CloseSheet, route.Next(sheetOpen: true, titleOpen: true));
        Assert.Equal(BackStep.CloseTitle, route.Next(sheetOpen: false, titleOpen: true));
        Assert.Equal(BackStep.PreviousPage, route.Next(sheetOpen: false, titleOpen: false));
    }

    [Fact]
    public void Repeated_Escape_walks_back_to_the_first_page_and_stops_there()
    {
        var route = new BackRoute();
        foreach (var page in new[] { "home", "library", "settings" })
        {
            route.Visit(page);
        }

        var walked = new List<string>();
        while (route.Next(false, false) == BackStep.PreviousPage)
        {
            walked.Add(route.Previous!);
            route.Visit(route.Previous!);
        }

        Assert.Equal(["library", "home"], walked);
    }

    [Fact]
    public void Opening_the_same_page_again_does_not_need_a_second_Escape()
    {
        var route = new BackRoute();
        route.Visit("home");
        route.Visit("library");
        route.Visit("library");

        Assert.Equal("home", route.Previous);
        route.Visit("home");
        Assert.Equal(BackStep.None, route.Next(false, false));
    }
}
