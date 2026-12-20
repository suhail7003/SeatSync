$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$jar = Join-Path $PSScriptRoot 'maven-wrapper.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    $tempJar = "$jar.$PID.tmp"
    try {
        Invoke-WebRequest -Uri 'https://repo.maven.apache.org/maven2/org/apache/maven/wrapper/maven-wrapper/3.3.2/maven-wrapper-3.3.2.jar' -OutFile $tempJar
        Move-Item -LiteralPath $tempJar -Destination $jar -Force
    } finally {
        if (Test-Path -LiteralPath $tempJar) { Remove-Item -LiteralPath $tempJar -Force }
    }
}
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
& $java "-Dmaven.multiModuleProjectDirectory=$root" -classpath $jar org.apache.maven.wrapper.MavenWrapperMain -f (Join-Path $root 'api/pom.xml') @args
exit $LASTEXITCODE
