<#
  FrMattaBooksLibrary - set up the offline version as a local IIS web site.
  Run as administrator (Setup-IIS.bat does that).

  .\Setup-IIS.ps1                 site on port 8090, this computer only
  .\Setup-IIS.ps1 -Port 80 -Lan   port 80, and open the firewall for the local network
  .\Setup-IIS.ps1 -Remove         remove the site
#>
param([int]$Port = 8090, [switch]$Lan, [switch]$Remove, [string]$SiteName = "FrMattaBooksLibrary")
$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Pool = $SiteName
function Say($en, $ar) { Write-Host $en -ForegroundColor Cyan; Write-Host $ar -ForegroundColor Cyan }

if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
  Say "Please run as administrator (use Setup-IIS.bat)." "شغّل الملف كمسؤول (استخدم Setup-IIS.bat)."
  exit 1
}

# 1. IIS itself
$os = Get-CimInstance Win32_OperatingSystem
if (-not (Get-Service W3SVC -ErrorAction SilentlyContinue)) {
  Say "Installing IIS..." "جارٍ تثبيت IIS..."
  if ($os.ProductType -ne 1) {
    Install-WindowsFeature Web-Server, Web-Mgmt-Console | Out-Null
  } else {
    Enable-WindowsOptionalFeature -Online -NoRestart -All -FeatureName IIS-WebServerRole, IIS-WebServer, IIS-ManagementConsole | Out-Null
  }
}
Import-Module WebAdministration

if ($Remove) {
  if (Test-Path "IIS:\Sites\$SiteName") { Remove-Website $SiteName }
  if (Test-Path "IIS:\AppPools\$Pool") { Remove-WebAppPool $Pool }
  Get-NetFirewallRule -DisplayName $SiteName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
  Say "The site was removed." "تم حذف الموقع."
  exit 0
}

# 2. The module that starts the program for IIS
$mods = (Get-WebGlobalModule).Name
if ($mods -contains "httpPlatformHandler") {
  Say "Using HttpPlatformHandler." "سيتم استخدام HttpPlatformHandler."
} elseif ($mods -contains "AspNetCoreModuleV2") {
  Say "Using the ASP.NET Core Module." "سيتم استخدام ASP.NET Core Module."
  @'
<?xml version="1.0" encoding="utf-8"?>
<configuration>
  <system.webServer>
    <handlers>
      <add name="aspNetCore" path="*" verb="*" modules="AspNetCoreModuleV2" resourceType="Unspecified" />
    </handlers>
    <aspNetCore processPath=".\FrMattaBooksLibrary.exe" arguments="--server" hostingModel="OutOfProcess"
                startupTimeLimit="60" stdoutLogEnabled="false" />
  </system.webServer>
</configuration>
'@ | Set-Content -Encoding UTF8 (Join-Path $Here "web.config")
} else {
  Say "IIS needs the free Microsoft module HttpPlatformHandler. Install it, then run this again:" `
      "يحتاج IIS إلى إضافة HttpPlatformHandler المجانية من مايكروسوفت. ثبّتها ثم شغّل هذا الملف مرة أخرى:"
  Write-Host "  https://www.iis.net/downloads/microsoft/httpplatformhandler" -ForegroundColor Yellow
  Start-Process "https://www.iis.net/downloads/microsoft/httpplatformhandler"
  exit 1
}

# 3. Find LibraryData (beside this folder)
$lib = @("$Here\LibraryData", "$Here\..\LibraryData", "$Here\..\..\LibraryData") |
       Where-Object { Test-Path (Join-Path $_ "Fr Matta") } | Select-Object -First 1
if ($lib) { $lib = (Resolve-Path $lib).Path; Say "LibraryData: $lib" "مجلد LibraryData: $lib" }
else { Say "WARNING: no LibraryData folder found beside the program." "تنبيه: لم يُعثر على مجلد LibraryData بجوار البرنامج." }

# 4. Application pool + site
if (-not (Test-Path "IIS:\AppPools\$Pool")) { New-WebAppPool $Pool | Out-Null }
Set-ItemProperty "IIS:\AppPools\$Pool" managedRuntimeVersion ""
Set-ItemProperty "IIS:\AppPools\$Pool" processModel.idleTimeout ([TimeSpan]::Zero)
if (Test-Path "IIS:\Sites\$SiteName") { Remove-Website $SiteName }
New-Website -Name $SiteName -Port $Port -PhysicalPath $Here -ApplicationPool $Pool | Out-Null

# 5. Permissions for the site's account
$acct = "IIS AppPool\$Pool"
New-Item -ItemType Directory -Force (Join-Path $Here "UserData") | Out-Null
icacls $Here /grant "${acct}:(OI)(CI)RX" /T /Q | Out-Null
icacls (Join-Path $Here "UserData") /grant "${acct}:(OI)(CI)M" /T /Q | Out-Null
if ($lib) { icacls $lib /grant "${acct}:(OI)(CI)RX" /T /Q | Out-Null }

# 6. Local network (optional)
if ($Lan) {
  Get-NetFirewallRule -DisplayName $SiteName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
  New-NetFirewallRule -DisplayName $SiteName -Direction Inbound -Protocol TCP -LocalPort $Port -Action Allow -Profile Domain,Private | Out-Null
}

Start-Website $SiteName
$url = "http://localhost:$Port/"
Say "Done. The library is at $url" "تم. المكتبة تعمل على العنوان $url"
if ($Lan) { Say "Other computers: http://$($env:COMPUTERNAME):$Port/" "من أجهزة أخرى: http://$($env:COMPUTERNAME):$Port/" }
Start-Process $url
