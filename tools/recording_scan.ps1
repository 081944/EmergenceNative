# Scans a recording of a game for broken frames and stalls. One command, any video file:
#   powershell -ExecutionPolicy Bypass -File tools\recording_scan.ps1 "D:\folder\recording.mkv"
#   options: -Out <folder> -From <s> -To <s> -Top <how many findings get a picture, 48> -StallMs <50> -Threads <8>
# Finds: whole   the whole picture is different for 1 to 5 frames and then goes back
#        part    the same in a part of the picture (tiles), e.g. a flashing shadow, texture or object
#        colour  either of these, with much stronger colour than before and after (false colours)
#        stall   no new picture for longer than -StallMs (from the frame times)
# Writes scan.txt and sheets (before | odd | after, the odd part framed) next to the video or into -Out.
# Gun fire, explosions and hit flashes are found too: look at the sheets. For a cutscene, scan it alone with -From and -To. A shadow that moves in coarse
# steps is NOT found here. The videos and sheets are game footage: keep them on D:, never in git.
param([Parameter(Mandatory = $true)][string]$File, [string]$Out = '', [double]$From = 0, [double]$To = 0,
      [int]$Top = 48, [int]$StallMs = 50, [int]$Threads = 8)
$ErrorActionPreference = 'Stop'
(Get-Process -Id $PID).PriorityClass = 'Idle'
$bin = Join-Path (Split-Path -Parent $PSScriptRoot) 'toolchain\ffmpeg\ffmpeg-9.1-essentials_build\bin'
$ff = Join-Path $bin 'ffmpeg.exe'; $fp = Join-Path $bin 'ffprobe.exe'
$File = (Resolve-Path -LiteralPath $File).ProviderPath
if (-not $Out) { $Out = [IO.Path]::Combine([IO.Path]::GetDirectoryName($File), 'scan-' + [IO.Path]::GetFileNameWithoutExtension($File)) }
[void][IO.Directory]::CreateDirectory($Out)
Add-Type -TypeDefinition @"
using System; using System.Collections.Generic; using System.Diagnostics; using System.Globalization; using System.IO; using System.Linq;
public class ScanHit { public int Frame, Len, Tiles, Near; public double Time, Score; public string Kind; public int X0, Y0, X1, Y1; }
public static class RecordingScan {
  public const int W = 96, H = 54, TW = 8, TH = 6, NX = 12, NY = 9, S = W * H * 3;
  static Stream Open(string exe, string args, out Process p) {
    var i = new ProcessStartInfo(exe, args); i.UseShellExecute = false; i.RedirectStandardOutput = true; i.CreateNoWindow = true;
    p = Process.Start(i); try { p.PriorityClass = ProcessPriorityClass.Idle; } catch (InvalidOperationException) { }
    return p.StandardOutput.BaseStream; }
  public static double[] Times(string exe, string args) { Process p; var l = new List<double>();
    using (var r = new StreamReader(Open(exe, args, out p))) { string s; while ((s = r.ReadLine()) != null) { double v;
      if (double.TryParse(s.Trim().TrimEnd(','), NumberStyles.Float, CultureInfo.InvariantCulture, out v)) l.Add(v); } }
    l.Sort(); return l.ToArray(); }
  static double[] Tiles(byte[] a, byte[] b) { var t = new double[NX * NY];
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { int o = (y * W + x) * 3;
      t[(y / TH) * NX + x / TW] += Math.Abs(a[o] - b[o]) + Math.Abs(a[o + 1] - b[o + 1]) + Math.Abs(a[o + 2] - b[o + 2]); }
    for (int i = 0; i < t.Length; i++) t[i] /= TW * TH * 3; return t; }
  static double Sat(byte[] a, int tile) { double s = 0; int x0 = tile % NX * TW, y0 = tile / NX * TH;
    for (int y = y0; y < y0 + TH; y++) for (int x = x0; x < x0 + TW; x++) { int o = (y * W + x) * 3;
      s += Math.Max(a[o], Math.Max(a[o + 1], a[o + 2])) - Math.Min(a[o], Math.Min(a[o + 1], a[o + 2])); }
    return s / (TW * TH); }
  public static int Frames;
  public static List<ScanHit> Run(string exe, string args) { Process p; var hits = new List<ScanHit>(); var q = new List<byte[]>(); int first = 0, skip = 0;
    Frames = 0;
    using (var st = Open(exe, args, out p)) { bool end = false;
      while (true) {
        while (!end && q.Count < 7) { var f = new byte[S]; int g = 0;
          while (g < S) { int r = st.Read(f, g, S - g); if (r <= 0) break; g += r; }
          if (g < S) end = true; else { q.Add(f); Frames++; } }
        if (q.Count < 3) break;
        if (skip > 0) skip--; else {
          var e = Tiles(q[1], q[0]); double all = e.Average();
          if (all > 3 || e.Max() > 25) for (int k = 1; k <= 5 && 1 + k < q.Count; k++) {
            var back = Tiles(q[1 + k], q[0]); var ret = Tiles(q[1 + k], q[k]);
            bool whole = all >= 12 && back.Average() < all * 0.4 && ret.Average() > 10;
            var odd = Enumerable.Range(0, NX * NY).Where(i => e[i] >= 25 && back[i] < e[i] * 0.3 && ret[i] > e[i] * 0.6).ToArray();
            if (!whole && odd.Length < 2) continue;
            if (odd.Length == 0) odd = Enumerable.Range(0, NX * NY).ToArray();
            var a = q[0]; var b = q[1]; var c = q[1 + k];
            double sat = odd.Average(i => Sat(b, i)), was = odd.Average(i => Math.Max(Sat(a, i), Sat(c, i)));
            var h = new ScanHit(); h.Frame = first + 1; h.Len = k; h.Tiles = odd.Length; h.Score = odd.Sum(i => e[i]);
            h.Kind = (sat > was + 30 ? "colour " : "") + (whole ? "whole" : "part");
            h.X0 = odd.Min(i => i % NX); h.X1 = odd.Max(i => i % NX) + 1; h.Y0 = odd.Min(i => i / NX); h.Y1 = odd.Max(i => i / NX) + 1;
            hits.Add(h); skip = k; break; } }
        q.RemoveAt(0); first++; } }
    p.WaitForExit(); return hits; }
}
"@
$inv = [Globalization.CultureInfo]::InvariantCulture
$cut = if ($From -gt 0) { '-ss ' + $From.ToString($inv) } else { '' }
$len = if ($To -gt $From) { '-t ' + ($To - $From).ToString($inv) } else { '' }
$times = [RecordingScan]::Times($fp, "-v quiet -select_streams v:0 -show_entries packet=pts_time -of csv=p=0 `"$File`"")
if ($From -gt 0 -or $To -gt 0) { $times = @($times | Where-Object { $_ -ge $From - 0.0005 -and ($To -le 0 -or $_ -lt $To) }) }
$hits = [RecordingScan]::Run($ff, "-v quiet -threads $Threads $cut $len -i `"$File`" -map 0:v:0 -an -fps_mode passthrough -vf scale=96:54:flags=area,format=rgb24 -f rawvideo -")
foreach ($h in $hits) { if ($h.Frame -lt $times.Count) { $h.Time = $times[$h.Frame] } }
$stalls = @(for ($i = 1; $i -lt $times.Count; $i++) {
    $g = ($times[$i] - $times[$i - 1]) * 1000
    if ($g -gt $StallMs) { [pscustomobject]@{ Time = $times[$i - 1]; Ms = [int]$g } } })
$rows = New-Object Collections.Generic.List[string]
$rows.Add("$([IO.Path]::GetFileName($File)): $([RecordingScan]::Frames) frames read, $($times.Count) frame times, picture from $($times[0]) to $($times[-1]) s")
if ([Math]::Abs([RecordingScan]::Frames - $times.Count) -gt 2) { $rows.Add('CAUTION: the counts differ, so the times of the findings may be off') }
$rows.Add("odd frames: $($hits.Count) (whole $(@($hits | Where-Object Kind -match whole).Count), part $(@($hits | Where-Object Kind -match part).Count), of these false colour $(@($hits | Where-Object Kind -match colour).Count))")
$longest = ($stalls | Sort-Object Ms -Descending | Select-Object -First 12 | ForEach-Object { "$($_.Ms) ms at $([Math]::Round($_.Time, 2)) s" }) -join '; '
$rows.Add("stalls over $StallMs ms: $($stalls.Count)$(if ($longest) { ", longest $longest" })")
# Gun fire comes in rows: a finding with more than two others within 3 s goes behind the lone ones.
foreach ($h in $hits) { $h.Near = @($hits | Where-Object { [Math]::Abs($_.Time - $h.Time) -le 3 }).Count - 1 }
$lone = @($hits | Where-Object Near -le 2).Count
$rows.Add("$lone lone findings first, then those in rows (most often gun fire); pictures for the first $Top")
$rank = @($hits | Sort-Object @{ e = { $_.Near -gt 2 } }, @{ e = { $_.Score }; Descending = $true })
Get-ChildItem -LiteralPath $Out -File | Where-Object Name -match '^(sheet_\d+\.jpg|hit_\d+\.png)$' | Remove-Item -Confirm:$false
$n = 0
foreach ($h in $rank) {
  $n++
  $rows.Add(('{0,3}  {1,9:F3} s  frame {2,6}  {3,-12} {4} frame(s), {5} tiles, strength {6:F0}, {7} others near' -f $n, $h.Time, $h.Frame, $h.Kind, $h.Len, $h.Tiles, $h.Score, $h.Near))
  if ($n -gt $Top) { continue }
  $box = "x=$($h.X0 * 40):y=$($h.Y0 * 30):w=$(($h.X1 - $h.X0) * 40):h=$(($h.Y1 - $h.Y0) * 30)"
  # By time, not by count: a seek also returns the frame that is still on screen at its start.
  $want = @(($h.Frame - 1), $h.Frame, ($h.Frame + $h.Len)) | ForEach-Object { $times[[Math]::Max(0, [Math]::Min($_, $times.Count - 1))] }
  $pick = ($want | ForEach-Object { "between(t\,$(($_ - 0.003).ToString($inv))\,$(($_ + 0.003).ToString($inv)))" }) -join '+'
  $start = ([Math]::Max(0.0, [double]$want[0] - 0.1)).ToString($inv)  # 0.0: with 0 PowerShell rounds to whole seconds
  & $ff -v error -y -threads 4 -ss $start -copyts -i $File -an -vf "select='$pick',scale=480:270,drawbox=${box}:color=yellow@0.5:t=1,tile=3x1" -fps_mode passthrough -frames:v 1 ("$Out\hit_{0:D3}.png" -f $n)
}
if ($n) {
  & $ff -v error -y -framerate 1 -i "$Out\hit_%03d.png" -vf 'tile=1x8:padding=4' -q:v 4 "$Out\sheet_%02d.jpg"
  Get-ChildItem -LiteralPath $Out -Filter 'hit_*.png' | Remove-Item -Confirm:$false
}
[IO.File]::WriteAllLines("$Out\scan.txt", $rows)
$rows | Select-Object -First 30
"written to $Out (sheets show findings 1 to $([Math]::Min($n, $Top)) in order, 8 a sheet, top to bottom)"
