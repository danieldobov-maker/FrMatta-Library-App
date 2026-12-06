; Installer for FrMattaBooksLibrary — ONLINE version (books from Google Drive)
#define AppName "FrMattaBooksLibrary"
#define AppTitle "كتابات الأب متى المسكين ومجلة مرقس"
#ifndef AppVersion
  #define AppVersion "3.1"
#endif

[Setup]
AppId={{6B0F4D2E-8C1A-4F7B-9E3D-5A2C7F1B9D40}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppTitle} {#AppVersion} (Online)
AppPublisher=St Mark
DefaultDirName={autopf}\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
OutputDir=output
OutputBaseFilename=FrMattaBooksLibrary-Online-Setup-{#AppVersion}
SetupIconFile=build\icon.ico
UninstallDisplayIcon={app}\FrMattaBooksLibrary.exe
UninstallDisplayName={#AppTitle} (Online)
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
CloseApplications=yes

[Messages]
WelcomeLabel2=النسخة الأونلاين: البحث يعمل بدون إنترنت، وكل كتاب يُنزَّل من جوجل درايف عند فتحه لأول مرة ويُحفظ على الجهاز.%n%nOnline version: search works offline; each book is downloaded from Google Drive the first time it is opened.

[Tasks]
Name: "desktopicon"; Description: "Desktop shortcut / اختصار على سطح المكتب"; GroupDescription: "Shortcuts:"

[Files]
Source: "dist\FrMattaBooksLibrary\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
Source: "data\library.db"; DestDir: "{app}"; Flags: ignoreversion
Source: "edition-online.json"; DestDir: "{app}"; DestName: "edition.json"; Flags: ignoreversion

[InstallDelete]
Type: files; Name: "{app}\config.json"

[Icons]
Name: "{autoprograms}\{#AppTitle}"; Filename: "{app}\FrMattaBooksLibrary.exe"
Name: "{autodesktop}\{#AppTitle}"; Filename: "{app}\FrMattaBooksLibrary.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\FrMattaBooksLibrary.exe"; Description: "Start the library now / تشغيل البرنامج الآن"; Flags: nowait postinstall skipifsilent
