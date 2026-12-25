using Tsuzuki.Core;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class LinkSchemeTests
{
    private const string Installed = @"C:\Users\Reader\AppData\Local\Tsuzuki\current\Tsuzuki.exe";
    private const string Test = @"E:\Scratch\winci\trackers\Tsuzuki.exe";

    [Fact]
    public void A_test_build_never_takes_the_links_from_the_installed_app()
    {
        Assert.False(LinkScheme.MayClaim(LinkScheme.Command(Installed), Test, testBuild: true, _ => true));
        Assert.False(LinkScheme.MayClaim(Installed + " %1", Test, testBuild: true, _ => true));
    }

    [Fact]
    public void A_test_build_may_use_the_links_while_nobody_else_does()
    {
        Assert.True(LinkScheme.MayClaim(null, Test, testBuild: true, _ => true));
        Assert.True(LinkScheme.MayClaim(LinkScheme.Command(Installed), Test, testBuild: true, _ => false));
        Assert.True(LinkScheme.MayClaim(LinkScheme.Command(Test.ToUpperInvariant()), Test, testBuild: true, _ => true));
    }

    [Fact]
    public void The_installed_app_takes_the_links_back_from_a_test_build() =>
        Assert.True(LinkScheme.MayClaim(LinkScheme.Command(Test), Installed, testBuild: false, _ => true));

    [Theory]
    [InlineData("\"C:\\Tsuzuki\\Tsuzuki.exe\" \"tsuzuki://anilist-auth#access_token=a.b-c_d&state=x%20y\"", "tsuzuki://anilist-auth#access_token=a.b-c_d&state=x%20y")]
    [InlineData("tsuzuki://pair?host=a", "tsuzuki://pair?host=a")]
    [InlineData("\"C:\\Tsuzuki\\Tsuzuki.exe\" --background", null)]
    public void The_link_is_found_in_what_windows_hands_over(string commandLine, string? link) =>
        Assert.Equal(link, LinkScheme.Find(commandLine));
}
