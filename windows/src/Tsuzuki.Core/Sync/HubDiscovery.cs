using System.Buffers.Binary;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using Microsoft.Data.Sqlite;

namespace Tsuzuki.Core.Sync;

/// <summary>Advertise the IPv4 Kestrel listener, never the computer name or credentials.</summary>
internal sealed class HubDiscovery : IDisposable
{
    internal const string Service = "_tsuzuki._tcp.local";
    private static readonly IPEndPoint Group = new(IPAddress.Parse("224.0.0.251"), 5353);
    private static readonly TimeSpan Heartbeat = TimeSpan.FromMinutes(5);
    private readonly string _id;
    private readonly int _port;
    private readonly Func<long> _readSeq;
    private readonly Func<IEnumerable<IPAddress>> _addresses;
    private readonly object _gate = new();
    private readonly Timer _heartbeat;
    private readonly Timer _changed;
    private readonly List<Link> _links = [];
    private long _lastSeq = -1;
    private bool _disposed;

    internal HubDiscovery(string id, int port, Func<long> readSeq, Func<IEnumerable<IPAddress>> addresses)
    {
        _id = id;
        _port = port;
        _readSeq = readSeq;
        _addresses = addresses;
        _changed = new Timer(_ => Publish(false));
        _heartbeat = new Timer(_ => Publish(true), null, TimeSpan.Zero, Heartbeat);
        NetworkChange.NetworkAddressChanged += NetworkChanged;
    }

    private void NetworkChanged(object? sender, EventArgs args) => Schedule();

    internal void Schedule()
    {
        lock (_gate)
        {
            if (!_disposed) _changed.Change(TimeSpan.FromSeconds(1), Timeout.InfiniteTimeSpan);
        }
    }

    // Local writes already commit their delta and seq together. Sample that watermark,
    // not a rendered library. Rotate the instance so old Android NSD also gets a new
    // onServiceFound callback, even when only the data (not the address) changed.
    private void Publish(bool heartbeat)
    {
        lock (_gate)
        {
            if (_disposed) return;
            long seq;
            try { seq = _readSeq(); }
            catch (SqliteException) { return; } // busy: the next change or heartbeat catches up
            var addresses = _addresses().ToHashSet();
            foreach (var link in _links.ToArray())
            {
                if (addresses.Contains(link.Address)) continue;
                _links.Remove(link);
                link.Dispose();
            }
            var instance = $"tz-{_id}-{Guid.NewGuid():N}"[..48];
            foreach (var ip in addresses)
            {
                var link = _links.Find(l => l.Address.Equals(ip));
                if (link == null)
                {
                    try { link = new Link(ip); }
                    catch (SocketException) { continue; } // multicast disabled; HTTP still works
                    _links.Add(link);
                }
                else if (!heartbeat && seq == _lastSeq) continue;
                link.Advertise(_id, instance, _port);
            }
            _lastSeq = seq;
        }
    }

    public void Dispose()
    {
        NetworkChange.NetworkAddressChanged -= NetworkChanged;
        lock (_gate)
        {
            _disposed = true;
            _changed.Dispose();
            _heartbeat.Dispose();
            foreach (var link in _links) link.Dispose();
            _links.Clear();
        }
    }

    private sealed class Link : IDisposable
    {
        internal IPAddress Address { get; }
        private readonly UdpClient _udp = new(AddressFamily.InterNetwork);
        private readonly object _send = new();
        private byte[]? _answer, _goodbye;
        private string _instance = "", _host = "";
        private long _lastReply;

        internal Link(IPAddress ip)
        {
            Address = ip;
            try
            {
                _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                _udp.Client.Bind(new IPEndPoint(IPAddress.Any, Group.Port));
                _udp.JoinMulticastGroup(Group.Address, ip);
                _udp.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface, ip.GetAddressBytes());
                _udp.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastTimeToLive, 255);
                _ = ListenAsync();
            }
            catch (SocketException) { _udp.Dispose(); throw; }
        }

        internal void Advertise(string id, string instance, int port)
        {
            lock (_send)
            {
                Send(_goodbye);
                _instance = instance + "." + Service;
                _host = $"tz-{id}.local";
                _answer = Answer(id, _instance, _host, Address, port, 330);
                _goodbye = Answer(id, _instance, _host, Address, port, 0);
                Send(_answer);
            }
        }

        private async Task ListenAsync()
        {
            try
            {
                while (true)
                {
                    var packet = await _udp.ReceiveAsync().ConfigureAwait(false);
                    lock (_send)
                    {
                        if (Environment.TickCount64 - _lastReply < 250 || !Asked(packet.Buffer, _instance, _host)) continue;
                        _lastReply = Environment.TickCount64;
                        Send(_answer);
                    }
                }
            }
            catch (ObjectDisposedException) { }
            catch (SocketException) { } // interface went away
        }

        private void Send(byte[]? bytes)
        {
            if (bytes == null) return;
            try { _udp.Send(bytes, bytes.Length, Group); }
            catch (SocketException) { } // interface went away
        }

        public void Dispose()
        {
            lock (_send)
            {
                Send(_goodbye);
                _answer = null;
                _udp.Dispose();
            }
        }
    }

    // Only consume the question section. Bound label and compression-pointer traversal
    // as the packet is untrusted, and never respond to answers (including our own).
    internal static bool Asked(ReadOnlySpan<byte> data, string instance, string host)
    {
        if (data.Length < 12 || (data[2] & 0xf8) != 0) return false;
        var count = BinaryPrimitives.ReadUInt16BigEndian(data[4..]);
        var pos = 12;
        Span<byte> name = stackalloc byte[255];
        for (var i = 0; i < count; i++)
        {
            int end = -1, len = 0, jumps = 0;
            while (true)
            {
                if (pos >= data.Length) return false;
                var n = data[pos++];
                if (n == 0) break;
                if ((n & 0xc0) == 0xc0)
                {
                    if (pos >= data.Length || ++jumps > 8) return false;
                    if (end < 0) end = pos + 1;
                    pos = ((n & 63) << 8) | data[pos];
                    continue;
                }
                if (n > 63 || pos + n > data.Length || len + n + 1 > name.Length) return false;
                if (len != 0) name[len++] = (byte)'.';
                data.Slice(pos, n).CopyTo(name[len..]);
                len += n;
                pos += n;
            }
            if (end >= 0) pos = end;
            if (pos + 4 > data.Length) return false;
            pos += 4;
            if (len != Service.Length && len != instance.Length && len != host.Length) continue;
            var query = Encoding.ASCII.GetString(name[..len]);
            if (query.Equals(Service, StringComparison.OrdinalIgnoreCase) ||
                query.Equals(instance, StringComparison.OrdinalIgnoreCase) ||
                query.Equals(host, StringComparison.OrdinalIgnoreCase)) return true;
        }
        return false;
    }

    internal static byte[] Answer(string id, string instance, string host, IPAddress address, int port, int ttl)
    {
        using var packet = new MemoryStream(512);
        void Word(int n) { packet.WriteByte((byte)(n >> 8)); packet.WriteByte((byte)n); }
        void Label(string s) { packet.WriteByte((byte)s.Length); packet.Write(Encoding.ASCII.GetBytes(s)); }
        void Name(string s) { foreach (var label in s.Split('.')) Label(label); packet.WriteByte(0); }
        void Record(string owner, int type, Action body)
        {
            Name(owner); Word(type); Word(type == 12 ? 1 : 0x8001); Word(0); Word(ttl);
            var offset = packet.Position;
            Word(0); body();
            var end = packet.Position;
            packet.Position = offset; Word((int)(end - offset - 2)); packet.Position = end;
        }
        Word(0); Word(0x8400); Word(0); Word(4); Word(0); Word(0);
        Record(Service, 12, () => Name(instance));
        Record(instance, 33, () => { Word(0); Word(0); Word(port); Name(host); });
        Record(instance, 16, () => Label("id=" + id));
        Record(host, 1, () => packet.Write(address.GetAddressBytes()));
        return packet.ToArray();
    }
}
