<#
.SYNOPSIS
Build a portable Windows x64 executable with a bundled Java runtime.
.DESCRIPTION
Run after Maven packaging with JAVA_HOME pointing to the Windows x64 JDK 21.
This uses the .NET Framework 4.x compiler included in Windows. The launcher
uses the same version resource and administrator manifest as the native image.
It caches this build's runtime in a private directory under Windows\Temp.
Keep mousemaster.properties next to the EXE or pass --configuration-file=PATH.
The output goes in a separate folder so a running copy is left alone.
.EXAMPLE
.\mvnw.cmd package
.\tools\build-portable.ps1
.\target\portable\mousemaster.exe --version
#>
param(
    [string]$BuildDirectory = "$PSScriptRoot\..\target"
)
$ErrorActionPreference = 'Stop'
$build = (Resolve-Path -LiteralPath $BuildDirectory).Path
$jars = @(Get-ChildItem -LiteralPath $build -Filter 'mousemaster-*-jar-with-dependencies.jar' -File)
if ($jars.Count -ne 1) { throw 'Expected one Mousemaster jar with dependencies in the build directory.' }
$resources = (Get-Item -LiteralPath "$build\mousemaster.res").FullName
$compiler = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$output = "$build\portable"
$staging = "$build\portable-$([guid]::NewGuid().ToString('N'))"
$runtime = "$staging\runtime"
$archive = "$staging\mousemaster.zip"
New-Item -ItemType Directory -Path $staging | Out-Null
try {
    $modules = 'java.se,jdk.unsupported,jdk.charsets,jdk.management,jdk.zipfs,jdk.crypto.ec,jdk.localedata,jdk.accessibility,jdk.unsupported.desktop'
    & "$env:JAVA_HOME\bin\jlink.exe" --add-modules $modules --output $runtime --strip-debug --no-man-pages --no-header-files --strip-native-commands
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath "$runtime\bin\jli.dll")) { throw 'jlink failed to create a runnable image.' }
    Copy-Item -LiteralPath $jars[0].FullName -Destination "$runtime\mousemaster.jar"
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::CreateFromDirectory($runtime, $archive)
    & $compiler /nologo /platform:x64 /target:exe /optimize+ /reference:System.IO.Compression.dll /reference:System.IO.Compression.FileSystem.dll "/resource:$archive,mousemaster.zip" "/win32res:$resources" "/out:$staging\mousemaster.exe" "$PSScriptRoot\MousemasterPortableLauncher.cs"
    if ($LASTEXITCODE -ne 0) { throw 'Unable to compile the portable launcher.' }
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    Move-Item -LiteralPath "$staging\mousemaster.exe" -Destination "$output\mousemaster.exe" -Force
    Get-Item -LiteralPath "$output\mousemaster.exe"
}
finally {
    Remove-Item -LiteralPath $staging -Recurse -Force
}
