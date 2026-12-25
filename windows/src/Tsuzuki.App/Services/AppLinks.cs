using System.Security;
using Microsoft.Win32;
using Microsoft.Windows.AppLifecycle;
using Tsuzuki.App.Design;
using Tsuzuki.Core;
using Tsuzuki.Core.Tracking;
using Windows.ApplicationModel.Activation;

namespace Tsuzuki.App;

public static class AppLinks
{
    private const string Place = @"Software\Classes\" + LinkScheme.Name;
    private const string CommandPlace = @"\shell\open\command";

    public static void Claim()
    {
        var exe = Environment.ProcessPath ?? Path.Combine(AppContext.BaseDirectory, "Tsuzuki.exe");
        try
        {
            using var known = Registry.ClassesRoot.OpenSubKey(LinkScheme.Name + CommandPlace);
            var registered = known?.GetValue(null) as string;
            if (registered == LinkScheme.Command(exe))
            {
                return;
            }
            if (!LinkScheme.MayClaim(registered, exe, DevBuild.Active, File.Exists))
            {
                throw new TrackerSignInException("This is a test build, and the browser hands its answer to the installed Tsuzuki. Sign in there.");
            }
            using var root = Registry.CurrentUser.CreateSubKey(Place);
            root.SetValue(null, "URL:" + AppIdentity.Name);
            root.SetValue("URL Protocol", string.Empty);
            using var command = Registry.CurrentUser.CreateSubKey(Place + CommandPlace);
            command.SetValue(null, LinkScheme.Command(exe));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or SecurityException)
        {
            Log.Error("link-claim", e);
            throw new TrackerSignInException("Windows didn't let Tsuzuki receive the answer from your browser.");
        }
    }

    public static void Release()
    {
        try
        {
            using var command = Registry.CurrentUser.OpenSubKey(Place + CommandPlace);
            if (Environment.ProcessPath is { } exe && LinkScheme.IsOwner(command?.GetValue(null) as string, exe))
            {
                Registry.CurrentUser.DeleteSubKeyTree(Place, throwOnMissingSubKey: false);
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or SecurityException)
        {
        }
    }

    public static string? In(AppActivationArguments activation) => activation.Data switch
    {
        IProtocolActivatedEventArgs protocol => protocol.Uri.OriginalString,
        ILaunchActivatedEventArgs launch => LinkScheme.Find(launch.Arguments ?? string.Empty),
        _ => null,
    };

    public static void Open(string? link)
    {
        if (link is not null && Services.TrackerDesk.Receive(link) == LinkReply.NothingWaiting)
        {
            Toasts.Show("That sign-in is no longer waiting", "Start it again from Settings.", Icons.Alert);
        }
    }
}
