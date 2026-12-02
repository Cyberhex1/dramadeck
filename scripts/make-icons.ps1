# Draws the DramaDeck icon (a pink rounded tile with a stack of vertical "episode cards" and a play mark)
# and writes the launcher icons for both apps, the Fire TV banner (320x180) and docs/icon.png.
Add-Type -AssemblyName System.Drawing
$root = Split-Path $PSScriptRoot

function C([int]$a, [int]$r, [int]$g, [int]$b) { [System.Drawing.Color]::FromArgb($a, $r, $g, $b) }
$ground = C 255 11 11 18
$pinkA = C 255 255 79 139
$pinkB = C 255 168 50 255

function RoundRect([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
    $p = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d = 2 * $r
    $p.AddArc($x, $y, $d, $d, 180, 90)
    $p.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
    $p.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
    $p.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
    $p.CloseFigure()
    $p
}

# The mark, centred in a square of side $s at ($ox, $oy).
function DrawMark($g, [float]$ox, [float]$oy, [float]$s, [bool]$tile) {
    if ($tile) {
        $bg = RoundRect $ox $oy $s $s ($s * 0.22)
        $brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush (New-Object System.Drawing.PointF $ox, $oy), (New-Object System.Drawing.PointF ($ox + $s), ($oy + $s)), $pinkA, $pinkB
        $g.FillPath($brush, $bg)
    }
    # Three stacked 9:16 cards, the front one with a play triangle.
    $cw = $s * 0.30; $ch = $cw * 16 / 9
    $cx = $ox + $s / 2; $cy = $oy + $s / 2
    $back = @(@(-0.17, 0.10, 70), @(0.17, 0.10, 110))
    foreach ($b in $back) {
        $r = RoundRect ($cx - $cw / 2 + $s * $b[0]) ($cy - $ch / 2 + $s * 0.02) $cw ($ch * 0.92) ($s * 0.035)
        $g.FillPath((New-Object System.Drawing.SolidBrush (C $b[2] 255 255 255)), $r)
    }
    $front = RoundRect ($cx - $cw / 2) ($cy - $ch / 2) $cw $ch ($s * 0.04)
    $g.FillPath((New-Object System.Drawing.SolidBrush (C 255 255 255 255)), $front)
    $t = $s * 0.075
    $tri = New-Object System.Drawing.Drawing2D.GraphicsPath
    $tri.AddPolygon(@(
        (New-Object System.Drawing.PointF ($cx - $t * 0.7), ($cy - $t)),
        (New-Object System.Drawing.PointF ($cx - $t * 0.7), ($cy + $t)),
        (New-Object System.Drawing.PointF ($cx + $t * 1.0), $cy)
    ))
    $g.FillPath((New-Object System.Drawing.SolidBrush $pinkA), $tri)
}

function NewCanvas([int]$w, [int]$h) {
    $bmp = New-Object System.Drawing.Bitmap $w, $h
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.TextRenderingHint = 'AntiAliasGridFit'
    $g.Clear([System.Drawing.Color]::Transparent)
    @($bmp, $g)
}

function Save($bmp, [string]$path) {
    New-Item -ItemType Directory -Force (Split-Path $path) | Out-Null
    $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
}

$sizes = @{ 'mdpi' = 48; 'hdpi' = 72; 'xhdpi' = 96; 'xxhdpi' = 144; 'xxxhdpi' = 192 }
foreach ($app in @('tv', 'phone')) {
    foreach ($k in $sizes.Keys) {
        $n = $sizes[$k]
        $bmp, $g = NewCanvas $n $n
        DrawMark $g ($n * 0.04) ($n * 0.04) ($n * 0.92) $true
        Save $bmp (Join-Path $root "$app\src\main\res\mipmap-$k\ic_launcher.png")
        $g.Dispose(); $bmp.Dispose()
    }
}

$bmp, $g = NewCanvas 512 512
DrawMark $g 16 16 480 $true
Save $bmp (Join-Path $root 'docs\icon.png')
$g.Dispose(); $bmp.Dispose()

# Fire TV banner, 320x180 (xhdpi).
$bmp, $g = NewCanvas 320 180
$g.Clear($ground)
DrawMark $g 18 40 100 $true
$font = New-Object System.Drawing.Font 'Segoe UI', 30, ([System.Drawing.FontStyle]::Bold), ([System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString('Drama', $font, (New-Object System.Drawing.SolidBrush (C 255 245 245 247)), 128, 52)
$g.DrawString('Deck', $font, (New-Object System.Drawing.SolidBrush $pinkA), 128, 88)
Save $bmp (Join-Path $root 'tv\src\main\res\drawable-xhdpi\banner.png')
$g.Dispose(); $bmp.Dispose()
'icons written'
