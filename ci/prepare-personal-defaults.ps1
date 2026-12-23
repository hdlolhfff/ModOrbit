$ErrorActionPreference = 'Stop'

if ($env:DEFAULTS_ASSET_ID -notmatch '^[1-9][0-9]*$') {
    throw 'A numeric ID for the reviewed private defaults asset is required.'
}
if ($env:GITHUB_REPOSITORY -cne 'hdlolhfff/ModOrbit' -or $env:GITHUB_API_URL -cne 'https://api.github.com') {
    throw 'Personal defaults require the original repository on GitHub.com.'
}
$private = gh api "repos/$env:GITHUB_REPOSITORY" --jq .private
if ($LASTEXITCODE -ne 0 -or $private -ne 'true') {
    throw 'Personal defaults require a verified private repository.'
}

New-Item -ItemType Directory -Force work | Out-Null
$archive = 'work/defaults-input.zip'
$url = "$env:GITHUB_API_URL/repos/$env:GITHUB_REPOSITORY/releases/assets/$env:DEFAULTS_ASSET_ID"
try {
    curl.exe --fail --silent --show-error --location --max-redirs 3 --proto '=https' --proto-redir '=https' --max-filesize 17000000 --output $archive --header "Authorization: Bearer $env:GH_TOKEN" --header 'Accept: application/octet-stream' $url
    if ($LASTEXITCODE -ne 0) { throw 'Could not read the private defaults input.' }
    python ci/prepare-defaults.py work/defaults --reviewed-zip $archive
    if ($LASTEXITCODE -ne 0) { throw 'The personal defaults did not pass input validation.' }
} finally {
    if (Test-Path -LiteralPath $archive) { Remove-Item -LiteralPath $archive }
}
'MODORBIT_PERSONAL_INPUT=true' | Add-Content -LiteralPath $env:GITHUB_ENV
