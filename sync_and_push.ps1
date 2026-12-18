﻿﻿﻿﻿﻿﻿﻿# اسکریپت یک‌کلیکی همگام‌سازی آپدیت‌های پایتون (شامل پلاگین‌های /selfdev) به پروژه APK
param(
    [string]$Source = "C:\win_agent",
    [switch]$GitPush
)

[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Set-Location $PSScriptRoot

$pyArgs = @("sync_python_updates.py", "--source", $Source)
if ($GitPush) {
    $pyArgs += "--git-push"
}

python @pyArgs
