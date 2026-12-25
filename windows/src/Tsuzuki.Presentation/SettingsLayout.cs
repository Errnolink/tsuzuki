namespace Tsuzuki.Presentation;

public enum SettingId
{
    Theme,
    DetailsHeader,
    CoverSize,
    CheckForChapters,
    PageLayout,
    ReadingDirection,
    CoverPageAlone,
    DataSaver,
    ReaderShortcuts,
    DownloadFolder,
    AutoDownload,
    DeleteAfterReading,
    UnmeteredOnly,
    Extensions,
    SourceLanguages,
    TrackerAccounts,
    PhoneTrackers,
    UpdateProgress,
    LinkMangaDexTitles,
    PairPhone,
    KeepSyncing,
    StartWithWindows,
    BackUpNow,
    BackupFolder,
    BackupDrive,
    DailyBackup,
    BackupsToKeep,
    RestoreBackup,
    UpdateMergedTitles,
    CheckForUpdates,
    UpdateNow,
    AppVersion,
    DataFolder,
    MangaDexNotice,
    IconNotice,
}

public sealed record SettingsGroup(string Title, IReadOnlyList<SettingId> Settings);

public static class SettingsLayout
{
    public static IReadOnlyList<SettingsGroup> Groups { get; } =
    [
        new("Appearance", [SettingId.Theme, SettingId.DetailsHeader]),
        new("Library", [SettingId.CoverSize, SettingId.CheckForChapters]),
        new("Reading", [SettingId.PageLayout, SettingId.ReadingDirection, SettingId.CoverPageAlone, SettingId.DataSaver, SettingId.ReaderShortcuts]),
        new("Downloads", [SettingId.DownloadFolder, SettingId.AutoDownload, SettingId.DeleteAfterReading, SettingId.UnmeteredOnly]),
        new("Sources", [SettingId.Extensions, SettingId.SourceLanguages]),
        new("Tracking", [SettingId.TrackerAccounts, SettingId.PhoneTrackers, SettingId.UpdateProgress, SettingId.LinkMangaDexTitles]),
        new("When closed", [SettingId.KeepSyncing, SettingId.StartWithWindows]),
        new("Phone sync", [SettingId.PairPhone]),
        new("Backups", [SettingId.BackUpNow, SettingId.BackupFolder, SettingId.BackupDrive, SettingId.DailyBackup, SettingId.BackupsToKeep, SettingId.RestoreBackup, SettingId.UpdateMergedTitles]),
        new("About", [SettingId.CheckForUpdates, SettingId.UpdateNow, SettingId.AppVersion, SettingId.DataFolder, SettingId.MangaDexNotice, SettingId.IconNotice]),
    ];
}
