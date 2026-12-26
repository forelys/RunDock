param([switch]$CheckOnly, [switch]$WithDocker)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'PowerShell 7 required' }
$bin = Split-Path (Get-Command mysqld.exe).Source
$base = Split-Path $bin
$dir = Join-Path ([IO.Path]::GetTempPath()) ("rundock-" + [guid]::NewGuid().ToString('N'))
$data = Join-Path $dir data
$init = Join-Path $dir bootstrap.sql
$admin = [guid]::NewGuid().ToString('N')
$password = [guid]::NewGuid().ToString('N')
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$listener.Start()
$port = $listener.LocalEndpoint.Port
$listener.Stop()
$server = $null
$vars = 'MYSQL_PWD','RUNDOCK_DB_URL','RUNDOCK_DB_USER','RUNDOCK_DB_PASSWORD','RUNDOCK_MYSQL_TEST','RUNDOCK_INTEGRATION'
$prior = @{}
foreach ($key in $vars) { $prior[$key] = [Environment]::GetEnvironmentVariable($key) }
Push-Location (Split-Path $PSScriptRoot)
try {
    New-Item -ItemType Directory -Path $dir | Out-Null
    & "$bin/mysqld.exe" --no-defaults --initialize-insecure "--basedir=$base" "--datadir=$data" --console
    if ($LASTEXITCODE) { throw 'MySQL initialization failed' }
    @"
ALTER USER 'root'@'localhost' IDENTIFIED BY '$admin';
CREATE DATABASE rundock_it;
CREATE USER 'rundock'@'127.0.0.1' IDENTIFIED BY '$password';
GRANT CREATE, SELECT, INSERT, UPDATE ON rundock_it.* TO 'rundock'@'127.0.0.1';
"@ | Set-Content -LiteralPath $init -Encoding ascii
    $options = @('--no-defaults', "--basedir=`"$base`"", "--datadir=`"$data`"", "--port=$port",
        '--bind-address=127.0.0.1', '--mysqlx=OFF', '--skip-log-bin', "--init-file=`"$init`"")
    $server = Start-Process -FilePath "$bin/mysqld.exe" -ArgumentList $options -PassThru -WindowStyle Hidden
    $env:MYSQL_PWD = $password
    $env:RUNDOCK_DB_URL = "jdbc:mysql://127.0.0.1:$port/rundock_it?sslMode=REQUIRED&connectTimeout=3000&socketTimeout=5000"
    $env:RUNDOCK_DB_USER = 'rundock'
    $env:RUNDOCK_DB_PASSWORD = $password
    $env:RUNDOCK_MYSQL_TEST = 'true'
    $env:RUNDOCK_INTEGRATION = if ($WithDocker) { 'true' } else { $null }
    $ready = $false
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Seconds 1
        if ($server.HasExited) { throw 'MySQL stopped during startup' }
        & "$bin/mysql.exe" --no-defaults --host=127.0.0.1 "--port=$port" --user=rundock --database=rundock_it --execute='SELECT VERSION(), DATABASE()' 2>$null
        if (!$LASTEXITCODE) { $ready = $true; break }
    }
    if (!$ready) { throw 'Cannot reach isolated MySQL' }
    $env:MYSQL_PWD = $null
    if (!$CheckOnly) {
        & mvn.cmd -B -ntp -o package
        if ($LASTEXITCODE) { throw 'Maven failed' }
    }
} finally {
    if ($server -and !$server.HasExited) {
        $env:MYSQL_PWD = $admin
        & "$bin/mysqladmin.exe" --no-defaults --host=127.0.0.1 "--port=$port" --user=root shutdown
        if (!$server.WaitForExit(15000)) { $server.Kill($true); $server.WaitForExit() }
    }
    foreach ($key in $vars) { [Environment]::SetEnvironmentVariable($key, $prior[$key]) }
    Pop-Location
    $resolved = (Resolve-Path -LiteralPath $dir).Path
    if ($resolved -eq $dir -and (Split-Path $resolved -Leaf) -match '^rundock-[0-9a-f]{32}$' -and
        !(Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Where-Object { $_.CommandLine -like "*$data*" })) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
