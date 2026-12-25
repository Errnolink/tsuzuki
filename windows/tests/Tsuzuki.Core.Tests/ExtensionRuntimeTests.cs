using Tsuzuki.Core.Extensions;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class ExtensionRuntimeTests
{
    [Fact]
    public void Only_a_published_bundle_supersedes_the_previous_pair()
    {
        var root = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var host = Path.Combine(root, "host.jar");
            File.WriteAllText(host, "host");
            var runtime = new ExtensionRuntime(root, host);
            var stage = Path.Combine(root, "stage");
            foreach (var dir in new[] { root, stage })
            {
                Directory.CreateDirectory(Path.Combine(dir, "jre", "bin"));
                File.WriteAllText(Path.Combine(dir, "jre", "bin", "java.exe"), dir);
                File.WriteAllText(Path.Combine(dir, Path.GetFileName(runtime.ServerJar)), dir);
            }
            Assert.Equal(root, File.ReadAllText(runtime.JavaPath));
            Assert.Equal(root, File.ReadAllText(runtime.ServerJar));
            Directory.Move(stage, Path.Combine(root, $"runtime-{ExtensionRuntime.ServerVersion}-{ExtensionRuntime.JreSha256[..12]}"));
            Assert.Equal(stage, File.ReadAllText(runtime.JavaPath));
            Assert.Equal(stage, File.ReadAllText(runtime.ServerJar));
        }
        finally
        {
            Directory.Delete(root, true);
        }
    }

    [Fact]
    public async Task A_pc_with_the_previous_runtime_gets_the_current_one()
    {
        var root = Directory.CreateDirectory(Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"))).FullName;
        Directory.CreateDirectory(Path.Combine(root, "jre", "bin"));
        var hostJar = Path.Combine(root, "host.jar");
        foreach (var file in new[] { Path.Combine(root, "jre", "bin", "java.exe"), Path.Combine(root, "suwayomi-server.jar"), hostJar })
        {
            await File.WriteAllTextAsync(file, "x", TestContext.Current.CancellationToken);
        }

        var runtime = new ExtensionRuntime(root, hostJar);
        Assert.False(runtime.Installed);

        await File.WriteAllTextAsync(runtime.ServerJar, "x", TestContext.Current.CancellationToken);
        await runtime.InstallAsync(new HttpClient(), null, TestContext.Current.CancellationToken);

        Assert.True(runtime.Installed);
        Assert.False(File.Exists(Path.Combine(root, "suwayomi-server.jar")));
    }

    [Fact]
    public async Task Publishing_a_bundle_removes_the_staging_folder_the_old_java_folder_and_the_old_jar()
    {
        var (root, runtime, bundle) = await PreviousLayout();
        var staging = Directory.CreateDirectory(Path.Combine(root, "runtime-" + Guid.NewGuid().ToString("N"))).FullName;
        await File.WriteAllTextAsync(Path.Combine(staging, "jre.zip"), "half", TestContext.Current.CancellationToken);

        runtime.Publish(await CompleteBundle(staging));

        AssertOnlyTheBundleIsLeft(root, bundle);
    }

    [Fact]
    public async Task Asking_to_install_on_a_complete_runtime_removes_the_same_leftovers()
    {
        var (root, runtime, bundle) = await PreviousLayout();
        await CompleteBundle(bundle);

        await runtime.InstallAsync(new HttpClient(), null, TestContext.Current.CancellationToken);

        AssertOnlyTheBundleIsLeft(root, bundle);
    }

    [Fact]
    public async Task A_leftover_in_use_does_not_fail_a_finished_install()
    {
        var (root, runtime, bundle) = await PreviousLayout();
        var leftover = Directory.GetDirectories(root, "runtime-*").Single(d => d != bundle && Path.GetFileName(d) != "runtime-notes");
        await CompleteBundle(bundle);
        using var held = new FileStream(Path.Combine(leftover, "jre.zip"), FileMode.Open, FileAccess.ReadWrite, FileShare.None);

        await runtime.InstallAsync(new HttpClient(), null, TestContext.Current.CancellationToken);

        Assert.True(runtime.Installed);
        Assert.True(Directory.Exists(leftover));
    }

    /// <summary>The layout before bundles (a Java folder and one server jar in the root), a staging folder an ended process left, a folder that is not ours, and no bundle.</summary>
    private static async Task<(string Root, ExtensionRuntime Runtime, string Bundle)> PreviousLayout()
    {
        var root = Directory.CreateDirectory(Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"))).FullName;
        var hostJar = Path.Combine(root, "host.jar");
        var runtime = new ExtensionRuntime(root, hostJar);
        foreach (var dir in new[] { Path.Combine(root, "jre", "bin"), Path.Combine(root, "runtime-" + Guid.NewGuid().ToString("N")), Path.Combine(root, "runtime-notes") })
        {
            Directory.CreateDirectory(dir);
        }
        foreach (var file in new[] { Path.Combine(root, "jre", "bin", "java.exe"), Path.Combine(root, "suwayomi-server.jar"), hostJar })
        {
            await File.WriteAllTextAsync(file, "x", TestContext.Current.CancellationToken);
        }
        var leftover = Directory.GetDirectories(root, "runtime-*").Single(d => Path.GetFileName(d) != "runtime-notes");
        await File.WriteAllTextAsync(Path.Combine(leftover, "jre.zip"), "half", TestContext.Current.CancellationToken);
        Assert.False(runtime.Installed);
        return (root, runtime, runtime.Bundle);
    }

    private static async Task<string> CompleteBundle(string folder)
    {
        Directory.CreateDirectory(Path.Combine(folder, "jre", "bin"));
        foreach (var file in new[] { Path.Combine(folder, "jre", "bin", "java.exe"), Path.Combine(folder, $"suwayomi-server-{ExtensionRuntime.ServerVersion}.jar") })
        {
            await File.WriteAllTextAsync(file, "x", TestContext.Current.CancellationToken);
        }
        return folder;
    }

    private static void AssertOnlyTheBundleIsLeft(string root, string bundle)
    {
        Assert.Equal([bundle, Path.Combine(root, "runtime-notes")], Directory.GetDirectories(root).OrderBy(d => d, StringComparer.Ordinal).ToArray());
        Assert.Equal(["host.jar"], Directory.GetFiles(root).Select(Path.GetFileName).ToArray());
        Assert.True(File.Exists(Path.Combine(bundle, "jre", "bin", "java.exe")));
    }
}
