# Keeps an agent inside one job folder and records every file it asks for. Exit code 2 blocks the call.
$ErrorActionPreference = 'Stop'
function Deny($why) { [Console]::Error.WriteLine("Blocked: $why"); exit 2 }
try {
  $reader = New-Object IO.StreamReader([Console]::OpenStandardInput(), [Text.Encoding]::UTF8)
  $in = $reader.ReadToEnd() | ConvertFrom-Json
  $project = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
  $tool = [string]$in.tool_name
  if ($tool -notin 'Read', 'Write') { Deny "$tool is not allowed" }
  if (-not $in.tool_input.file_path) { Deny 'no file named' }
  $path = [IO.Path]::GetFullPath([string]$in.tool_input.file_path)
  $folder = Split-Path $path
  $root = Join-Path $project 'jobs'
  if ($path.StartsWith((Join-Path $project 'jobs-test') + '\', 'OrdinalIgnoreCase')) { $root = Join-Path $project 'jobs-test' } # the filled test copy
  $parts = $folder.Substring([Math]::Min($folder.Length, $root.Length)).Trim('\') -split '\\'
  if (-not $path.StartsWith($root + '\', 'OrdinalIgnoreCase') -or $parts.Count -ne 2 -or -not (Test-Path -LiteralPath (Join-Path $folder 'job.json'))) { Deny 'outside the job folder' }
  $name = Split-Path $path -Leaf
  if ($tool -eq 'Write' -and $name -ne 'answer.json') { Deny 'only answer.json may be written' }
  if ($tool -eq 'Read' -and $name -notmatch '^(instructions\.md|job\.json|schema\.json|spans\.json|case\.json|issues\.json|work\.json|answer\.json|law-\d+\.txt|page-\d+\.png)$') { Deny 'not a job file' }

  # The first folder an agent opens is the only one it gets.
  $agent = [string]$in.agent_id
  if (-not $agent) { Deny 'no agent id' }
  $bindDir = Join-Path $root '.bound'
  New-Item -ItemType Directory -Force $bindDir | Out-Null
  $bind = Join-Path $bindDir ($agent -replace '[^A-Za-z0-9_-]', '_')
  if (Test-Path -LiteralPath $bind) { if ((Get-Content -LiteralPath $bind -Raw).Trim() -ne $folder) { Deny 'this agent already has another job' } }
  else { try { [IO.File]::WriteAllText($bind, $folder) } catch { Start-Sleep -Milliseconds 100; if ((Get-Content -LiteralPath $bind -Raw).Trim() -ne $folder) { Deny 'this agent already has another job' } } }
  # An agent may open several files at once, so wait a moment if another call is writing the log.
  $line = "{0:o} {1} {2} {3}" -f [DateTime]::UtcNow, $agent, $tool, $name
  for ($try = 1; ; $try++) {
    try { [IO.File]::AppendAllText((Join-Path $folder 'opened.log'), $line + [Environment]::NewLine, (New-Object Text.UTF8Encoding $false)); break }
    catch { if ($try -ge 40) { throw }; Start-Sleep -Milliseconds (Get-Random -Minimum 15 -Maximum 60) }
  }
  exit 0
} catch { Deny "guard failed: $($_.Exception.Message)" }
