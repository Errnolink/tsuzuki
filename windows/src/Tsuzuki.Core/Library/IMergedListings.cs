namespace Tsuzuki.Core.Library;

public sealed record MergedListing(long? ListingId, long Source, string Url, string Title, bool IsInfoManga);

public interface IMergedListings
{
    Task<IReadOnlyList<MergedListing>?> GetListingsAsync(long mangaId, CancellationToken ct = default);
}
