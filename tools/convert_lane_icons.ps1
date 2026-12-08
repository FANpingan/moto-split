param(
    [Parameter(Mandatory = $true)]
    [string]$SourceDir,
    [Parameter(Mandatory = $true)]
    [string]$OutputDir
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing

$source = (Resolve-Path -LiteralPath $SourceDir).Path
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

foreach ($id in 0..48) {
    $inputPath = Join-Path $source "lane_pdf_$id.png"
    if (-not (Test-Path -LiteralPath $inputPath)) {
        throw "Missing lane icon: $inputPath"
    }

    $inputBitmap = [System.Drawing.Bitmap]::FromFile($inputPath)
    try {
        $outputBitmap = New-Object System.Drawing.Bitmap(
            $inputBitmap.Width,
            $inputBitmap.Height,
            [System.Drawing.Imaging.PixelFormat]::Format32bppArgb
        )
        try {
            $maxDarkAlpha = 1
            $maxLightAlpha = 1
            for ($y = 0; $y -lt $inputBitmap.Height; $y++) {
                for ($x = 0; $x -lt $inputBitmap.Width; $x++) {
                    $sourceColor = $inputBitmap.GetPixel($x, $y)
                    if ($sourceColor.A -gt 0) {
                        if ($sourceColor.R -ge 128) {
                            $maxLightAlpha = [Math]::Max(
                                $maxLightAlpha,
                                $sourceColor.A
                            )
                        } else {
                            $maxDarkAlpha = [Math]::Max(
                                $maxDarkAlpha,
                                $sourceColor.A
                            )
                        }
                    }
                }
            }

            for ($y = 0; $y -lt $inputBitmap.Height; $y++) {
                for ($x = 0; $x -lt $inputBitmap.Width; $x++) {
                    $sourceColor = $inputBitmap.GetPixel($x, $y)
                    if ($sourceColor.A -eq 0) {
                        $outputColor = [System.Drawing.Color]::Transparent
                    } else {
                        $isForeground = $sourceColor.R -ge 128
                        $categoryMax = if ($isForeground) {
                            $maxLightAlpha
                        } else {
                            $maxDarkAlpha
                        }
                        $alpha = [Math]::Round(
                            $sourceColor.A * 255.0 / $categoryMax
                        )
                        $outputColor = if ($isForeground) {
                            [System.Drawing.Color]::FromArgb(
                                [int]$alpha,
                                45,
                                194,
                                112
                            )
                        } else {
                            [System.Drawing.Color]::FromArgb(
                                [int]$alpha,
                                255,
                                255,
                                255
                            )
                        }
                    }
                    $outputBitmap.SetPixel($x, $y, $outputColor)
                }
            }

            $outputPath = Join-Path $OutputDir "lane_pdf_$id.png"
            $outputBitmap.Save(
                $outputPath,
                [System.Drawing.Imaging.ImageFormat]::Png
            )
        } finally {
            $outputBitmap.Dispose()
        }
    } finally {
        $inputBitmap.Dispose()
    }
}
