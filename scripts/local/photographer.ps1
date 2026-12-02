param([Parameter(ValueFromRemainingArguments = $true)][string[]] $ApplicationArguments)
$ErrorActionPreference = 'Stop'
$photographerJar = if ($env:PHOTOGRAPHER_JAR) { $env:PHOTOGRAPHER_JAR } else { Join-Path $PSScriptRoot 'focusstack.jar' }
$photographerJava = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
if (-not (Test-Path -LiteralPath $photographerJar -PathType Leaf)) {
    throw 'Place focusstack.jar beside this launcher, or set PHOTOGRAPHER_JAR.'
}
$photographerPreviousPreference = $ErrorActionPreference
try {
    $ErrorActionPreference = 'Continue'
    $photographerVersion = (& $photographerJava -version 2>&1 | Out-String)
} finally { $ErrorActionPreference = $photographerPreviousPreference }
if ($LASTEXITCODE -ne 0 -or $photographerVersion -notmatch 'version "(\d+)' -or [int]$Matches[1] -lt 25) {
    throw 'Java 25 or newer is required. Install Java or configure JAVA_HOME.'
}
if (-not $env:PHOTOGRAPHER_DATA_DIR) { $env:PHOTOGRAPHER_DATA_DIR = Join-Path $PSScriptRoot 'data' }
New-Item -ItemType Directory -Path $env:PHOTOGRAPHER_DATA_DIR -Force | Out-Null
$photographerSuppliedPassword = [bool]$env:FOCUSSTACK_SECURITY_ADMIN_PASSWORD
try {
    if (-not $photographerSuppliedPassword) {
        $photographerSecret = Read-Host 'Local admin password' -AsSecureString
        $photographerPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($photographerSecret)
        try { $env:FOCUSSTACK_SECURITY_ADMIN_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($photographerPointer) }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($photographerPointer) }
    }
    Write-Host 'Open http://127.0.0.1:8080 and sign in as admin.'
    & $photographerJava '-jar' $photographerJar '--spring.profiles.active=local' @ApplicationArguments
    $photographerExit = $LASTEXITCODE
} finally {
    if (-not $photographerSuppliedPassword) { Remove-Item Env:FOCUSSTACK_SECURITY_ADMIN_PASSWORD -ErrorAction SilentlyContinue }
    if ($photographerSecret) { $photographerSecret.Dispose() }
}
exit $photographerExit
