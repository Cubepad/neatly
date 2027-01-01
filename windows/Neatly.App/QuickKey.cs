using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;

namespace NeatlyApp;

/// <summary>A keyboard shortcut that works in every app, for as long as the window it belongs to is open.</summary>
internal static unsafe partial class QuickKey
{
    internal static readonly (string Name, uint Modifiers, uint Key)[] Choices = [("Ctrl + Alt + N", 1 | 2, 'N'), ("Win + Alt + N", 1 | 8, 'N'), ("Ctrl + Alt + Space", 1 | 2, 0x20)];

    private const int Id = 1;
    internal const uint HotKey = 0x0312;
    private static Action? _pressed;

    /// <summary>Uses one of the <see cref="Choices"/>, or none. False if another app has it.</summary>
    internal static bool Set(nint window, int? choice, Action pressed)
    {
        UnregisterHotKey(window, Id);
        _pressed = pressed;
        if (choice is not { } c) return true;
        SetWindowSubclass(window, &OnMessage, Id, 0);
        return RegisterHotKey(window, Id, Choices[c].Modifiers | 0x4000 /* not again while it's held */, Choices[c].Key) != 0;
    }

    /// <summary>Ctrl+Alt is the same as AltGr, which types a letter with N in some languages, such as Polish. There, that isn't the shortcut to start with.</summary>
    internal static int Usual
    {
        get
        {
            var layouts = new nint[32];
            int count; fixed (nint* l = layouts) count = GetKeyboardLayoutList(layouts.Length, l);
            var keys = stackalloc byte[256]; var typed = stackalloc char[8];
            (keys[0x10 + 1], keys[0x10 + 2], keys[0xA2], keys[0xA5]) = (0x80, 0x80, 0x80, 0x80);
            for (var i = 0; i < count; i++)
                if (ToUnicodeEx('N', MapVirtualKeyExW('N', 0, layouts[i]), keys, typed, 8, 4, layouts[i]) is not 0 and var n && (n < 0 || !char.IsControl(typed[0]))) return 1;
            return 0;
        }
    }

    [UnmanagedCallersOnly(CallConvs = [typeof(CallConvStdcall)])]
    private static nint OnMessage(nint window, uint message, nint w, nint l, nuint id, nuint data)
    {
        if (message == HotKey && w == Id) { try { _pressed?.Invoke(); } catch (Exception e) when (MainWindow.IsStorageError(e)) { } return 0; }
        return DefSubclassProc(window, message, w, l);
    }

    [DllImport("user32.dll")] private static extern int RegisterHotKey(nint window, int id, uint modifiers, uint key);
    [DllImport("user32.dll")] private static extern int UnregisterHotKey(nint window, int id);
    [DllImport("user32.dll")] private static extern int GetKeyboardLayoutList(int size, nint* list);
    [DllImport("user32.dll")] private static extern uint MapVirtualKeyExW(uint code, uint type, nint layout);
    [DllImport("user32.dll")] private static extern int ToUnicodeEx(uint key, uint scan, byte* state, char* text, int size, uint flags, nint layout);
    [DllImport("comctl32.dll")] private static extern int SetWindowSubclass(nint window, delegate* unmanaged[Stdcall]<nint, uint, nint, nint, nuint, nuint, nint> procedure, nuint id, nuint data);
    [DllImport("comctl32.dll")] private static extern nint DefSubclassProc(nint window, uint message, nint w, nint l);
}
