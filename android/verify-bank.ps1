<#
.SYNOPSIS
    只读核对 APK 里的内置题库与仓库网页原始题库是否逐字一致。
.DESCRIPTION
    用法：构建完成后执行本脚本。与 Gradle 使用相同的 seed 标记，只比较原文，
    不重新序列化 JSON，不忽略空白、行尾、大小写或额外的字节顺序标记。
    仅在校验通过后解析题目并按语种统计，题数及轮数不依赖当前题库规模。
    不解压文件到磁盘，不读取设备数据，也不会安装 APK。
.PARAMETER ApkPath
    待检查的 APK 文件。默认检查脚本同目录下 app 工程生成的调试包。
    手动传入相对路径时，以调用者当前目录为准。
.EXAMPLE
    .\android\verify-bank.ps1
.EXAMPLE
    .\android\verify-bank.ps1 -ApkPath '.\android\app\build\outputs\apk\release\app-release-unsigned.apk'
.OUTPUTS
    成功时输出英文统计并以 0 退出；文件缺失、内容不一致或解析异常时以 1 退出。
#>
[CmdletBinding()]
param(
    [string] $ApkPath = (Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $utf8 = [System.Text.UTF8Encoding]::new($false, $true)
    $page = Join-Path (Split-Path -Parent $PSScriptRoot) 'AI玩具对话题库.html'
    if (-not (Test-Path -LiteralPath $page -PathType Leaf)) {
        throw 'Source HTML not found.'
    }
    if (-not (Test-Path -LiteralPath $ApkPath -PathType Leaf)) {
        throw "APK not found: $ApkPath"
    }

    # 输入只允许严格的 UTF-8。保持捕获组内的全部字符，包括首尾换行。
    $html = $utf8.GetString([System.IO.File]::ReadAllBytes($page))
    $blocks = [regex]::Matches($html, '<script id="seed" type="application/json">([\s\S]*?)</script>')
    if ($blocks.Count -ne 1) {
        throw 'Expected exactly one HTML seed block.'
    }
    $raw = $blocks[0].Groups[1].Value
    $byteCount = $utf8.GetByteCount($raw)

    # 直接打开最终安装包，避免误把中间目录中的新题库当成实际已经打包的版本。
    $resolved = (Resolve-Path -LiteralPath $ApkPath).ProviderPath
    $archive = [System.IO.Compression.ZipFile]::OpenRead($resolved)
    try {
        $entries = @($archive.Entries | Where-Object { $_.FullName -ceq 'assets/bank.json' })
        if ($entries.Count -ne 1) {
            throw 'Expected exactly one assets/bank.json entry in the APK.'
        }
        if ($entries[0].Length -ne $byteCount) {
            throw 'APK bank size differs from the HTML seed. Rebuild the APK.'
        }
        $stream = $entries[0].Open()
        try {
            # 禁止自动探测编码；解码器不剥离 BOM，序数比较能发现大小写和换行差异。
            $reader = [System.IO.StreamReader]::new($stream, $utf8, $false)
            try {
                if (-not [string]::Equals($reader.ReadToEnd(), $raw, [StringComparison]::Ordinal)) {
                    throw 'APK bank content differs from the HTML seed. Rebuild the APK.'
                }
            } finally {
                $reader.Dispose()
            }
        } finally {
            $stream.Dispose()
        }
    } finally {
        $archive.Dispose()
    }

    # 按网页逐轮朗读的规则，仅把每道题原文中的非空行计为一轮，排除中文对照。
    $seed = ConvertFrom-Json -InputObject $raw
    $questions = $seed.data.q
    if ($questions -isnot [array] -or $questions.Count -eq 0) {
        throw 'Invalid or empty question list.'
    }
    $groups = @($questions | Group-Object -Property lang | Sort-Object -Property Name)
    $totalTurns = 0
    $totalQuick = 0
    $summary = foreach ($group in $groups) {
        $turns = 0
        $quick = 0
        foreach ($question in $group.Group) {
            $turns += @($question.prompt -split '\r\n|\n|\r' | Where-Object { $_.Trim().Length -gt 0 }).Count
            if ($question.quick) { $quick++ }
        }
        $totalTurns += $turns
        $totalQuick += $quick
        'Language {0}: {1} questions, {2} turns, {3} quick tests' -f $group.Name, $group.Count, $turns, $quick
    }
    Write-Output "Verified assets/bank.json: $byteCount UTF-8 bytes match the HTML seed."
    Write-Output ('Total: {0} questions, {1} turns, {2} languages, {3} quick tests' -f $questions.Count, $totalTurns, $groups.Count, $totalQuick)
    Write-Output $summary
} catch {
    [Console]::Error.WriteLine("Question bank verification failed: $($_.Exception.Message)")
    exit 1
}
exit 0
