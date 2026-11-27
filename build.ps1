param([switch]$Test)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Push-Location $PSScriptRoot
try {
    $asmVersion = '9.11.1'
    New-Item -ItemType Directory -Force lib,build/classes,build/runtime,build/fat,build/tests | Out-Null
    foreach ($artifact in @('asm','asm-commons','asm-tree')) {
        $target = Join-Path $PSScriptRoot "lib/$artifact-$asmVersion.jar"
        $url = "https://repo.maven.apache.org/maven2/org/ow2/asm/$artifact/$asmVersion/$artifact-$asmVersion.jar"
        if (!(Test-Path -LiteralPath $target)) {
            Invoke-WebRequest -Uri $url -OutFile $target
        }
        $expected = ([string](Invoke-WebRequest -Uri "$url.sha256").Content).Trim().Split(' ')[0]
        $actual = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash
        if ($actual -ine $expected) { throw "Dependency hash mismatch: $artifact" }
    }
    $cp = ((Get-ChildItem lib/*.jar).FullName -join [IO.Path]::PathSeparator)
    & javac --release 8 -encoding UTF-8 -d build/runtime src/main/java/dev/jarguard/StringRuntime.java
    if ($LASTEXITCODE -ne 0) { throw 'Runtime compilation failed' }
    & javac --release 17 -encoding UTF-8 -cp $cp -d build/classes src/main/java/dev/jarguard/JarGuard.java
    if ($LASTEXITCODE -ne 0) { throw 'Tool compilation failed' }
    Copy-Item build/runtime/dev/jarguard/StringRuntime.class build/classes/dev/jarguard/ -Force
    foreach ($dependency in (Get-ChildItem lib/*.jar)) {
        Push-Location build/fat
        try { & jar xf $dependency.FullName } finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw 'Dependency extraction failed' }
    }
    # Remove module descriptors of dependencies; the CLI is a classpath application.
    Get-ChildItem build/fat -Recurse -Filter module-info.class | Remove-Item -Force
    Copy-Item build/classes/* build/fat -Recurse -Force
    Copy-Item THIRD-PARTY-NOTICES.txt build/fat/META-INF/ -Force
    & jar --create --file jar-guard.jar --main-class dev.jarguard.JarGuard -C build/fat .
    if ($LASTEXITCODE -ne 0) { throw 'Packaging failed' }
    if ($Test) {
        & javac --release 17 -encoding UTF-8 -cp "build/classes$([IO.Path]::PathSeparator)$cp" -d build/tests src/test/java/dev/jarguard/IntegrationTest.java
        if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed' }
        & java -Xverify:all -cp "build/tests$([IO.Path]::PathSeparator)build/classes$([IO.Path]::PathSeparator)$cp" dev.jarguard.IntegrationTest
        if ($LASTEXITCODE -ne 0) { throw 'Tests failed' }
        & javac --release 17 -encoding UTF-8 -d build/license examples/license/LicenseVerifier.java examples/license/LicenseIssuer.java examples/license/LicenseSelfTest.java
        if ($LASTEXITCODE -ne 0) { throw 'License compilation failed' }
        & java -Xverify:all -cp build/license dev.jarguard.examples.license.LicenseSelfTest
        if ($LASTEXITCODE -ne 0) { throw 'License tests failed' }
    }
    Write-Host "Built $PSScriptRoot/jar-guard.jar"
} finally { Pop-Location }
