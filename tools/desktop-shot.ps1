# Desktop screenshot helper (DPI-aware).
#
# Why DPI-aware is mandatory: at 125% scaling a DPI-unaware process gets
# virtualized GetWindowRect coordinates, so the bitmap only covers the
# top-left part of the real window and the shot looks like "buttons missing,
# sidebar cut" -- that is the screenshot tool's fault, not the UI's.
# (See docs/specs/pitfalls.md, "Windows screenshots must be DPI-aware".)
#
# Usage:
#   powershell -File tools/desktop-shot.ps1 -Out shot.png
#   powershell -File tools/desktop-shot.ps1 -Out shot.png -Mode screen
#
# -Mode window: PrintWindow on the main window (fast, not occluded by others).
# -Mode screen: CopyFromScreen over the window rect (captures popups like
#               DropdownMenu, but other foreground windows can cover it).
param(
    [string]$Out = "desktop-shot.png",
    [string]$ProcessName = "InkFlow Flow",
    [ValidateSet("window", "screen")]
    [string]$Mode = "window"
)

Add-Type -AssemblyName System.Drawing
Add-Type @"
using System;
using System.Runtime.InteropServices;
public class NativeShot {
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdcBlt, uint nFlags);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
}
"@

# Must run before any window-coordinate query.
[NativeShot]::SetProcessDPIAware() | Out-Null

$proc = Get-Process -Name $ProcessName -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne 0 } |
    Select-Object -First 1
if (-not $proc) {
    Write-Error "No running $ProcessName with a window. Start the desktop app first."
    exit 2
}
$hwnd = $proc.MainWindowHandle

$rect = New-Object NativeShot+RECT
[NativeShot]::GetWindowRect($hwnd, [ref]$rect) | Out-Null
$w = $rect.Right - $rect.Left
$h = $rect.Bottom - $rect.Top
if ($w -le 0 -or $h -le 0) {
    Write-Error "Invalid window rect: ${w}x${h}"
    exit 3
}

# Make the window visible on top WITHOUT stealing keyboard focus:
# HWND_TOPMOST + SWP_NOACTIVATE. Occluded windows are not repainted by DWM,
# so a capture without this returns a stale frame.
# SWP_NOSIZE(1) | SWP_NOMOVE(2) | SWP_NOACTIVATE(0x10) = 0x13
# SW_RESTORE also un-maximizes a maximized window, so only restore when minimized.
if ([NativeShot]::IsIconic($hwnd)) { [NativeShot]::ShowWindow($hwnd, 9) | Out-Null }
[NativeShot]::SetWindowPos($hwnd, [IntPtr](-1), 0, 0, 0, 0, 0x13) | Out-Null
Start-Sleep -Milliseconds 700

$bmp = New-Object System.Drawing.Bitmap $w, $h
$g = [System.Drawing.Graphics]::FromImage($bmp)

if ($Mode -eq "screen") {
    $g.CopyFromScreen($rect.Left, $rect.Top, 0, 0, (New-Object System.Drawing.Size $w, $h))
} else {
    $hdc = $g.GetHdc()
    # PW_RENDERFULLCONTENT = 2: also capture content drawn via DirectComposition.
    [NativeShot]::PrintWindow($hwnd, $hdc, 2) | Out-Null
    $g.ReleaseHdc($hdc)
}
$g.Dispose()

$path = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path (Get-Location) $Out }
$bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()

# Drop the temporary topmost flag.
[NativeShot]::SetWindowPos($hwnd, [IntPtr](-2), 0, 0, 0, 0, 0x13) | Out-Null
Write-Output "saved $path (${w}x${h}, mode=$Mode)"
