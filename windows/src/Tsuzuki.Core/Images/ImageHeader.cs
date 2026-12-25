using System.Buffers.Binary;

namespace Tsuzuki.Core.Images;

public static class ImageHeader
{
    public const int MaxScanBytes = 262144;

    public static (int Width, int Height)? Read(string path)
    {
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 4096, FileOptions.SequentialScan);
            return Read(stream);
        }
        catch (IOException)
        {
            return null;
        }
        catch (UnauthorizedAccessException)
        {
            return null;
        }
    }

    public static (int Width, int Height)? Read(Stream stream)
    {
        var head = new byte[MaxScanBytes];
        var length = 0;
        try
        {
            while (length < head.Length)
            {
                var read = stream.Read(head, length, head.Length - length);
                if (read == 0)
                {
                    break;
                }
                length += read;
            }
        }
        catch (IOException)
        {
            return null;
        }
        return Parse(head.AsSpan(0, length));
    }

    public static (int Width, int Height)? Parse(ReadOnlySpan<byte> data)
    {
        if (data.Length >= 24 && data.StartsWith((ReadOnlySpan<byte>)[0x89, (byte)'P', (byte)'N', (byte)'G', 0x0D, 0x0A, 0x1A, 0x0A]))
        {
            return FromBlock(data[16..24]);
        }
        if (data.Length >= 10 && (data.StartsWith("GIF87a"u8) || data.StartsWith("GIF89a"u8)))
        {
            return (BinaryPrimitives.ReadUInt16LittleEndian(data[6..8]), BinaryPrimitives.ReadUInt16LittleEndian(data[8..10]));
        }
        if (data.Length >= 26 && data.StartsWith("BM"u8))
        {
            var width = BinaryPrimitives.ReadInt32LittleEndian(data[18..22]);
            var height = Math.Abs(BinaryPrimitives.ReadInt32LittleEndian(data[22..26]));
            return width > 0 && height > 0 ? (width, height) : null;
        }
        if (data.Length >= 30 && data.StartsWith("RIFF"u8) && data.Slice(8, 4).SequenceEqual("WEBP"u8))
        {
            return ParseWebp(data[12..]);
        }
        if (data.Length >= 12 && data.Slice(4, 4).SequenceEqual("ftyp"u8))
        {
            var brand = data.Slice(8, 4);
            if (brand.SequenceEqual("avif"u8) || brand.SequenceEqual("avis"u8) || brand.SequenceEqual("mif1"u8))
            {
                return ParseIsoBmff(data);
            }
        }
        if (data.Length >= 4 && data[0] == 0xFF && data[1] == 0xD8)
        {
            return ParseJpeg(data);
        }
        return null;
    }

    private static (int, int)? FromBlock(ReadOnlySpan<byte> block) =>
        FromPair(BinaryPrimitives.ReadInt32BigEndian(block[..4]), BinaryPrimitives.ReadInt32BigEndian(block.Slice(4, 4)));

    private static (int, int)? FromPair(int width, int height) =>
        width > 0 && height > 0 ? (width, height) : null;

    private static (int, int)? ParseWebp(ReadOnlySpan<byte> data)
    {
        var type = data[..4];
        if (type.SequenceEqual("VP8 "u8))
        {
            if (data.Length < 17 || data[11] != 0x9D || data[12] != 0x01 || data[13] != 0x2A)
            {
                return null;
            }
            var width = BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(14, 2)) & 0x3FFF;
            var height = BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(16, 2)) & 0x3FFF;
            return FromPair(width, height);
        }
        if (type.SequenceEqual("VP8L"u8))
        {
            if (data.Length < 10 || data[8] != 0x2F)
            {
                return null;
            }
            var bits = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(9, 4));
            var width = (int)(bits & 0x3FFF) + 1;
            var height = (int)((bits >> 14) & 0x3FFF) + 1;
            return FromPair(width, height);
        }
        if (type.SequenceEqual("VP8X"u8))
        {
            if (data.Length < 18)
            {
                return null;
            }
            var width = (data[12] | (data[13] << 8) | (data[14] << 16)) + 1;
            var height = (data[15] | (data[16] << 8) | (data[17] << 16)) + 1;
            return FromPair(width, height);
        }
        return null;
    }

    private static (int, int)? ParseJpeg(ReadOnlySpan<byte> data)
    {
        var i = 2;
        while (i + 4 <= data.Length)
        {
            if (data[i] != 0xFF)
            {
                i++;
                continue;
            }
            var marker = data[i + 1];
            if (marker is 0xD8 or 0x01 or >= 0xD0 and <= 0xD7)
            {
                i += 2;
                continue;
            }
            if (marker == 0xFF)
            {
                i++;
                continue;
            }
            if (i + 4 > data.Length)
            {
                return null;
            }
            var segmentLength = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(i + 2, 2));
            if (marker is >= 0xC0 and <= 0xCF and not 0xC4 and not 0xC8 and not 0xCC)
            {
                if (i + 9 > data.Length)
                {
                    return null;
                }
                var height = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(i + 5, 2));
                var width = BinaryPrimitives.ReadUInt16BigEndian(data.Slice(i + 7, 2));
                return FromPair(width, height);
            }
            if (marker == 0xDA || segmentLength < 2)
            {
                return null;
            }
            i += 2 + segmentLength;
        }
        return null;
    }

    private static (int, int)? ParseIsoBmff(ReadOnlySpan<byte> data)
    {
        var stack = new Stack<(int Start, int End)>();
        stack.Push((0, data.Length));
        while (stack.Count > 0)
        {
            var (start, end) = stack.Pop();
            var i = start;
            while (i + 8 <= end)
            {
                var size = (long)BinaryPrimitives.ReadUInt32BigEndian(data.Slice(i, 4));
                var type = data.Slice(i + 4, 4);
                var header = 8;
                if (size == 1)
                {
                    if (i + 16 > end)
                    {
                        return null;
                    }
                    size = (long)BinaryPrimitives.ReadUInt64BigEndian(data.Slice(i + 8, 8));
                    header = 16;
                }
                else if (size == 0)
                {
                    size = end - i;
                }
                if (size < header)
                {
                    break;
                }
                // Only the head of the file is read, so the picture data usually runs past it.
                size = Math.Min(size, end - i);
                if (type.SequenceEqual("ispe"u8) && size >= header + 12)
                {
                    var width = BinaryPrimitives.ReadUInt32BigEndian(data.Slice(i + header + 4, 4));
                    var height = BinaryPrimitives.ReadUInt32BigEndian(data.Slice(i + header + 8, 4));
                    return FromPair((int)width, (int)height);
                }
                if (type.SequenceEqual("meta"u8) || type.SequenceEqual("iprp"u8) || type.SequenceEqual("ipco"u8) || type.SequenceEqual("iinf"u8) || type.SequenceEqual("moov"u8) || type.SequenceEqual("trak"u8) || type.SequenceEqual("mdia"u8) || type.SequenceEqual("minf"u8) || type.SequenceEqual("stbl"u8))
                {
                    var childStart = i + header;
                    if (type.SequenceEqual("meta"u8))
                    {
                        childStart += 4;
                    }
                    if (childStart < i + size)
                    {
                        stack.Push((childStart, i + (int)size));
                    }
                }
                i += (int)size;
            }
        }
        return null;
    }
}
