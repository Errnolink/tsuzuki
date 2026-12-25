using Tsuzuki.Core;
using Tsuzuki.Presentation.Style;

namespace Tsuzuki.App;

public static class Services
{
    public static Engine? Engine { get; set; }
    public static AppSettings Settings { get; set; } = new();
    public static Tsuzuki.Core.Tracking.TrackerSignInDesk TrackerDesk { get; } = new();
    public static Tsuzuki.Core.Tracking.AutoTrackLinker? AutoTrack { get; set; }
}
