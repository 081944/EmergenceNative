# Emergence Native copy (2026-12-24) of the owner's AlbionNative tools/pc_audio_session.ps1, unchanged below this
# note; used by tools/gow3-diag/pc.py launch. Same owner, same rule: no game sound through the PC.
# The Windows side of "PC runs are muted" (pc_rig.py launch calls it; 2026-12-24: the owner heard Fable III on
# the PC although the game had --apu.mute=true, so the runtime's own mute is no longer the only guard).
# Mutes every audio session owned by one process, on EVERY active output device (not only the default one),
# and reads the mute back. Changes nothing else: no device, no system volume, no other program's session.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\pc_audio_session.ps1 -ProcessId <pid> -Mode mute [-Seconds 30]
#       waits up to -Seconds for the process to open its audio, mutes it, checks; exit 0 = every session of the
#       process reads muted; 2 = it never opened audio in that time; 3 = a session would not read muted;
#       4 = the process ended first.
#   ... -Mode check     reads only: exit 0 when the process has sessions and all read muted, else 3 (none: 2).
#   ... -Mode guard     until the process ends: every second, mutes any of its sessions that reads unmuted
#       (a session made later, e.g. after the output was opened again) and logs that to -Log.
#   ... -Mode list      reads only: every session's owner pid on every active output, for diagnosis.
#   Always with powershell.exe -MTA (refused otherwise, see below).
param([Parameter(Mandatory = $true)][int]$ProcessId, [ValidateSet('mute', 'check', 'guard', 'list')][string]$Mode = 'mute',
      [int]$Seconds = 30, [string]$Log = '')

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

namespace AnMute {
  [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumerator {}

  [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDeviceEnumerator {
    int EnumAudioEndpoints(int dataFlow, int stateMask, out IMMDeviceCollection devices);
  }

  [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDeviceCollection {
    int GetCount(out uint count);
    int Item(uint index, out IMMDevice device);
  }

  [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDevice {
    int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
  }

  [ComImport, Guid("77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioSessionManager2 {
    int GetAudioSessionControl(IntPtr a, int b, out IntPtr c);
    int GetSimpleAudioVolume(IntPtr a, int b, out IntPtr c);
    int GetSessionEnumerator(out IAudioSessionEnumerator sessions);
  }

  [ComImport, Guid("E2F5BB11-0570-40CA-ACDD-3AA01277DEE8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioSessionEnumerator {
    int GetCount(out int count);
    int GetSession(int index, [MarshalAs(UnmanagedType.IUnknown)] out object session);
  }

  [ComImport, Guid("BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioSessionControl2 {
    int GetState(out int state);
    int GetDisplayName(out IntPtr name);
    int SetDisplayName(IntPtr name, IntPtr context);
    int GetIconPath(out IntPtr path);
    int SetIconPath(IntPtr path, IntPtr context);
    int GetGroupingParam(out Guid group);
    int SetGroupingParam(ref Guid group, IntPtr context);
    int RegisterAudioSessionNotification(IntPtr n);
    int UnregisterAudioSessionNotification(IntPtr n);
    int GetSessionIdentifier(out IntPtr id);
    int GetSessionInstanceIdentifier(out IntPtr id);
    int GetProcessId(out uint pid);
  }

  [ComImport, Guid("87CE5498-68D6-44E5-9215-6DA47EF883D8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface ISimpleAudioVolume {
    int SetMasterVolume(float level, ref Guid context);
    int GetMasterVolume(out float level);
    int SetMute(int mute, ref Guid context);
    int GetMute(out int mute);
  }

  [ComImport, Guid("C02216F6-8C67-4B5B-9D00-D008E73E0064"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioMeterInformation {
    int GetPeakValue(out float peak);
  }

  public class Result {
    public int Unreadable;    // sessions whose owner could not be read (counted, never skipped silently)
    public string Owners = ""; // every session's owner pid, for `list`
    public int Sessions;      // sessions of the process found, all devices
    public int Muted;         // of those, reading muted after this pass
    public int NewlyMuted;    // of those, muted by this pass (they read unmuted before it)
    public float Peak = -1f;  // highest session peak meter seen (what the session sends, as Windows meters it)
  }

  public static class Sessions {
    // One pass over every active render device: each session owned by pid is muted when `mute` is set,
    // then read back.
    public static Result Pass(uint pid, bool mute) {
      var r = new Result();
      var enumerator = (IMMDeviceEnumerator)new MMDeviceEnumerator();
      IMMDeviceCollection devices;
      if (enumerator.EnumAudioEndpoints(0 /* eRender */, 1 /* ACTIVE */, out devices) != 0) return r;
      uint n; devices.GetCount(out n);
      Guid ctx = Guid.Empty;
      for (uint d = 0; d < n; d++) {
        IMMDevice device;
        if (devices.Item(d, out device) != 0) continue;
        Guid iid = typeof(IAudioSessionManager2).GUID;
        object o;
        if (device.Activate(ref iid, 23 /* CLSCTX_ALL */, IntPtr.Zero, out o) != 0) continue;
        IAudioSessionEnumerator list;
        if (((IAudioSessionManager2)o).GetSessionEnumerator(out list) != 0) continue;
        int count; list.GetCount(out count);
        for (int i = 0; i < count; i++) {
          object s; list.GetSession(i, out s);
          uint owner = 0;
          int hr = ((IAudioSessionControl2)s).GetProcessId(out owner);
          // S_OK, or AUDCLNT_S_NO_SINGLE_PROCESS (0x08890013) for a session shared by several processes
          if (hr != 0 && hr != 0x08890013) { r.Unreadable++; r.Owners += "? "; continue; }
          r.Owners += owner + " ";
          if (owner != pid || owner == 0) continue;
          r.Sessions++;
          var vol = (ISimpleAudioVolume)s;
          int m; vol.GetMute(out m);
          if (m == 0 && mute) { vol.SetMute(1, ref ctx); r.NewlyMuted++; vol.GetMute(out m); }
          if (m != 0) r.Muted++;
          float peak; if (((IAudioMeterInformation)s).GetPeakValue(out peak) == 0 && peak > r.Peak) r.Peak = peak;
        }
      }
      return r;
    }
  }
}
'@

# The audio session objects are free-threaded; from a single-threaded apartment (powershell.exe's default) their
# calls go through proxies that fail without a word (2026-12-24 first test: every owner read 0, the game's
# session was never found). So this script runs only in a multi-threaded apartment: powershell.exe -MTA.
if ([Threading.Thread]::CurrentThread.GetApartmentState() -ne 'MTA') { "refused: run with powershell.exe -MTA"; exit 5 }
if ($ProcessId -le 0) { "refused: -ProcessId must be a real process id"; exit 5 }

function Test-Alive { [bool](Get-Process -Id $ProcessId -ErrorAction SilentlyContinue) }
function Write-Line([string]$text) {
  $line = "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') audio guard pid ${ProcessId}: $text"
  if ($Log) { Add-Content -Path $Log -Value $line -Encoding utf8 } else { $line }
}
function Show([object]$r) { "sessions $($r.Sessions), muted $($r.Muted), muted now $($r.NewlyMuted), peak $('{0:N4}' -f $r.Peak), unreadable $($r.Unreadable)" }

if ($Mode -eq 'list') {
  $r = [AnMute.Sessions]::Pass([uint32]$ProcessId, $false)
  "list (reads only): session owners on all active outputs: $($r.Owners.Trim()); $(Show $r)"
  exit 0
}

if ($Mode -eq 'check') {
  try { $r = [AnMute.Sessions]::Pass([uint32]$ProcessId, $false) } catch { "check: FAILED: $($_.Exception.Message)"; exit 3 }
  "check: $(Show $r)"
  if ($r.Sessions -eq 0) { exit 2 }
  if ($r.Muted -ne $r.Sessions) { exit 3 }
  exit 0
}

if ($Mode -eq 'mute') {
  $deadline = (Get-Date).AddSeconds($Seconds)
  while ((Get-Date) -lt $deadline) {
    if (-not (Test-Alive)) { "mute: the process ended before it opened audio"; exit 4 }
    # An error is a failure, never "no session yet" (2026-12-24: a wrong interface id threw on every pass and
    # the loop read it as a session that had not appeared).
    try { $r = [AnMute.Sessions]::Pass([uint32]$ProcessId, $true) } catch { "mute: FAILED: $($_.Exception.Message)"; exit 3 }
    if ($r.Sessions -gt 0) {
      # Read back in a separate pass, without muting, so the result is what Windows now holds.
      Start-Sleep -Milliseconds 200
      try { $c = [AnMute.Sessions]::Pass([uint32]$ProcessId, $false) } catch { "mute: read-back FAILED: $($_.Exception.Message)"; exit 3 }
      "mute: $(Show $r); read back: $(Show $c)"
      if ($c.Sessions -gt 0 -and $c.Muted -eq $c.Sessions) { exit 0 }
      exit 3
    }
    Start-Sleep -Milliseconds 100
  }
  "mute: no audio session of pid $ProcessId within $Seconds s"
  exit 2
}

# guard
Write-Line 'started'
$fastUntil = (Get-Date).AddSeconds(30)  # every 100 ms while the game starts and opens its audio, then every second
while (Test-Alive) {
  try {
    $r = [AnMute.Sessions]::Pass([uint32]$ProcessId, $true)
    if ($r.NewlyMuted -gt 0) { Write-Line "found $($r.NewlyMuted) unmuted session(s) and muted them: $(Show $r)" }
    if ($r.Muted -ne $r.Sessions) { Write-Line "WARNING a session would not read muted: $(Show $r)" }
  } catch { Write-Line "pass failed: $($_.Exception.Message)" }
  if ((Get-Date) -lt $fastUntil) { Start-Sleep -Milliseconds 100 } else { Start-Sleep -Seconds 1 }
}
Write-Line 'process ended; guard stops'
exit 0
