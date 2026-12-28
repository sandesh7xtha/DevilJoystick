param()

$ErrorActionPreference = "Stop"
$receiverDir = $PSScriptRoot
$workspaceRoot = Split-Path -Parent $receiverDir
$buildStamp = Get-Date -Format "yyyyMMdd-HHmmssfff"
$buildDir = Join-Path $receiverDir ("msix-build-" + $buildStamp)
$distDir = Join-Path $buildDir "dist"
$stageDir = Join-Path $buildDir "package"
$outputPackage = Join-Path $buildDir "DevilJoystickReceiver.msix"
$python = Join-Path $workspaceRoot ".venv\Scripts\python.exe"

if (-not (Test-Path -LiteralPath $python)) {
    $pythonCommand = Get-Command python -ErrorAction SilentlyContinue
    if ($null -eq $pythonCommand) {
        throw "Python 3.10+ is required. Create the workspace .venv or add Python to PATH."
    }
    $python = $pythonCommand.Source
}

& $python -m pip install -r (Join-Path $receiverDir "requirements.txt")
if ($LASTEXITCODE -ne 0) { throw "Installing receiver dependencies failed." }
& $python -m pip install pyinstaller
if ($LASTEXITCODE -ne 0) { throw "Installing PyInstaller failed." }

New-Item -ItemType Directory -Path $distDir -Force | Out-Null

$guiDist = Join-Path $distDir "DevilJoystickReceiver"
$serviceDist = Join-Path $distDir "DevilJoystickService"
& $python -m PyInstaller --noconfirm --clean --onedir --windowed `
    --name DevilJoystickReceiver `
    --distpath $distDir `
    --workpath (Join-Path $buildDir "work-gui") `
    --specpath (Join-Path $buildDir "spec-gui") `
    --collect-all winsdk `
    --hidden-import hotspot_control `
    (Join-Path $receiverDir "desktop_app.py")
if ($LASTEXITCODE -ne 0) { throw "Packaging the desktop window failed." }

$vigemClientDll = & $python -c "import pathlib, vgamepad; print(pathlib.Path(vgamepad.__file__).parent / 'win' / 'vigem' / 'client' / 'x64' / 'ViGEmClient.dll')"
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $vigemClientDll)) {
    throw "The x64 ViGEmClient.dll required by vgamepad was not found."
}

& $python -m PyInstaller --noconfirm --clean --onedir --console `
    --name DevilJoystickService `
    --distpath $distDir `
    --workpath (Join-Path $buildDir "work-service") `
    --specpath (Join-Path $buildDir "spec-service") `
    --add-binary "$($vigemClientDll);vgamepad/win/vigem/client/x64" `
    (Join-Path $receiverDir "receiver.py")
if ($LASTEXITCODE -ne 0) { throw "Packaging the receiver service failed." }

New-Item -ItemType Directory -Path $stageDir -Force | Out-Null
Copy-Item -Path (Join-Path $guiDist "*") -Destination $stageDir -Recurse -Force
$serviceDir = Join-Path $stageDir "service"
New-Item -ItemType Directory -Path $serviceDir -Force | Out-Null
Copy-Item -Path (Join-Path $serviceDist "*") -Destination $serviceDir -Recurse -Force
Copy-Item -LiteralPath (Join-Path $receiverDir "Package.appxmanifest") `
    -Destination (Join-Path $stageDir "AppxManifest.xml")
& $python (Join-Path $receiverDir "generate_msix_assets.py") (Join-Path $stageDir "Assets")
if ($LASTEXITCODE -ne 0) { throw "Generating the package icons failed." }

$sdkBin = Join-Path ${env:ProgramFiles(x86)} "Windows Kits\10\bin"
$makeAppx = Get-ChildItem -Path $sdkBin -Filter MakeAppx.exe -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match "\\x64\\MakeAppx\.exe$" } |
    Sort-Object FullName -Descending |
    Select-Object -First 1
$signTool = Get-ChildItem -Path $sdkBin -Filter SignTool.exe -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match "\\x64\\SignTool\.exe$" } |
    Sort-Object FullName -Descending |
    Select-Object -First 1
if ($null -eq $makeAppx -or $null -eq $signTool) {
    throw "Windows 10/11 SDK tools (MakeAppx.exe and SignTool.exe) are required."
}

& $makeAppx.FullName pack /d $stageDir /p $outputPackage /o
if ($LASTEXITCODE -ne 0) { throw "Creating the MSIX package failed." }

$publisher = "CN=Devil Joystick"
$certificate = Get-ChildItem Cert:\CurrentUser\My |
    Where-Object { $_.Subject -eq $publisher -and $_.HasPrivateKey } |
    Select-Object -First 1
if ($null -eq $certificate) {
    $certificate = New-SelfSignedCertificate `
        -Type CodeSigningCert `
        -Subject $publisher `
        -FriendlyName "Devil Joystick local MSIX signing" `
        -CertStoreLocation Cert:\CurrentUser\My `
        -NotAfter (Get-Date).AddYears(5)
}

& $signTool.FullName sign /fd SHA256 /sha1 $certificate.Thumbprint $outputPackage
if ($LASTEXITCODE -ne 0) { throw "Signing the MSIX package failed." }

$certificateFile = Join-Path $buildDir "DevilJoystickPublisher.cer"
Export-Certificate -Cert $certificate -FilePath $certificateFile -Force | Out-Null
$trustedCertificate = Get-ChildItem Cert:\CurrentUser\TrustedPeople |
    Where-Object { $_.Thumbprint -eq $certificate.Thumbprint } |
    Select-Object -First 1
if ($null -eq $trustedCertificate) {
    Import-Certificate -FilePath $certificateFile -CertStoreLocation Cert:\CurrentUser\TrustedPeople | Out-Null
}
Add-AppxPackage -Path $outputPackage -ForceUpdateFromAnyVersion
Write-Output "Installed Devil Joystick Receiver from $outputPackage"
