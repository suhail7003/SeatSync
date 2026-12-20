# Reset the local seeded demo database only. This permanently deletes the demo volume.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Push-Location $root
try {
    $composeArgs = @('compose','--project-directory',$root,'-p','seatsync','-f','compose.yaml','-f','compose.demo.yaml')
    $configJson = & docker @composeArgs config --format json
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the Compose configuration.' }
    $config = $configJson | ConvertFrom-Json
    $volume = $config.volumes.'seatsync-db'
    $db = $config.services.db
    $mountedVolumes = @($db.volumes | Where-Object { $_.type -eq 'volume' })
    if ($config.name -ne 'seatsync' -or $volume.name -ne 'seatsync_seatsync-db' -or
        @($config.volumes.PSObject.Properties).Count -ne 1 -or $volume.external -eq $true -or $mountedVolumes.Count -ne 1 -or
        $mountedVolumes[0].source -ne 'seatsync-db' -or $db.image -ne 'postgres:16.6' -or
        $db.environment.POSTGRES_DB -ne 'seatsync' -or $db.environment.POSTGRES_USER -ne 'seatsync') {
        throw 'The Compose configuration is not the expected default local demo. No data was deleted.'
    }
    Write-Host 'This will stop SeatSync demo services and permanently delete volume seatsync_seatsync-db.'
    Write-Host 'Any notes or bookings stored in the demo database will be lost.'
    $confirmation = Read-Host 'Type DELETE seatsync_seatsync-db to continue'
    if ($confirmation -cne 'DELETE seatsync_seatsync-db') { Write-Host 'Cancelled; no data was deleted.'; exit 1 }
    & docker @composeArgs down --volumes
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose failed; inspect its output before retrying.' }
} finally { Pop-Location }
