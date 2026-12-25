using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Downloads;
using Tsuzuki.Core.Extensions;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Sync;

namespace Tsuzuki.Core;

public sealed class Engine(
    AppPaths paths,
    ILibraryStore library,
    IMergeEditor merges,
    ISourceRegistry sources,
    DiskImageCache covers,
    DiskImageCache pages,
    ISyncHub hub,
    IBackupService backup,
    DownloadQueue downloads,
    ExtensionManager extensions,
    Tsuzuki.Core.Tracking.TrackService tracking,
    Tsuzuki.Core.Tracking.AutoTrackLinker autoTrack,
    LibraryActivity activity)
{
    public AppPaths Paths { get; } = paths;
    public ILibraryStore Library { get; } = library;
    public IMergeEditor Merges { get; } = merges;
    public ISourceRegistry Sources { get; } = sources;
    public DiskImageCache Covers { get; } = covers;
    public DiskImageCache Pages { get; } = pages;
    public ISyncHub Hub { get; } = hub;
    public IBackupService Backup { get; } = backup;
    public DownloadQueue Downloads { get; } = downloads;
    public ExtensionManager Extensions { get; } = extensions;
    public Tsuzuki.Core.Tracking.TrackService Tracking { get; } = tracking;
    public Tsuzuki.Core.Tracking.AutoTrackLinker AutoTrack { get; } = autoTrack;
    public required Tsuzuki.Core.Storage.MergeStore MergedTitles { get; init; }
    public required Tsuzuki.Core.Storage.MergeUpdate MergeUpdate { get; init; }
    public LibraryRefresher Refresher { get; } = new(library, sources, activity);
    public ListingCache Listings { get; } = new(Path.Combine(paths.Root, "cache", "listings"));
}
