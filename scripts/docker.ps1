<#
.SYNOPSIS
    Atajos para operar el stack Docker de Emporio.

.DESCRIPTION
    Ejecuta docker compose desde la raíz del repositorio y carga .env.
    Requiere Docker Desktop en ejecución y PowerShell 7 (pwsh).

.EXAMPLE
    .\scripts\docker.ps1 up

.EXAMPLE
    .\scripts\docker.ps1 logs app

.EXAMPLE
    .\scripts\docker.ps1 reset -Forzar
#>
[CmdletBinding()]
param(
    [Parameter(Position = 0, Mandatory = $true)]
    [ValidateSet('up', 'down', 'logs', 'reset', 'psql', 'health', 'seed')]
    [string]$Accion,

    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Resto = @(),

    [switch]$Forzar
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$raiz = Split-Path -Parent $PSScriptRoot
$envExample = Join-Path $raiz '.env.example'
$envFile = Join-Path $raiz '.env'
$seedFile = Join-Path $raiz 'docker/demo/seed.sql'

Push-Location $raiz
try {
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        throw 'Docker no está instalado o no está en el PATH.'
    }
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) {
        throw 'Docker no responde. Abre Docker Desktop y espera a que el motor esté en ejecución.'
    }
    if (-not (Test-Path $envFile)) {
        Write-Warning "No hay .env: se usan las credenciales de desarrollo de docker-compose.yml. Para claves propias ejecuta: Copy-Item $envExample .env"
    }

    switch ($Accion) {
        'up' {
            & docker compose up -d --build
            if ($LASTEXITCODE -ne 0) { throw "docker compose up falló con código $LASTEXITCODE." }
            & docker compose ps
            Write-Host ''
            Write-Host 'Emporio iniciado. Comprueba el estado con: .\scripts\docker.ps1 health'
        }
        'down' {
            & docker compose down --remove-orphans
            if ($LASTEXITCODE -ne 0) { throw "docker compose down falló con código $LASTEXITCODE." }
            Write-Host 'Stack detenido. Los datos del volumen se conservaron.'
        }
        'logs' {
            & docker compose logs --tail=200 -f @Resto
        }
        'reset' {
            if (-not $Forzar) {
                $respuesta = Read-Host 'Esto borra la base de datos y todo su contenido. Escribe "borrar" para continuar'
                if ($respuesta -ne 'borrar') {
                    Write-Host 'Cancelado. No se modificó nada.'
                    return
                }
            }
            & docker compose down -v --remove-orphans
            if ($LASTEXITCODE -ne 0) { throw "docker compose down -v falló con código $LASTEXITCODE." }
            Write-Host 'Stack detenido y volumen de MariaDB eliminado.'
        }
        'psql' {
            & docker compose exec db sh -c 'mariadb -u"$MARIADB_USER" -p"$MARIADB_PASSWORD" "$MARIADB_DATABASE"'
            if ($LASTEXITCODE -ne 0) { throw "No se pudo abrir el cliente de MariaDB (código $LASTEXITCODE)." }
        }
        'seed' {
            if (-not (Test-Path $seedFile)) { throw "No existe $seedFile." }
            $sql = Get-Content -Raw -Encoding UTF8 $seedFile
            $OutputEncoding = New-Object System.Text.UTF8Encoding($false)
            $sql | & docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_PASSWORD" mariadb -u"$MARIADB_USER" "$MARIADB_DATABASE"'
            if ($LASTEXITCODE -ne 0) { throw "La carga de demostración falló con código $LASTEXITCODE." }
            Write-Host 'Datos de demostración cargados (la operación es idempotente).'
        }
        'health' {
            $limite = (Get-Date).AddSeconds(180)
            $dbEstado = 'ausente'
            $appEstado = 'ausente'
            do {
                $dbId = (& docker compose ps -q db 2>$null | Out-String).Trim()
                $appId = (& docker compose ps -q app 2>$null | Out-String).Trim()
                $dbEstado = if ($dbId) { (& docker inspect --format '{{.State.Health.Status}}' $dbId 2>$null | Out-String).Trim() } else { 'ausente' }
                $appEstado = if ($appId) { (& docker inspect --format '{{.State.Health.Status}}' $appId 2>$null | Out-String).Trim() } else { 'ausente' }
                if ($dbEstado -eq 'healthy' -and $appEstado -eq 'healthy') { break }
                Start-Sleep -Seconds 3
            } while ((Get-Date) -lt $limite)

            & docker compose ps
            if ($dbEstado -ne 'healthy' -or $appEstado -ne 'healthy') {
                throw "El stack no quedó saludable en 180 s (db=$dbEstado, app=$appEstado). Revisa los logs: .\scripts\docker.ps1 logs"
            }

            $publicado = ((& docker compose port app 8080) | Select-Object -Last 1)
            $publicado = ($publicado -split ':')[-1].Trim()
            if (-not $publicado) { throw 'No se pudo determinar el puerto publicado de la aplicación.' }
            $url = "http://127.0.0.1:$publicado/login"
            try {
                $respuesta = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 10
                $codigo = [int]$respuesta.StatusCode
            } catch {
                if ($_.Exception.Response) {
                    $codigo = [int]$_.Exception.Response.StatusCode
                } else {
                    throw "No se pudo conectar a $url : $($_.Exception.Message)"
                }
            }
            if ($codigo -ne 200) { throw "GET $url devolvió $codigo (se esperaba 200)." }
            Write-Host "OK  db=healthy  app=healthy  GET $url -> 200"
        }
    }
} finally {
    Pop-Location
}
