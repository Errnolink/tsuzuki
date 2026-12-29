using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

namespace Tsuzuki.Core.Extensions;

internal static class ApkSignatureVerifier
{
    private const uint EocdSignature = 0x06054B50;
    private const uint ApkSigBlockV2Id = 0x7109871A;
    private const uint ApkSigBlockV3Id = 0xF05368C0;
    private const int ChunkSize = 1024 * 1024;
    private const int MaxCommentLength = 65535;
    private static ReadOnlySpan<byte> BlockMagic => "APK Sig Block 42"u8;

    private const uint SigRsaPssSha256 = 0x0101;
    private const uint SigRsaPssSha512 = 0x0102;
    private const uint SigRsaPkcs1Sha256 = 0x0103;
    private const uint SigRsaPkcs1Sha512 = 0x0104;
    private const uint SigEcdsaSha256 = 0x0201;
    private const uint SigEcdsaSha512 = 0x0202;

    public static bool IsValidPackageName(string? package)
    {
        if (string.IsNullOrEmpty(package) || package[0] == '.' || package[^1] == '.' || package.Contains("..", StringComparison.Ordinal))
        {
            return false;
        }
        foreach (var ch in package)
        {
            var ok = (ch >= 'a' && ch <= 'z') ||
                (ch >= 'A' && ch <= 'Z') ||
                (ch >= '0' && ch <= '9') ||
                ch == '.' ||
                ch == '_';
            if (!ok)
            {
                return false;
            }
        }
        return true;
    }

    public static string VerifySignedApk(string apkPath, string expectedSigningKey)
    {
        using var stream = File.OpenRead(apkPath);
        return VerifySignedApk(stream, expectedSigningKey);
    }

    public static string VerifySignedApk(Stream stream, string? expectedSigningKey)
    {
        var (eocdOffset, cdOffset, eocd) = FindEocd(stream);
        if (cdOffset > eocdOffset || cdOffset < 32)
        {
            throw new InvalidDataException("APK has no valid signing block.");
        }
        var (blockStart, v2Block, v3Block) = ReadSigningBlocks(stream, cdOffset);
        if (v3Block is null && v2Block is null)
        {
            throw new InvalidDataException("APK is missing a v2 or v3 signature block.");
        }
        var patchedEocd = (byte[])eocd.Clone();
        BinaryPrimitives.WriteUInt32LittleEndian(patchedEocd.AsSpan(16, 4), checked((uint)blockStart));

        var digestCache = new Dictionary<HashAlgorithmName, byte[]>();
        string? match = null;
        if (v3Block is not null)
        {
            match = VerifySchemeBlock(stream, blockStart, cdOffset, eocdOffset, patchedEocd, v3Block, isV3: true, expectedSigningKey, digestCache);
        }
        if (match is null && v2Block is not null)
        {
            match = VerifySchemeBlock(stream, blockStart, cdOffset, eocdOffset, patchedEocd, v2Block, isV3: false, expectedSigningKey, digestCache);
        }
        return match ?? throw new InvalidDataException("APK signature did not match the expected store key.");
    }

    private static (long EocdOffset, long CdOffset, byte[] Eocd) FindEocd(Stream stream)
    {
        var length = stream.Length;
        if (length < 22)
        {
            throw new InvalidDataException("File is too small to be an APK.");
        }
        var tailSize = (int)Math.Min(length, 22 + MaxCommentLength);
        var tailStart = length - tailSize;
        var tail = new byte[tailSize];
        stream.Position = tailStart;
        stream.ReadExactly(tail);
        for (var i = tailSize - 22; i >= 0; i--)
        {
            if (BinaryPrimitives.ReadUInt32LittleEndian(tail.AsSpan(i, 4)) != EocdSignature)
            {
                continue;
            }
            var commentLength = BinaryPrimitives.ReadUInt16LittleEndian(tail.AsSpan(i + 20, 2));
            if (i + 22 + commentLength == tailSize)
            {
                var cdOffset = BinaryPrimitives.ReadUInt32LittleEndian(tail.AsSpan(i + 16, 4));
                var eocd = tail.AsSpan(i).ToArray();
                return (tailStart + i, cdOffset, eocd);
            }
        }
        throw new InvalidDataException("APK central directory record was not found.");
    }

    private static (long BlockStart, byte[]? V2Block, byte[]? V3Block) ReadSigningBlocks(Stream stream, long cdOffset)
    {
        var footer = new byte[24];
        stream.Position = cdOffset - 24;
        stream.ReadExactly(footer);
        if (!footer.AsSpan(8, 16).SequenceEqual(BlockMagic))
        {
            throw new InvalidDataException("APK has no APK Signing Block.");
        }
        var sizeFooter = BinaryPrimitives.ReadUInt64LittleEndian(footer.AsSpan(0, 8));
        if (sizeFooter < 24 || sizeFooter > (ulong)(cdOffset - 8))
        {
            throw new InvalidDataException("APK Signing Block size is invalid.");
        }
        var blockStart = cdOffset - 8 - (long)sizeFooter;
        var block = new byte[(long)sizeFooter + 8];
        stream.Position = blockStart;
        stream.ReadExactly(block);
        var sizeHeader = BinaryPrimitives.ReadUInt64LittleEndian(block.AsSpan(0, 8));
        if (sizeHeader != sizeFooter)
        {
            throw new InvalidDataException("APK Signing Block header and footer sizes differ.");
        }
        byte[]? v2 = null;
        byte[]? v3 = null;
        var pos = 8;
        var end = block.Length - 24;
        while (pos < end)
        {
            if (end - pos < 12)
            {
                throw new InvalidDataException("Truncated APK Signing Block entry.");
            }
            var pairLen = BinaryPrimitives.ReadUInt64LittleEndian(block.AsSpan(pos, 8));
            pos += 8;
            if (pairLen < 4 || pairLen > (ulong)(end - pos))
            {
                throw new InvalidDataException("Invalid APK Signing Block entry length.");
            }
            var id = BinaryPrimitives.ReadUInt32LittleEndian(block.AsSpan(pos, 4));
            var valueLen = (int)(pairLen - 4);
            var valueStart = pos + 4;
            if (id == ApkSigBlockV2Id)
            {
                v2 = block.AsSpan(valueStart, valueLen).ToArray();
            }
            else if (id == ApkSigBlockV3Id)
            {
                v3 = block.AsSpan(valueStart, valueLen).ToArray();
            }
            pos += (int)pairLen;
        }
        return (blockStart, v2, v3);
    }

    private static string? VerifySchemeBlock(
        Stream stream,
        long blockStart,
        long cdOffset,
        long eocdOffset,
        byte[] patchedEocd,
        byte[] block,
        bool isV3,
        string? expectedSigningKey,
        Dictionary<HashAlgorithmName, byte[]> digestCache)
    {
        var signers = ReadSlice(block, out var rest);
        if (rest.Length != 0)
        {
            return null;
        }
        while (!signers.IsEmpty)
        {
            var signer = ReadSlice(signers, out signers);
            var fingerprint = VerifySigner(stream, blockStart, cdOffset, eocdOffset, patchedEocd, signer, isV3, expectedSigningKey, digestCache);
            if (fingerprint is not null)
            {
                return fingerprint;
            }
        }
        return null;
    }

    private static string? VerifySigner(
        Stream stream,
        long blockStart,
        long cdOffset,
        long eocdOffset,
        byte[] patchedEocd,
        ReadOnlySpan<byte> signer,
        bool isV3,
        string? expectedSigningKey,
        Dictionary<HashAlgorithmName, byte[]> digestCache)
    {
        var signedData = ReadSlice(signer, out var afterSignedData);
        ReadOnlySpan<byte> sigCursor = afterSignedData;
        if (isV3)
        {
            if (sigCursor.Length < 8)
            {
                return null;
            }
            sigCursor = sigCursor[8..];
        }
        var signatures = ReadSlice(sigCursor, out var afterSignatures);
        var publicKey = ReadSlice(afterSignatures, out _);

        var digestsSlice = ReadSlice(signedData, out var afterDigests);
        var certsSlice = ReadSlice(afterDigests, out _);
        if (certsSlice.IsEmpty)
        {
            return null;
        }
        var firstCertBytes = ReadSlice(certsSlice, out _).ToArray();
        using var cert = X509CertificateLoader.LoadCertificate(firstCertBytes);
        var certFingerprint = Convert.ToHexStringLower(SHA256.HashData(cert.RawData));
        if (expectedSigningKey is not null && !certFingerprint.Equals(expectedSigningKey, StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }
        if (!PublicKeyMatches(cert, publicKey))
        {
            return null;
        }

        var digests = new Dictionary<uint, byte[]>();
        while (!digestsSlice.IsEmpty)
        {
            var entry = ReadSlice(digestsSlice, out digestsSlice);
            if (entry.Length < 4)
            {
                return null;
            }
            var alg = BinaryPrimitives.ReadUInt32LittleEndian(entry[..4]);
            var digest = ReadSlice(entry[4..], out _);
            digests[alg] = digest.ToArray();
        }

        var signedBytes = signedData.ToArray();
        while (!signatures.IsEmpty)
        {
            var entry = ReadSlice(signatures, out signatures);
            if (entry.Length < 4)
            {
                return null;
            }
            var alg = BinaryPrimitives.ReadUInt32LittleEndian(entry[..4]);
            var sigBytes = ReadSlice(entry[4..], out _).ToArray();
            if (!digests.TryGetValue(alg, out var expectedDigest))
            {
                continue;
            }
            if (!TryGetAlgorithm(alg, out var hashAlg))
            {
                continue;
            }
            if (!VerifySignatureBytes(cert, alg, hashAlg, signedBytes, sigBytes))
            {
                continue;
            }
            if (!digestCache.TryGetValue(hashAlg, out var actualDigest))
            {
                actualDigest = ComputeApkDigest(stream, blockStart, cdOffset, eocdOffset, patchedEocd, hashAlg);
                digestCache[hashAlg] = actualDigest;
            }
            if (CryptographicOperations.FixedTimeEquals(actualDigest, expectedDigest))
            {
                return certFingerprint;
            }
        }
        return null;
    }

    private static bool PublicKeyMatches(X509Certificate2 cert, ReadOnlySpan<byte> publicKeySpki)
    {
        using var rsa = cert.GetRSAPublicKey();
        if (rsa is not null)
        {
            return rsa.ExportSubjectPublicKeyInfo().AsSpan().SequenceEqual(publicKeySpki);
        }
        using var ecdsa = cert.GetECDsaPublicKey();
        if (ecdsa is not null)
        {
            return ecdsa.ExportSubjectPublicKeyInfo().AsSpan().SequenceEqual(publicKeySpki);
        }
        return false;
    }

    private static bool TryGetAlgorithm(uint alg, out HashAlgorithmName hash)
    {
        switch (alg)
        {
            case SigRsaPssSha256:
            case SigRsaPkcs1Sha256:
            case SigEcdsaSha256:
                hash = HashAlgorithmName.SHA256;
                return true;
            case SigRsaPssSha512:
            case SigRsaPkcs1Sha512:
            case SigEcdsaSha512:
                hash = HashAlgorithmName.SHA512;
                return true;
            default:
                hash = default;
                return false;
        }
    }

    private static bool VerifySignatureBytes(X509Certificate2 cert, uint alg, HashAlgorithmName hash, byte[] data, byte[] sig)
    {
        try
        {
            switch (alg)
            {
                case SigRsaPssSha256:
                case SigRsaPssSha512:
                    using (var rsa = cert.GetRSAPublicKey())
                    {
                        return rsa is not null && rsa.VerifyData(data, sig, hash, RSASignaturePadding.Pss);
                    }
                case SigRsaPkcs1Sha256:
                case SigRsaPkcs1Sha512:
                    using (var rsa = cert.GetRSAPublicKey())
                    {
                        return rsa is not null && rsa.VerifyData(data, sig, hash, RSASignaturePadding.Pkcs1);
                    }
                case SigEcdsaSha256:
                case SigEcdsaSha512:
                    using (var ecdsa = cert.GetECDsaPublicKey())
                    {
                        return ecdsa is not null && ecdsa.VerifyData(data, sig, hash, DSASignatureFormat.Rfc3279DerSequence);
                    }
                default:
                    return false;
            }
        }
        catch (CryptographicException)
        {
            return false;
        }
    }

    internal static byte[] ComputeApkDigest(Stream stream, long blockStart, long cdOffset, long eocdOffset, byte[] patchedEocd, HashAlgorithmName hashAlg)
    {
        var chunkHashes = new List<byte[]>();
        var buffer = new byte[ChunkSize];
        HashStreamSection(stream, 0, blockStart, hashAlg, buffer, chunkHashes);
        HashStreamSection(stream, cdOffset, eocdOffset - cdOffset, hashAlg, buffer, chunkHashes);
        HashBytesSection(patchedEocd, hashAlg, chunkHashes);

        using var root = IncrementalHash.CreateHash(hashAlg);
        Span<byte> header = stackalloc byte[5];
        header[0] = 0x5A;
        BinaryPrimitives.WriteUInt32LittleEndian(header[1..], checked((uint)chunkHashes.Count));
        root.AppendData(header);
        foreach (var leaf in chunkHashes)
        {
            root.AppendData(leaf);
        }
        return root.GetHashAndReset();
    }

    private static void HashStreamSection(Stream stream, long offset, long length, HashAlgorithmName hashAlg, byte[] buffer, List<byte[]> chunkHashes)
    {
        stream.Position = offset;
        var remaining = length;
        while (remaining > 0)
        {
            var toRead = (int)Math.Min(ChunkSize, remaining);
            stream.ReadExactly(buffer.AsSpan(0, toRead));
            chunkHashes.Add(HashLeaf(buffer.AsSpan(0, toRead), hashAlg));
            remaining -= toRead;
        }
    }

    private static void HashBytesSection(ReadOnlySpan<byte> data, HashAlgorithmName hashAlg, List<byte[]> chunkHashes)
    {
        var pos = 0;
        while (pos < data.Length)
        {
            var len = Math.Min(ChunkSize, data.Length - pos);
            chunkHashes.Add(HashLeaf(data.Slice(pos, len), hashAlg));
            pos += len;
        }
    }

    private static byte[] HashLeaf(ReadOnlySpan<byte> chunk, HashAlgorithmName hashAlg)
    {
        using var hash = IncrementalHash.CreateHash(hashAlg);
        Span<byte> header = stackalloc byte[5];
        header[0] = 0xA5;
        BinaryPrimitives.WriteUInt32LittleEndian(header[1..], checked((uint)chunk.Length));
        hash.AppendData(header);
        hash.AppendData(chunk);
        return hash.GetHashAndReset();
    }

    private static ReadOnlySpan<byte> ReadSlice(ReadOnlySpan<byte> source, out ReadOnlySpan<byte> remainder)
    {
        if (source.Length < 4)
        {
            throw new InvalidDataException("Truncated APK signature structure.");
        }
        var len = BinaryPrimitives.ReadUInt32LittleEndian(source[..4]);
        if (len > (uint)(source.Length - 4))
        {
            throw new InvalidDataException("Invalid APK signature length prefix.");
        }
        remainder = source[(4 + (int)len)..];
        return source.Slice(4, (int)len);
    }
}
