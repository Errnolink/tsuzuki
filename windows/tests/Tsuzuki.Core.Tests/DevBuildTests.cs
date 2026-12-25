using Tsuzuki.Core;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class DevBuildTests
{
    [Fact]
    public void ADevelopmentRunCannotBePointedAtTheInstalledLibrary()
    {
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var installed = Path.Combine(local, AppIdentity.StableDataFolder);
        Assert.False(DevBuild.IsPrivate(installed));
        Assert.False(DevBuild.IsPrivate(installed.ToUpperInvariant() + Path.DirectorySeparatorChar));
        Assert.False(DevBuild.IsPrivate(Path.Combine(installed, "logs", "..")));
        Assert.False(DevBuild.IsPrivate(local));
        Assert.True(DevBuild.IsPrivate(Path.Combine(Path.GetTempPath(), "..", "..", "..", "sandbox")));
    }

    [Fact]
    public void AnOrdinaryBuildUsesTheInstalledLibraryAndNoSandbox()
    {
        Assert.False(DevBuild.Active);
        Assert.Equal(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), AppIdentity.DataFolder), AppPaths.Default.Root);
    }
}
