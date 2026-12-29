using System.Buffers.Binary;
using System.IO.Compression;
using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Tsuzuki.Core.Extensions;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class ApkSignatureTests
{
    private const string IndexUrl = "https://example.org/repo/index.pb";
    private const string ApkUrl = "https://example.org/repo/ext.apk";

    private readonly string _root = Directory.CreateDirectory(Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"))).FullName;

    private static byte[] UnsignedApk(string entryContent = "hello-dex")
    {
        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, leaveOpen: true))
        {
            var entry = zip.CreateEntry("classes.dex");
            using var writer = new StreamWriter(entry.Open());
            writer.Write(entryContent);
        }
        return ms.ToArray();
    }

    private static (byte[] Apk, string Fingerprint) SignV2Rsa(byte[] unsignedZip, uint sigAlg = 0x0103)
    {
        using var rsa = RSA.Create(2048);
        var req = new CertificateRequest("CN=Test", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        using var cert = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddDays(365));
        var padding = sigAlg == 0x0101 ? RSASignaturePadding.Pss : RSASignaturePadding.Pkcs1;
        return BuildV2SignedApk(unsignedZip, cert, sigAlg, HashAlgorithmName.SHA256,
            data => rsa.SignData(data, HashAlgorithmName.SHA256, padding),
            rsa.ExportSubjectPublicKeyInfo());
    }

    private static (byte[] Apk, string Fingerprint) SignV2Ecdsa(byte[] unsignedZip)
    {
        using var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var req = new CertificateRequest("CN=TestEC", ecdsa, HashAlgorithmName.SHA256);
        using var cert = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddDays(365));
        return BuildV2SignedApk(unsignedZip, cert, 0x0201, HashAlgorithmName.SHA256,
            data => ecdsa.SignData(data, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence),
            ecdsa.ExportSubjectPublicKeyInfo());
    }

    private static (byte[] Apk, string Fingerprint) BuildV2SignedApk(
        byte[] unsignedZip,
        X509Certificate2 cert,
        uint sigAlg,
        HashAlgorithmName hashAlg,
        Func<byte[], byte[]> sign,
        byte[] spki)
    {
        var eocdOffset = unsignedZip.Length - 22;
        var cdOffset = (int)BinaryPrimitives.ReadUInt32LittleEndian(unsignedZip.AsSpan(eocdOffset + 16, 4));
        var beforeCd = unsignedZip.AsSpan(0, cdOffset).ToArray();
        var cd = unsignedZip.AsSpan(cdOffset, eocdOffset - cdOffset).ToArray();
        var eocd = unsignedZip.AsSpan(eocdOffset).ToArray();

        using var pre = new MemoryStream();
        pre.Write(beforeCd);
        pre.Write(cd);
        var patchedEocdForDigest = (byte[])eocd.Clone();
        BinaryPrimitives.WriteUInt32LittleEndian(patchedEocdForDigest.AsSpan(16, 4), (uint)cdOffset);
        pre.Position = 0;
        var digest = ApkSignatureVerifier.ComputeApkDigest(pre, cdOffset, cdOffset, cdOffset + cd.Length, patchedEocdForDigest, hashAlg);

        var digests = LengthPrefix(LengthPrefix(Concat(UInt32(sigAlg), LengthPrefix(digest))));
        var certs = LengthPrefix(LengthPrefix(cert.RawData));
        var attributes = LengthPrefix([]);
        var signedData = Concat(digests, certs, attributes);
        var sigBytes = sign(signedData);
        var signatures = LengthPrefix(LengthPrefix(Concat(UInt32(sigAlg), LengthPrefix(sigBytes))));
        var signer = Concat(LengthPrefix(signedData), signatures, LengthPrefix(spki));
        var v2Value = LengthPrefix(LengthPrefix(signer));
        var sigBlock = BuildBlockWithValue(0x7109871A, v2Value);

        var finalEocd = (byte[])eocd.Clone();
        BinaryPrimitives.WriteUInt32LittleEndian(finalEocd.AsSpan(16, 4), (uint)(cdOffset + sigBlock.Length));
        var signedApk = Concat(beforeCd, sigBlock, cd, finalEocd);
        var fingerprint = Convert.ToHexStringLower(SHA256.HashData(cert.RawData));
        return (signedApk, fingerprint);
    }

    private static byte[] BuildBlockWithValue(uint id, byte[] value)
    {
        var pair = Concat(UInt64((ulong)(value.Length + 4)), UInt32(id), value);
        var sizeOfBlock = (ulong)(pair.Length + 24);
        var magic = "APK Sig Block 42"u8.ToArray();
        return Concat(UInt64(sizeOfBlock), pair, UInt64(sizeOfBlock), magic);
    }

    private static byte[] LengthPrefix(byte[] data) => Concat(UInt32((uint)data.Length), data);
    private static byte[] UInt32(uint v)
    {
        var b = new byte[4];
        BinaryPrimitives.WriteUInt32LittleEndian(b, v);
        return b;
    }

    private static byte[] UInt64(ulong v)
    {
        var b = new byte[8];
        BinaryPrimitives.WriteUInt64LittleEndian(b, v);
        return b;
    }

    private static byte[] Concat(params byte[][] arrays)
    {
        var total = arrays.Sum(a => a.Length);
        var outBytes = new byte[total];
        var pos = 0;
        foreach (var a in arrays)
        {
            Buffer.BlockCopy(a, 0, outBytes, pos, a.Length);
            pos += a.Length;
        }
        return outBytes;
    }

    private ExtensionManager CreateManager(Dictionary<string, byte[]> files)
    {
        var (db, _) = TestLib.NewLibrary();
        var client = new HttpClient(new FakeBytesHandler(files));
        return new ExtensionManager(_root, client, db, new NoSources(), Path.Combine(_root, "missing-host.jar"));
    }

    private sealed class NoSources : IExtensionSourceSink
    {
        public bool IsNative(long sourceId) => false;
        public void Register(Tsuzuki.Core.Sources.ISource source) { }
        public void Unregister(long sourceId) { }
    }

    private sealed class FakeBytesHandler(Dictionary<string, byte[]> files) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            files.TryGetValue(request.RequestUri!.ToString(), out var bytes)
                ? Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(bytes) })
                : Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound));
    }

    [Fact]
    public void Valid_v2_rsa_and_ecdsa_signatures_pass_verification()
    {
        var (rsaApk, rsaKey) = SignV2Rsa(UnsignedApk(), 0x0103);
        var (pssApk, pssKey) = SignV2Rsa(UnsignedApk(), 0x0101);
        var (ecApk, ecKey) = SignV2Ecdsa(UnsignedApk());

        var rsaPath = Path.Combine(_root, "rsa.apk");
        var pssPath = Path.Combine(_root, "pss.apk");
        var ecPath = Path.Combine(_root, "ec.apk");
        File.WriteAllBytes(rsaPath, rsaApk);
        File.WriteAllBytes(pssPath, pssApk);
        File.WriteAllBytes(ecPath, ecApk);

        Assert.Equal(rsaKey, ApkSignatureVerifier.VerifySignedApk(rsaPath, rsaKey));
        Assert.Equal(pssKey, ApkSignatureVerifier.VerifySignedApk(pssPath, pssKey));
        Assert.Equal(ecKey, ApkSignatureVerifier.VerifySignedApk(ecPath, ecKey));
    }

    [Fact]
    public void Tampered_apk_fails_verification_even_with_matching_key()
    {
        var (apk, key) = SignV2Rsa(UnsignedApk());
        apk[0] ^= 0xFF;
        var path = Path.Combine(_root, "tampered.apk");
        File.WriteAllBytes(path, apk);

        Assert.Throws<InvalidDataException>(() => ApkSignatureVerifier.VerifySignedApk(path, key));
    }

    [Fact]
    public async Task Mismatched_and_unsigned_apks_are_rejected_before_runtime_or_host_runs()
    {
        var (apk, actualKey) = SignV2Rsa(UnsignedApk());
        var wrongKey = new string('0', 64);
        var unsigned = UnsignedApk();
        var ct = TestContext.Current.CancellationToken;
        await using var manager = CreateManager(new Dictionary<string, byte[]>
        {
            [ApkUrl] = apk,
            ["https://example.org/repo/unsigned.apk"] = unsigned,
        });
        var store = new ExtensionStore(IndexUrl, "SignedStore", "S", wrongKey);
        var ext = new StoreExtension("Test", "eu.test.ext", ApkUrl, null, "1.6", 1, "1.6.1", ContentWarning.Safe, []);
        var unsignedExt = ext with { ApkUrl = "https://example.org/repo/unsigned.apk" };

        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store, ext, null, ct));
        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store with { SigningKey = actualKey }, unsignedExt, null, ct));
        Assert.False(Directory.Exists(Path.Combine(_root, "extensions", "apks")) && Directory.EnumerateFiles(Path.Combine(_root, "extensions", "apks")).Any());
    }

    [Fact]
    public async Task Path_traversal_package_names_are_rejected_before_downloading()
    {
        var ct = TestContext.Current.CancellationToken;
        await using var manager = CreateManager(new Dictionary<string, byte[]>());
        var store = new ExtensionStore(IndexUrl, "SignedStore", "S", null);
        var bad = new StoreExtension("Bad", "../evil", ApkUrl, null, "1.6", 1, "1.6.1", ContentWarning.Safe, []);

        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store, bad, null, ct));
        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store, bad with { Package = "a/b" }, null, ct));
    }

    [Fact]
    public async Task A_legacy_store_cannot_install_unsigned_code()
    {
        var ct = TestContext.Current.CancellationToken;
        await using var manager = CreateManager(new Dictionary<string, byte[]>
        {
            [ApkUrl] = UnsignedApk(),
        });
        var store = new ExtensionStore(IndexUrl, "LegacyStore", "L", null);
        var ext = new StoreExtension("Legacy", "eu.legacy.ext", ApkUrl, null, "1.6", 1, "1.6.1", ContentWarning.Safe, []);

        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store, ext, null, ct));
        Assert.Empty(Directory.GetFiles(Path.Combine(_root, "extensions", "apks")));
    }

    private string LegacyInstall(byte[] apk)
    {
        var root = Path.Combine(_root, "extensions");
        Directory.CreateDirectory(Path.Combine(root, "apks"));
        File.WriteAllText(Path.Combine(root, "installed.json"), """
            [{"Package":"eu.test.ext","Name":"Test","VersionName":"1.6.1","VersionCode":1,
              "StoreUrl":"https://example.org/repo/index.pb","ApkFile":"eu.test.ext-1.apk","Warning":"Safe","Sources":[]}]
            """);
        var path = Path.Combine(root, "apks", "eu.test.ext-1.apk");
        File.WriteAllBytes(path, apk);
        return path;
    }

    [Fact]
    public async Task An_unsigned_old_install_is_not_loaded_even_after_removing_its_store()
    {
        var path = LegacyInstall(UnsignedApk());
        await using var manager = CreateManager([]);
        await Assert.ThrowsAsync<InvalidDataException>(() => manager.CallSourceAsync("eu.test.ext", "popular", new(), TestContext.Current.CancellationToken));
        Assert.True(File.Exists(path));
        Assert.Single(manager.Installed);
    }

    [Fact]
    public async Task A_store_without_a_key_cannot_replace_an_installed_extension_with_another_signer()
    {
        var old = SignV2Ecdsa(UnsignedApk());
        var path = LegacyInstall(old.Apk);
        await using var manager = CreateManager(new() { [ApkUrl] = SignV2Ecdsa(UnsignedApk()).Apk });
        var store = new ExtensionStore(IndexUrl, "Store", null, null);
        var ext = new StoreExtension("Test", "eu.test.ext", ApkUrl, null, "1.6", 2, "1.6.2", ContentWarning.Safe, []);

        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(store, ext, null, TestContext.Current.CancellationToken));
        Assert.Equal(old.Apk, File.ReadAllBytes(path));
    }

    [Fact]
    public async Task An_old_signed_install_gets_a_persistent_pin_even_without_its_store()
    {
        var old = SignV2Ecdsa(UnsignedApk());
        var path = LegacyInstall(old.Apk);
        await using (var manager = CreateManager([]))
        {
            await Assert.ThrowsAsync<HttpRequestException>(() => manager.CallSourceAsync("eu.test.ext", "popular", new(), TestContext.Current.CancellationToken));
        }
        File.WriteAllBytes(path, SignV2Ecdsa(UnsignedApk()).Apk);
        await using var reopened = CreateManager([]);
        await Assert.ThrowsAsync<InvalidDataException>(() => reopened.CallSourceAsync("eu.test.ext", "popular", new(), TestContext.Current.CancellationToken));
    }

    [Fact]
    public async Task A_keyless_store_still_accepts_a_valid_signed_apk_over_https()
    {
        var (apk, _) = SignV2Ecdsa(UnsignedApk());
        await using var manager = CreateManager(new() { [ApkUrl] = apk });
        var store = new ExtensionStore(IndexUrl, "Store", null, null);
        var ext = new StoreExtension("Test", "eu.test.ext", ApkUrl, null, "1.6", 1, "1.6.1", ContentWarning.Safe, []);
        var error = await Assert.ThrowsAsync<HttpRequestException>(() => manager.InstallAsync(store, ext, null, TestContext.Current.CancellationToken));
        Assert.Equal(HttpStatusCode.NotFound, error.StatusCode);
    }

    [Fact]
    public async Task A_cleartext_apk_url_is_rejected_even_for_a_signed_apk()
    {
        const string url = "http://example.org/a.apk";
        var (apk, key) = SignV2Ecdsa(UnsignedApk());
        await using var manager = CreateManager(new() { [url] = apk });
        var ext = new StoreExtension("Test", "eu.test.ext", url, null, "1.6", 1, "1.6.1", ContentWarning.Safe, []);
        await Assert.ThrowsAsync<InvalidDataException>(() => manager.InstallAsync(new(IndexUrl, "Store", null, key), ext, null, TestContext.Current.CancellationToken));
    }
}
