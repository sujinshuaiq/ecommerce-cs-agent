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
if (Test-Path -LiteralPath .git) {
    # 只检查 Git 索引，避免读取本地运行配置或将命中内容写入终端。
    $blocked = git ls-files -- .idea/workspace.xml .env '.env.*' ':(exclude).env.example'
    if ($LASTEXITCODE -or $blocked) { throw '请检查 Git 索引，不得跟踪本地工作区配置或环境文件。' }
    git grep --cached -q -I -E 'sk-[[:alnum:]_-]{20,}' --
    if ($LASTEXITCODE -eq 0) { throw 'Git 索引中疑似包含模型密钥，已停止验收。' }
    if ($LASTEXITCODE -ne 1) { throw 'Git 索引检查失败。' }
}
$sources = (Get-ChildItem -Path src -Recurse -File -Filter *.java).FullName
javac -J-XX:-UsePerfData --release 17 -encoding UTF-8 '-Xlint:all,-auxiliaryclass' -Werror -d target/harness/lint @sources
if ($LASTEXITCODE) { throw 'javac lint failed' }

Write-Host '== test =='
# 固定模拟买家，避免本地 CLI 切换账号影响回归用例。
$env:CS_DEMO_BUYER = 'demo-a'
$env:CS_DESK_URL = ''
$env:RAG_THRESHOLD = ''
$testStarted = [DateTime]::UtcNow
& $Maven @mavenArgs test
if ($LASTEXITCODE) { throw 'mvn test failed' }
# 只统计本次 Maven 生成的报告。跳过用例时 Maven 也可能返回 0。
$executed = 0
foreach ($report in Get-ChildItem -Path 'target/surefire-reports' -File -Filter 'TEST-*.xml') {
    if ($report.LastWriteTimeUtc -lt $testStarted) { continue }
    $xml = [System.Xml.XmlDocument]::new()
    $xml.XmlResolver = $null
    $xml.Load($report.FullName)
    $suite = $xml.DocumentElement
    foreach ($field in 'tests', 'failures', 'errors', 'skipped') {
        $value = $suite.GetAttribute($field)
        if ($suite.LocalName -ne 'testsuite' -or $value -notmatch '^[0-9]+$') {
            throw "$($report.Name) 无有效 $field 计数，请核对本轮 Surefire 报告"
        }
        if ($field -eq 'tests') { $executed += [int]$value }
        elseif ([int]$value -ne 0) {
            throw "$($report.Name) $field 预期 0，实际 $value。检查该套件并重跑 pwsh -NoProfile -File ./harness/verify.ps1"
        }
    }
}
if ($executed -eq 0) { throw '本轮 Surefire 测试数为 0 或未生成新报告，请检查测试发现与跳过配置' }
Write-Host "Surefire 通过 $executed 项，无失败、错误或跳过"

$evaluation = 'target/harness/eval'
javac -J-XX:-UsePerfData --release 17 -encoding UTF-8 '-Xlint:all' -Werror -cp target/classes -d $evaluation harness/QualityEvaluation.java
if ($LASTEXITCODE) { throw 'QualityEvaluation compilation failed' }
$classpath = $evaluation + [IO.Path]::PathSeparator + 'target/classes'
java -XX:-UsePerfData '-Dfile.encoding=UTF-8' '-Dcs.desk.testDir=target/harness/test-desk' -cp $classpath QualityEvaluation
if ($LASTEXITCODE) { throw 'QualityEvaluation failed' }
$load = java -XX:-UsePerfData '-Dfile.encoding=UTF-8' '-Dcs.desk.testDir=target/harness/test-desk' -cp target/classes com.csagent.perf.ConcurrentLoadTest
$load
# 压测入口在异常计数非零时也会正常退出。
if ($LASTEXITCODE -or !($load -match '异常/空回复：0$')) { throw 'ConcurrentLoadTest failed' }

Write-Host '== build =='
& $Maven @mavenArgs package
if ($LASTEXITCODE) { throw 'mvn package failed' }
