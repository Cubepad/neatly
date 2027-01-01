# Builds Neatly and installs it for you alone, in the Start menu and in Windows' list of installed apps.
# Run it again to update. Uninstall from Windows' Settings, or with -Uninstall. Your notes are never touched.
param([switch]$Uninstall)
$ErrorActionPreference = 'Stop'

$app = Join-Path $env:LOCALAPPDATA 'Programs\Neatly' # The notes are in %LOCALAPPDATA%\Neatly, somewhere else.
$exe = Join-Path $app 'Neatly.exe'
$shortcut = Join-Path ([Environment]::GetFolderPath('Programs')) 'Neatly.lnk'
$entry = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Neatly'
# For reminders: whose notifications they are, and what opens when you click one. Neatly itself adds the task, when there's something to remind you of.
$sender = 'HKCU:\Software\Classes\AppUserModelId\Cubepad.Neatly'
$opens = 'HKCU:\Software\Classes\neatly'
$task = 'Neatly reminders'

function Assert-Closed {
    if (Get-Process Neatly -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $exe }) { throw 'Neatly is open. Close it, then run this again.' }
}
function Remove-App([string]$folder) {
    if (-not (Test-Path $folder)) { return }
    if (-not (Test-Path (Join-Path $folder 'Neatly.exe'))) { throw "$folder doesn't look like Neatly, so it was left alone." }
    Remove-Item $folder -Recurse -Force
}

if ($Uninstall) {
    Assert-Closed
    Set-Location $env:TEMP
    Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue | Unregister-ScheduledTask -Confirm:$false
    Remove-App $app
    foreach ($key in $sender, $opens) { if (Test-Path $key) { Remove-Item $key -Recurse } }
    if (Test-Path $shortcut) { Remove-Item $shortcut }
    if (Test-Path $entry) { Remove-Item $entry -Recurse }
    Write-Host 'Neatly is uninstalled. Your notes are still in' (Join-Path $env:LOCALAPPDATA 'Neatly')
    return
}

Assert-Closed
$arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'arm64' } else { 'x64' }
$built = Join-Path $PSScriptRoot 'out\release'
if (Test-Path $built) { Remove-Item $built -Recurse -Force }
Write-Host 'Building Neatly. This takes a minute or two.'
dotnet publish (Join-Path $PSScriptRoot 'Neatly.App') -c Release -r "win-$arch" --self-contained -p:PublishProfile= -o $built --nologo -tl:off -v quiet -clp:ErrorsOnly
if ($LASTEXITCODE -ne 0 -or -not (Test-Path (Join-Path $built 'Neatly.exe'))) { throw "Neatly couldn't be built, so nothing was installed." }

# Copy first and swap after, so a copy that fails leaves the old one working.
$new = "$app.new"
Remove-App $new
New-Item -ItemType Directory -Force (Split-Path $app) | Out-Null
Copy-Item $built $new -Recurse
Copy-Item $PSCommandPath (Join-Path $new 'install.ps1')
Assert-Closed
Remove-App $app
Move-Item $new $app

$link = (New-Object -ComObject WScript.Shell).CreateShortcut($shortcut)
$link.TargetPath = $exe
$link.WorkingDirectory = $app
$link.IconLocation = "$exe,0"
$link.Description = 'Notes, lists and photos'
$link.Save()

$version = (Get-Item $exe).VersionInfo
$remove = "powershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$(Join-Path $app 'install.ps1')`" -Uninstall"
New-Item $entry -Force | Out-Null
$values = @{ DisplayName = 'Neatly'; DisplayIcon = "$exe,0"; DisplayVersion = ('{0}.{1}.{2}' -f $version.FileMajorPart, $version.FileMinorPart, $version.FileBuildPart); Publisher = 'Neatly'; InstallLocation = $app; UninstallString = $remove; QuietUninstallString = $remove }
foreach ($name in $values.Keys) { Set-ItemProperty $entry $name $values[$name] }
$size = [int]((Get-ChildItem $app -Recurse -File | Measure-Object Length -Sum).Sum / 1KB)
foreach ($pair in @(@('EstimatedSize', $size), @('NoModify', 1), @('NoRepair', 1))) { Set-ItemProperty $entry $pair[0] $pair[1] -Type DWord }

New-Item $sender -Force | Out-Null
Set-ItemProperty $sender 'DisplayName' 'Neatly'
Set-ItemProperty $sender 'IconUri' (Join-Path $app 'Assets\Logo.png')
New-Item "$opens\shell\open\command" -Force | Out-Null
Set-ItemProperty $opens '(default)' 'URL:Neatly'
Set-ItemProperty $opens 'URL Protocol' ''
Set-ItemProperty "$opens\shell\open\command" '(default)' "`"$exe`" `"%1`""

Write-Host "Neatly $($values.DisplayVersion) is installed. Look for it in the Start menu."
