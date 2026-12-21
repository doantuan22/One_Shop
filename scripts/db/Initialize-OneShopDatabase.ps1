<#
.SYNOPSIS
  Initializes a NEW OneShop MySQL 8 database (schema + reference data + optional first admin / demo data / test fixture).

.DESCRIPTION
  Creates the target database (utf8mb4 / utf8mb4_0900_ai_ci) if it does not yet exist, refuses a non-empty database,
  then runs database/schema/01_schema.sql and the requested seed scripts in order, stopping at the first error.
  Uses the mysql CLI if available on PATH (or standard MySQL Server install locations); otherwise falls back to
  scripts/db/MySqlScriptRunner.java with mysql-connector-j from ~/.m2.

  The database password is read from $env:MYSQL_PWD or $env:DB_PASSWORD (never from command-line arguments).

  -Mode Production : schema + roles + first administrator (needs -AdminEmail/-AdminFullName/-AdminPasswordHash)
  -Mode Demo       : schema + roles + demo catalog/branches/demo accounts (needs -SeedPasswordHash)
  -Mode Empty      : schema + roles only
  -Mode Test       : schema + the automated-test fixture (database name must be oneshop*_test)

  A BCrypt hash is produced with scripts/db/New-PasswordHash.ps1.

.EXAMPLE
  $env:DB_PASSWORD = '...'
  .\scripts\db\Initialize-OneShopDatabase.ps1 -Server localhost -Port 3306 -User root -Database oneshop -Mode Production `
      -AdminEmail owner@example.com -AdminUserName admin -AdminFullName "Owner" -AdminPasswordHash '<bcrypt>'
#>
param(
  [string]$Server = 'localhost',
  [int]$Port = 3306,
  [Parameter(Mandatory)][string]$User,
  [Parameter(Mandatory)][string]$Database,
  [ValidateSet('Production','Demo','Empty','Test')][string]$Mode = 'Empty',
  [string]$AdminEmail, [string]$AdminUserName = 'admin', [string]$AdminFullName, [string]$AdminPasswordHash,
  [string]$SeedPasswordHash,
  [switch]$UseSsl
)
$ErrorActionPreference = 'Stop'

$password = if ($env:MYSQL_PWD) { $env:MYSQL_PWD } elseif ($env:DB_PASSWORD) { $env:DB_PASSWORD } else { $null }
if (-not $password) { throw 'Set MYSQL_PWD or DB_PASSWORD environment variable first.' }
if ($Database -notmatch '^[A-Za-z0-9_]+$') { throw 'Database name may only contain letters, digits and underscore.' }

switch ($Mode) {
  'Production' {
    foreach ($v in 'AdminEmail','AdminFullName','AdminPasswordHash') {
      if (-not (Get-Variable $v -ValueOnly)) { throw "-$v is required in Production mode" }
    }
  }
  'Demo' {
    if (-not $SeedPasswordHash) { throw '-SeedPasswordHash is required in Demo mode' }
  }
  'Test' {
    if ($Database -notmatch '^oneshop[A-Za-z0-9_]*_test$') { throw 'Test mode needs a database named oneshop*_test' }
  }
}

$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')

# Locate mysql CLI or fallback to Java + mysql-connector-j
$mysqlCmd = Get-Command mysql -ErrorAction SilentlyContinue
$mysqlExe = if ($mysqlCmd) { $mysqlCmd.Source } else {
  Get-ChildItem 'C:\Program Files\MySQL\MySQL Server *\bin\mysql.exe' -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
}

$runnerJava = Join-Path $PSScriptRoot 'MySqlScriptRunner.java'
$connectorJar = $null
if (-not $mysqlExe) {
  $m2Root = Join-Path $env:USERPROFILE '.m2\repository\com\mysql\mysql-connector-j'
  if (Test-Path $m2Root) {
    $connectorJar = Get-ChildItem $m2Root -Recurse -Filter 'mysql-connector-j-*.jar' |
      Where-Object { $_.Name -notmatch '-(sources|javadoc)\.jar$' } |
      Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
  }
  if (-not $connectorJar) {
    throw 'Neither mysql CLI nor ~/.m2 mysql-connector-j jar was found. Install MySQL client or run .\mvnw.cmd dependency:resolve first.'
  }
}

function Format-SqlLiteral([string]$val) {
  return "'" + ($val.Replace('\', '\\').Replace("'", "''")) + "'"
}

function Invoke-MySqlQuery([string]$dbName, [string]$sqlQuery, [hashtable]$vars = @{}) {
  $prevPwd = $env:MYSQL_PWD
  $env:MYSQL_PWD = $password
  try {
    if ($mysqlExe) {
      $prefix = "SET NAMES utf8mb4;"
      foreach ($k in $vars.Keys) {
        $prefix += " SET @$k = $(Format-SqlLiteral $vars[$k]);"
      }
      $cliArgs = @('-h', $Server, '-P', "$Port", '-u', $User, '--default-character-set=utf8mb4', '-N', '-B')
      if ($UseSsl) { $cliArgs += '--ssl-mode=REQUIRED' }
      if ($dbName) { $cliArgs += $dbName }
      $cliArgs += @('-e', "$prefix $sqlQuery")
      $out = & $mysqlExe @cliArgs
      if ($LASTEXITCODE -ne 0) { throw "mysql exited with code $LASTEXITCODE" }
      return ($out -join "`n").Trim()
    } else {
      $javaArgs = @('-cp', $connectorJar, $runnerJava, '--host', $Server, '--port', "$Port", '--user', $User)
      if ($dbName) { $javaArgs += @('--db', $dbName) } else { $javaArgs += @('--db', '-') }
      if ($UseSsl) { $javaArgs += '--ssl' }
      foreach ($k in $vars.Keys) { $javaArgs += @('--var', "$k=$($vars[$k])") }
      $javaArgs += @('--query', $sqlQuery)
      $out = & java @javaArgs
      if ($LASTEXITCODE -ne 0) { throw "MySqlScriptRunner exited with code $LASTEXITCODE" }
      return ($out | Select-Object -Skip 1) -join "`n"
    }
  } finally {
    if ($null -eq $prevPwd) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $prevPwd }
  }
}

function Invoke-MySqlFile([string]$dbName, [string]$filePath, [hashtable]$vars = @{}) {
  $prevPwd = $env:MYSQL_PWD
  $env:MYSQL_PWD = $password
  try {
    if ($mysqlExe) {
      $prefix = "SET NAMES utf8mb4;`n"
      foreach ($k in $vars.Keys) {
        $prefix += "SET @$k = $(Format-SqlLiteral $vars[$k]);`n"
      }
      $cliArgs = @('-h', $Server, '-P', "$Port", '-u', $User, '--default-character-set=utf8mb4')
      if ($UseSsl) { $cliArgs += '--ssl-mode=REQUIRED' }
      $cliArgs += $dbName

      $psi = [System.Diagnostics.ProcessStartInfo]::new($mysqlExe)
      $psi.Arguments = ($cliArgs | ForEach-Object { '"' + ($_ -replace '"', '\"') + '"' }) -join ' '
      $psi.UseShellExecute = $false
      $psi.RedirectStandardInput = $true
      $psi.RedirectStandardOutput = $true
      $psi.RedirectStandardError = $true
      $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
      $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8

      $proc = [System.Diagnostics.Process]::Start($psi)
      $utf8NoBom = [System.Text.UTF8Encoding]::new($false)
      $prefixBytes = $utf8NoBom.GetBytes($prefix)
      $fileBytes = [System.IO.File]::ReadAllBytes($filePath)
      $proc.StandardInput.BaseStream.Write($prefixBytes, 0, $prefixBytes.Length)
      $proc.StandardInput.BaseStream.Write($fileBytes, 0, $fileBytes.Length)
      $proc.StandardInput.BaseStream.Close()

      $stdout = $proc.StandardOutput.ReadToEnd()
      $stderr = $proc.StandardError.ReadToEnd()
      $proc.WaitForExit()
      if ($stdout) { Write-Host $stdout.TrimEnd() }
      if ($proc.ExitCode -ne 0) {
        throw "mysql failed on $filePath (exit code $($proc.ExitCode)): $stderr"
      }
    } else {
      $javaArgs = @('-cp', $connectorJar, $runnerJava, '--host', $Server, '--port', "$Port", '--user', $User, '--db', $dbName)
      if ($UseSsl) { $javaArgs += '--ssl' }
      foreach ($k in $vars.Keys) { $javaArgs += @('--var', "$k=$($vars[$k])") }
      $javaArgs += @('--file', $filePath)
      & java @javaArgs
      if ($LASTEXITCODE -ne 0) { throw "MySqlScriptRunner failed on $filePath (exit code $LASTEXITCODE)" }
    }
  } finally {
    if ($null -eq $prevPwd) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $prevPwd }
  }
}

$schemaExists = Invoke-MySqlQuery $null "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = $(Format-SqlLiteral $Database);"
if ([int]$schemaExists -eq 0) {
  Write-Host "0/3 creating database $Database (utf8mb4 / utf8mb4_0900_ai_ci)"
  Invoke-MySqlQuery $null "CREATE DATABASE ``$Database`` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" | Out-Null
} else {
  $tableCount = Invoke-MySqlQuery $null "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = $(Format-SqlLiteral $Database);"
  if ([int]$tableCount -gt 0) {
    throw "Database '$Database' already contains $tableCount table(s). Refusing to overwrite a non-empty database."
  }
}

Write-Host "1/3 schema -> $Database"
Invoke-MySqlFile $Database (Join-Path $root 'database\schema\01_schema.sql')

if ($Mode -eq 'Test') {
  Write-Host '2/2 test fixture (6 branches, 8 sample orders, roles, accounts)'
  Invoke-MySqlFile $Database (Join-Path $root 'database\test\test_fixture_seed.sql')
  Write-Host 'Done.'
  return
}

Write-Host '2/3 reference data'
Invoke-MySqlFile $Database (Join-Path $root 'database\seed\01_reference_data.sql')

switch ($Mode) {
  'Production' {
    Write-Host '3/3 first administrator'
    Invoke-MySqlFile $Database (Join-Path $root 'database\seed\02_bootstrap_admin.sql') @{
      AdminEmail        = $AdminEmail
      AdminUserName     = $AdminUserName
      AdminFullName     = $AdminFullName
      AdminPasswordHash = $AdminPasswordHash
    }
  }
  'Demo' {
    Write-Host '3/3 demo data'
    Invoke-MySqlFile $Database (Join-Path $root 'database\seed\20_demo_data.sql') @{
      SeedPasswordHash = $SeedPasswordHash
    }
    Invoke-MySqlFile $Database (Join-Path $root 'database\seed\30_demo_product_groups.sql')
    Invoke-MySqlFile $Database (Join-Path $root 'database\seed\99_validate_demo_data.sql')
  }
  default {
    Write-Host '3/3 nothing more (Empty mode)'
  }
}
Write-Host 'Done.'
