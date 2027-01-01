using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Security.Cryptography;
using System.Text;
using Neatly.Core;
using Windows.Security.Credentials;
using Windows.Security.Cryptography.Core;

namespace NeatlyApp;

internal enum HelloAnswer { Yes, No, NotSetUp, Gone, Broken }

/// <summary>
/// Asks Windows Hello for the secret that opens locked notes. Windows keeps a key of its own, usually in the PC's security
/// chip, that only signs something after seeing your face, fingerprint or PIN. The same words always get the same
/// signature, so that's the secret: nothing Neatly stores is enough to open the notes without it.
/// </summary>
internal static class Hello
{
    private static readonly byte[] Words = Encoding.UTF8.GetBytes("Neatly locked notes, version 1. Signing this opens them.");

    /// <summary>The checks answer here instead of a person.</summary>
    internal static Func<bool, (HelloAnswer, byte[]?)>? Pretend { get; set; }

    /// <param name="afresh">Make a new key, in place of any there was.</param>
    internal static async Task<(HelloAnswer Answer, byte[]? Secret)> Ask(string folder, bool afresh)
    {
        if (Pretend != null) { await Task.Yield(); return Pretend(afresh); }
        // Notes opened with --data have a key of their own.
        var name = "Neatly locked notes" + (folder.Equals(Program.UsualFolder, StringComparison.OrdinalIgnoreCase) ? "" : " " + Program.KeyOf(folder)[..16]);
        try
        {
            if (!await KeyCredentialManager.IsSupportedAsync()) return (HelloAnswer.NotSetUp, null);
            using var done = new CancellationTokenSource();
            _ = BringForward(done.Token);
            try
            {
                var found = afresh ? await KeyCredentialManager.RequestCreateAsync(name, KeyCredentialCreationOption.ReplaceExisting) : await KeyCredentialManager.OpenAsync(name);
                if (found.Status != KeyCredentialStatus.Success) return (Meaning(found.Status), null);
                var signed = await found.Credential.RequestSignAsync(Words.AsBuffer());
                if (signed.Status != KeyCredentialStatus.Success) return (Meaning(signed.Status), null);
                var secret = signed.Result.ToArray();
                // Only this kind of signature is the same every time. With any other, the notes would never open again.
                using var rsa = RSA.Create();
                rsa.ImportSubjectPublicKeyInfo(found.Credential.RetrievePublicKey(CryptographicPublicKeyBlobType.X509SubjectPublicKeyInfo).ToArray(), out _);
                return rsa.VerifyData(Words, secret, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1) ? (HelloAnswer.Yes, secret) : (HelloAnswer.Broken, null);
            }
            finally { done.Cancel(); }
        }
        catch (Exception e) when (e is COMException or CryptographicException or UnauthorizedAccessException or InvalidOperationException) { return (HelloAnswer.Broken, null); }
    }

    private static HelloAnswer Meaning(KeyCredentialStatus s) => s switch
    {
        KeyCredentialStatus.UserCanceled or KeyCredentialStatus.UserPrefersPassword => HelloAnswer.No,
        KeyCredentialStatus.NotFound => HelloAnswer.Gone,
        _ => HelloAnswer.Broken,
    };

    /// <summary>For apps like this one, Windows can open its question behind the window that asked.</summary>
    private static async Task BringForward(CancellationToken done)
    {
        for (var i = 0; i < 40 && !done.IsCancellationRequested; i++)
        {
            await Task.Delay(100, CancellationToken.None);
            if (FindWindowW("Credential Dialog Xaml Host", null) is not 0 and var window) { _ = SetForegroundWindow(window); return; }
        }
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern nint FindWindowW(string kind, string? title);
    [DllImport("user32.dll")] private static extern int SetForegroundWindow(nint window);
}

/// <summary>Says when the PC is locked or goes to sleep.</summary>
internal static unsafe class PcLock
{
    private const int Id = 2;
    internal const uint SessionChange = 0x02B1, Power = 0x0218;
    internal const int Locked = 7, Sleeping = 4;
    private static Action? _locked;

    internal static void Watch(nint window, Action locked)
    {
        _locked = locked;
        SetWindowSubclass(window, &OnMessage, Id, 0);
        _ = WTSRegisterSessionNotification(window, 0);
    }

    internal static void Stop(nint window) { _ = WTSUnRegisterSessionNotification(window); _locked = null; }

    [UnmanagedCallersOnly(CallConvs = [typeof(CallConvStdcall)])]
    private static nint OnMessage(nint window, uint message, nint w, nint l, nuint id, nuint data)
    {
        if (message == SessionChange && w == Locked || message == Power && w == Sleeping) try { _locked?.Invoke(); } catch (Exception e) when (MainWindow.IsStorageError(e)) { }
        return DefSubclassProc(window, message, w, l);
    }

    /// <summary>How long it's been since anyone touched the keyboard or mouse.</summary>
    internal static TimeSpan Idle
    {
        get
        {
            var last = new LastInput { Size = 8 };
            return GetLastInputInfo(ref last) != 0 ? TimeSpan.FromMilliseconds(unchecked((uint)Environment.TickCount - last.Time)) : TimeSpan.Zero;
        }
    }

    /// <summary>Keeps a window out of screenshots, recordings and shared screens.</summary>
    internal static void Hide(nint window, bool hidden) => _ = SetWindowDisplayAffinity(window, hidden ? 0x11u : 0);

    private struct LastInput { public uint Size, Time; }
    [DllImport("user32.dll")] private static extern int GetLastInputInfo(ref LastInput last);
    [DllImport("user32.dll")] private static extern int SetWindowDisplayAffinity(nint window, uint how);
    [DllImport("wtsapi32.dll")] private static extern int WTSRegisterSessionNotification(nint window, uint which);
    [DllImport("wtsapi32.dll")] private static extern int WTSUnRegisterSessionNotification(nint window);
    [DllImport("comctl32.dll")] private static extern int SetWindowSubclass(nint window, delegate* unmanaged[Stdcall]<nint, uint, nint, nint, nuint, nuint, nint> procedure, nuint id, nuint data);
    [DllImport("comctl32.dll")] private static extern nint DefSubclassProc(nint window, uint message, nint w, nint l);
}
