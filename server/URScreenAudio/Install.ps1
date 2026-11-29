<#
.SYNOPSIS
    Instala en este PC el complemento de audio de UR Screen: un remote para el servidor de Unified Remote.

.DESCRIPTION
    Compila UrAudioCapture.cs con el compilador de C# que trae Windows (no hace falta nada más) y copia el remote
    a la carpeta de remotes propios del servidor. Después hay que pedirle al servidor que relea los remotes
    (basta reiniciar el servidor de Unified Remote). -Quitar lo desinstala.
#>
param([switch]$Quitar)

$ErrorActionPreference = 'Stop'
$destino = Join-Path $env:ProgramData 'Unified Remote\Remotes\Custom\URScreenAudio'

if ($Quitar) {
    Get-Process UrAudioCapture -ErrorAction SilentlyContinue | Stop-Process -Force
    if (Test-Path $destino) { Remove-Item $destino -Recurse -Force }
    'Complemento quitado.'
    return
}

if (-not (Test-Path (Split-Path $destino))) {
    throw "No encuentro la carpeta de remotes propios del servidor ($(Split-Path $destino)). ¿Está instalado Unified Remote?"
}
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { throw "No encuentro el compilador de C# de Windows ($csc)." }

New-Item -ItemType Directory -Force $destino | Out-Null
Get-Process UrAudioCapture -ErrorAction SilentlyContinue | Stop-Process -Force
& $csc /nologo /target:winexe /optimize "/out:$destino\UrAudioCapture.exe" "$PSScriptRoot\UrAudioCapture.cs"
if ($LASTEXITCODE -ne 0) { throw "La compilación falló (csc devolvió $LASTEXITCODE)." }
foreach ($f in 'remote.lua', 'meta.prop', 'layout.xml') { Copy-Item "$PSScriptRoot\$f" $destino -Force }
"Instalado en $destino"
'Reinicia el servidor de Unified Remote para que cargue el remote nuevo.'
