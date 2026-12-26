#requires -Version 7.0
param(
    [string]$Maven = 'mvn',
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
if ((Get-Location).Path -ne (Split-Path -Parent $PSScriptRoot)) {
    throw '请从 ecommerce-cs-agent 仓库根目录执行验收。'
}

$temp = (New-Item -ItemType Directory -Force -Path 'target/harness').FullName
$env:TEMP = $env:TMP = $temp
$env:MAVEN_OPTS = "$env:MAVEN_OPTS -XX:-UsePerfData -Dfile.encoding=UTF-8 `"-Djava.io.tmpdir=$temp`""
$mavenArgs = @('-B', '-ntp', "-Dmaven.repo.local=$temp/m2", "-Dmaven.repo.local.tail=$HOME/.m2/repository")
if ($Offline) { $mavenArgs += '-o' }

Write-Host '== lint =='
$sources = (Get-ChildItem -Path src -Recurse -File -Filter *.java).FullName
javac -J-XX:-UsePerfData --release 17 -encoding UTF-8 '-Xlint:all,-auxiliaryclass' -Werror -d target/harness/lint @sources
if ($LASTEXITCODE) { throw 'javac lint failed' }

Write-Host '== test =='
& $Maven @mavenArgs test
if ($LASTEXITCODE) { throw 'mvn test failed' }
$classpath = 'target/test-classes' + [IO.Path]::PathSeparator + 'target/classes'
java -XX:-UsePerfData '-Dfile.encoding=UTF-8' -cp $classpath com.csagent.workflow.SlotFillChecks
if ($LASTEXITCODE) { throw 'SlotFillChecks failed' }
$load = java -XX:-UsePerfData '-Dfile.encoding=UTF-8' -cp target/classes com.csagent.perf.ConcurrentLoadTest
$load
# 压测入口在异常计数非零时也会正常退出。
if ($LASTEXITCODE -or !($load -match '异常/空回复：0$')) { throw 'ConcurrentLoadTest failed' }

Write-Host '== build =='
& $Maven @mavenArgs package
if ($LASTEXITCODE) { throw 'mvn package failed' }
