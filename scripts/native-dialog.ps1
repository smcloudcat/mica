param(
  [Parameter(Mandatory=$true)][int]$OwnerPid,
  [Parameter(Mandatory=$true)][string]$File,
  [ValidateSet('open','save','cancel')][string]$Mode = 'open'
)
$ErrorActionPreference = 'Stop'

# Drives only a standard Win32 common file dialog (#32770) owned by $OwnerPid.
# Sends no global keyboard or mouse events, so it does not steal the user's cursor.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class MicaCommonDialog {
  [DllImport("user32.dll")] public static extern IntPtr GetDlgItem(IntPtr h, int id);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsWindowEnabled(IntPtr h);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h, System.Text.StringBuilder text, int max);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern IntPtr SendMessage(IntPtr h, uint msg, IntPtr wp, string text);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern IntPtr SendMessage(IntPtr h, uint msg, IntPtr wp, System.Text.StringBuilder text);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint msg, IntPtr wp, IntPtr lp);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string title);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr handle, out uint pid);
  public static string ClassName(IntPtr h) {
    var name = new System.Text.StringBuilder(128);
    GetClassName(h, name, name.Capacity);
    return name.ToString();
  }
  public static IntPtr FileEdit(IntPtr dialog) {
    var box = GetDlgItem(dialog, 1148);
    if (ClassName(box) == "ComboBoxEx32") box = FindWindowEx(box, IntPtr.Zero, "ComboBox", null);
    if (ClassName(box) == "ComboBox") box = FindWindowEx(box, IntPtr.Zero, "Edit", null);
    return ClassName(box) == "Edit" && IsWindowVisible(box) && IsWindowEnabled(box) ? box : IntPtr.Zero;
  }
  public static bool FileMatches(IntPtr dialog, uint owner, string file, bool set) {
    uint pid;
    var edit = FileEdit(dialog);
    if (edit == IntPtr.Zero || GetWindowThreadProcessId(edit, out pid) == 0 || pid != owner) return false;
    if (set) SendMessage(edit, 0x000c, IntPtr.Zero, file);
    var value = new System.Text.StringBuilder(file.Length + 2);
    SendMessage(edit, 0x000d, (IntPtr)value.Capacity, value);
    return value.ToString() == file;
  }
  public static bool ClickButton(IntPtr dialog, uint owner, int id) {
    uint pid;
    var button = GetDlgItem(dialog, id);
    return ClassName(button) == "Button" && GetWindowThreadProcessId(button, out pid) != 0 && pid == owner &&
      IsWindowVisible(button) && IsWindowEnabled(button) && PostMessage(button, 0x00f5, IntPtr.Zero, IntPtr.Zero);
  }
  public static System.Collections.Generic.List<IntPtr> LocateAll(uint owner) {
    var found = new System.Collections.Generic.List<IntPtr>();
    uint pid; var h = IntPtr.Zero;
    while ((h = FindWindowEx(IntPtr.Zero, h, "#32770", null)) != IntPtr.Zero) {
      GetWindowThreadProcessId(h, out pid);
      if (pid == owner) found.Add(h);
    }
    return found;
  }
}
'@

$h = [IntPtr]::Zero
for ($i = 0; $i -lt 60; $i++) {
  foreach ($candidate in [MicaCommonDialog]::LocateAll([uint32]$OwnerPid)) {
    if ([MicaCommonDialog]::FileEdit($candidate) -ne [IntPtr]::Zero) {
      $h = $candidate
      break
    }
  }
  if ($h -ne [IntPtr]::Zero) { break }
  Start-Sleep -Milliseconds 200
}
if ($h -eq [IntPtr]::Zero) { throw "Common file dialog not found for PID $OwnerPid" }

if ($Mode -eq 'cancel') {
  if (![MicaCommonDialog]::ClickButton($h, $OwnerPid, 2)) { throw 'Cannot cancel file dialog' }
} else {
  # The dialog host appears before the editable child is ready. Never send text
  # to the container itself: it can be a shell control instead of an Edit HWND.
  for ($attempt = 0; $attempt -lt 12; $attempt++) {
    $filled = [MicaCommonDialog]::FileMatches($h, $OwnerPid, $File, $true)
    Start-Sleep -Milliseconds 350
    if ($filled -and [MicaCommonDialog]::FileMatches($h, $OwnerPid, $File, $false) -and [MicaCommonDialog]::ClickButton($h, $OwnerPid, 1)) { return }
  }
  throw 'File name or confirmation button could not be verified'
}
