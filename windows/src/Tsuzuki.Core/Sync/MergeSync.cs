namespace Tsuzuki.Core.Sync;

/// <summary>
/// The names of the Neko-style merge exchange (docs/neko-merge/EXCHANGE.md) and its switch.
/// Off, the hub sends, reads and answers as before this contract: no capability, no
/// admission, no stage, no kept answer. On, it is given to the hub and the engine in their
/// constructors, never changed while they run.
/// </summary>
internal static class MergeSync
{
    public const bool Enabled = true;

    public const string Capability = "neko-merge-1";
    public const string HeaderForm = "X-Sync-Form";
    public const string HeaderRequestId = "X-Sync-Request-ID";
    public const string HeaderBase = "X-Sync-Base";

    public const string NativeForm = "native";
    public const string LegacyForm = "legacy";

    public static bool Announced(string capsHeader) =>
        capsHeader.Split(',').Any(cap => cap.Trim().Equals(Capability, StringComparison.OrdinalIgnoreCase));
}

/// <param name="Native">The request announced the capability, so it is read and answered in the native form.</param>
/// <param name="RequestId">X-Sync-Request-ID of the request, when it carries one.</param>
internal sealed record SyncExchange(bool Native, string? RequestId);
