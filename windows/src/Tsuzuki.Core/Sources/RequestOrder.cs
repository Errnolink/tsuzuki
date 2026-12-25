namespace Tsuzuki.Core.Sources;

public static class RequestOrder
{
    private static readonly AsyncLocal<bool> Behind = new();

    public static bool InBackground => Behind.Value;

    public static IDisposable Background() => new Scope(true);

    public static IDisposable Reader() => new Scope(false);

    private sealed class Scope : IDisposable
    {
        private readonly bool earlier = Behind.Value;

        public Scope(bool behind) => Behind.Value = behind;

        public void Dispose() => Behind.Value = earlier;
    }
}
