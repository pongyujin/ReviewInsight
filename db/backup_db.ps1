# review_insight DB backup + restore check (PowerShell)
# Run:  powershell -ExecutionPolicy Bypass -File C:\work\db\backup_db.ps1
# 1) dump review_insight -> db\review_insight_backup.sql
# 2) append: user02 requests moved to restore time (so "today 10/10" shows on any day)
# 3) restore into temp DB ri_verify, compare row counts, drop ri_verify
$ErrorActionPreference = "Stop"
$bin  = "C:\Program Files\MariaDB 11.4\bin"
$out  = "C:\work\db\review_insight_backup.sql"
$tmp  = "$env:TEMP\ri_verify.sql"
$sec  = Read-Host "MariaDB root password" -AsSecureString
$env:MYSQL_PWD = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
try {
    & "$bin\mariadb-dump.exe" --skip-ssl -u root --default-character-set=utf8mb4 --databases review_insight `
        --single-transaction --routines --add-drop-database --result-file=$out
    if ($LASTEXITCODE -ne 0) { throw "dump failed" }

    $tail = @"

-- ---------------------------------------------------------------
-- Demo: user02 has used today's 10 analysis requests.
-- The limit counts requests from today, so move them to restore time.
-- ---------------------------------------------------------------
USE review_insight;
UPDATE ANALYSIS_HISTORY SET REQ_DT = NOW(), DONE_DT = NOW() WHERE USER_ID = 'user02';
"@
    [IO.File]::AppendAllText($out, $tail, (New-Object Text.UTF8Encoding($false)))

    # restore copy into ri_verify
    $txt = [IO.File]::ReadAllText($out)
    $txt = $txt.Replace('`review_insight`', '`ri_verify`').Replace('USE review_insight;', 'USE ri_verify;')
    [IO.File]::WriteAllText($tmp, $txt, (New-Object Text.UTF8Encoding($false)))
    & "$bin\mariadb.exe" --skip-ssl -u root --default-character-set=utf8mb4 -e "source $($tmp.Replace('\','/'))"
    if ($LASTEXITCODE -ne 0) { throw "restore failed" }

    $q = "SELECT t, a.n AS original, b.n AS restored, IF(a.n=b.n,'OK','DIFF') AS chk FROM ("
    $tables = "USERS","PRODUCTS","REVIEWS","ANALYSIS_HISTORY","ANALYSIS_RESULTS","ANALYSIS_ITEMS","ANALYSIS_EVIDENCE","WATCHLIST","ASK_HISTORY"
    $q = ($tables | ForEach-Object { "SELECT '$_' t, (SELECT COUNT(*) FROM review_insight.$_) n1, (SELECT COUNT(*) FROM ri_verify.$_) n2" }) -join " UNION ALL "
    $q = "SELECT t, n1 AS original, n2 AS restored, IF(n1=n2,'OK','DIFF') AS chk FROM ($q) x;" +
         " SELECT COUNT(*) AS user02_today FROM ri_verify.ANALYSIS_HISTORY WHERE USER_ID='user02' AND REQ_DT >= CURDATE();" +
         " DROP DATABASE ri_verify;"
    & "$bin\mariadb.exe" --skip-ssl -u root --default-character-set=utf8mb4 -t -e $q
    Write-Host ("backup file: {0} ({1:N0} bytes)" -f $out, (Get-Item $out).Length)
}
finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    Remove-Item $tmp -ErrorAction SilentlyContinue
}
