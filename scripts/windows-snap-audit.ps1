param(
  [Parameter(Mandatory=$true)][int]$OwnerPid,
  [Parameter(Mandatory=$true)][long]$Window,
  [ValidateSet('left','right','probe','dragleft','dragright')][string]$Action = 'probe'
)
$ErrorActionPreference = 'Stop'

# Only sends Win+Arrow or titlebar drag input to the verified test HWND. Aborts if focus cannot be proven.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class MicaSnapNative {
  [StructLayout(LayoutKind.Sequential)] public struct Rect { public int L, T, R, B; public int[] Arr() { return new[] { L, T, R, B }; } }
  [StructLayout(LayoutKind.Sequential)] public struct Point { public int X, Y; }
  [StructLayout(LayoutKind.Sequential, Size = 40)] struct KeyInput { public int Kind, Pad; public ushort Key, Scan; public uint Flags, Time; public IntPtr Info; }
  [StructLayout(LayoutKind.Sequential, Size = 40)] struct MouseInput { public int Kind, Pad, X, Y, Data, Flags, Time; public IntPtr Info; }

  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr ctx);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out Rect r);
  [DllImport("user32.dll")] static extern bool GetClientRect(IntPtr h, out Rect r);
  [DllImport("user32.dll")] static extern bool ClientToScreen(IntPtr h, ref Point p);
  [DllImport("user32.dll")] static extern int GetSystemMetrics(int index);
  [DllImport("user32.dll")] static extern uint GetDpiForWindow(IntPtr h);
  [DllImport("user32.dll")] static extern bool SystemParametersInfo(uint action, uint param, out Rect r, uint winIni);
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] static extern short GetAsyncKeyState(int key);
  [DllImport("user32.dll")] static extern uint SendInput(uint count, KeyInput[] inputs, int size);
  [DllImport("user32.dll")] static extern uint SendInput(uint count, MouseInput[] inputs, int size);
  [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(Point p);
  [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr h, uint flags);
  [DllImport("user32.dll")] static extern bool GetCursorPos(out Point p);
  [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr h, uint msg, IntPtr wp, IntPtr lp);
  [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, uint attr, out Rect r, int size);

  static void VerifyOwner(IntPtr h, uint owner) {
    uint pid;
    if (owner == 0 || GetWindowThreadProcessId(h, out pid) == 0 || pid != owner)
      throw new Exception("Refusing to control an HWND owned by another process.");
  }

  static MouseInput Move(Point p, int flags) {
    return new MouseInput { X = (int)((p.X + 0.5) * 65536 / GetSystemMetrics(0)), Y = (int)((p.Y + 0.5) * 65536 / GetSystemMetrics(1)), Flags = 0x8001 | flags };
  }

  static void EnsureForeground(IntPtr h) {
    if (GetForegroundWindow() == h) return;
    SetForegroundWindow(h);
    System.Threading.Thread.Sleep(150);
    if (GetForegroundWindow() == h) return;

    Point old;
    Rect client;
    var p = new Point();
    if (!GetCursorPos(out old) || !GetClientRect(h, out client) || !ClientToScreen(h, ref p)) throw new Exception("Missing client metrics.");
    p.X += (int)(client.R * 0.62);
    p.Y += (int)(client.B * 0.13);
    if (GetAncestor(WindowFromPoint(p), 2) != h) throw new Exception("Test window is covered by another window.");
    var click = new[] { Move(p, 2), Move(p, 4), Move(old, 0) };
    if (SendInput(3, click, 40) != 3) throw new Exception("Focus click failed.");
    System.Threading.Thread.Sleep(200);
  }

  static void DragTitlebar(IntPtr h, bool left) {
    Point old;
    Rect client;
    var start = new Point();
    if (!GetCursorPos(out old) || !GetClientRect(h, out client) || !ClientToScreen(h, ref start)) throw new Exception("Missing titlebar metrics.");
    start.X += (int)(client.R * 0.62);
    start.Y += (int)Math.Round(client.B * 6.5 / 585.0);
    if (GetAncestor(WindowFromPoint(start), 2) != h) throw new Exception("Titlebar point is covered.");
    int hit = SendMessage(h, 0x84, IntPtr.Zero, (IntPtr)((start.Y << 16) | start.X)).ToInt32();
    if (hit != 2) throw new Exception("Point is not HTCAPTION: " + hit);
    var end = new Point { X = left ? 0 : GetSystemMetrics(0) - 1, Y = 310 };
    if (GetForegroundWindow() != h || SendInput(1, new[] { Move(start, 2) }, 40) != 1) throw new Exception("Mouse down failed on inactive window.");
    try {
      for (int i = 1; i <= 32; i++) {
        System.Threading.Thread.Sleep(14);
        var p = new Point { X = start.X + (end.X - start.X) * i / 32, Y = start.Y + (end.Y - start.Y) * i / 32 };
        if (SendInput(1, new[] { Move(p, 0) }, 40) != 1) throw new Exception("Drag move failed.");
      }
      System.Threading.Thread.Sleep(360);
    } finally {
      SendInput(1, new[] { Move(end, 4) }, 40);
    }
    System.Threading.Thread.Sleep(260);
    SendInput(1, new[] { Move(old, 0) }, 40);
  }

  public static void Act(IntPtr h, uint owner, string action) {
    VerifyOwner(h, owner);
    if (action == "probe") return;
    EnsureForeground(h);
    foreach (int key in new[] { 1, 2, 16, 17, 18, 0x5B, 0x5C, 0x25, 0x27 })
      if (GetAsyncKeyState(key) < 0) throw new Exception("Physical input is currently held by the user; aborting.");
    if (action.StartsWith("drag")) {
      DragTitlebar(h, action == "dragleft");
      return;
    }
    ushort arrow = (ushort)(action == "left" ? 0x25 : 0x27);
    var keys = new[] {
      new KeyInput { Kind = 1, Key = 0x5B, Flags = 1 },
      new KeyInput { Kind = 1, Key = arrow, Flags = 1 },
      new KeyInput { Kind = 1, Key = arrow, Flags = 3 },
      new KeyInput { Kind = 1, Key = 0x5B, Flags = 3 }
    };
    if (IntPtr.Size != 8 || GetForegroundWindow() != h) throw new Exception("Test app is not foreground.");
    if (SendInput(4, keys, 40) != 4) throw new Exception("Snap input failed.");
  }

  public static object Probe(IntPtr h, uint owner) {
    VerifyOwner(h, owner);
    Rect outer, client, frame, area;
    var origin = new Point();
    if (!GetWindowRect(h, out outer) || !GetClientRect(h, out client) || !ClientToScreen(h, ref origin)
      || DwmGetWindowAttribute(h, 9, out frame, 16) != 0 || !SystemParametersInfo(48, 0, out area, 0))
      throw new Exception("Failed to read window bounds.");
    return new {
      dpi = GetDpiForWindow(h),
      screen = new[] { GetSystemMetrics(0), GetSystemMetrics(1) },
      area = area.Arr(),
      outer = outer.Arr(),
      frame = frame.Arr(),
      client = new[] { origin.X, origin.Y, origin.X + client.R, origin.Y + client.B },
      front = GetForegroundWindow() == h
    };
  }
}
'@

$previous = [MicaSnapNative]::SetThreadDpiAwarenessContext([IntPtr](-4))
try {
  [MicaSnapNative]::Act([IntPtr]$Window, [uint32]$OwnerPid, $Action)
  if ($Action -ne 'probe') { Start-Sleep -Milliseconds 920 }
  [MicaSnapNative]::Probe([IntPtr]$Window, [uint32]$OwnerPid) | ConvertTo-Json -Depth 3 -Compress
} finally {
  [void][MicaSnapNative]::SetThreadDpiAwarenessContext($previous)
}
