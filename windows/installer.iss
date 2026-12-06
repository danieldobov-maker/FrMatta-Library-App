; Installer for FrMattaBooksLibrary (كتابات الأب متى المسكين ومجلة مرقس)
#define AppName "FrMattaBooksLibrary"
#define AppTitle "كتابات الأب متى المسكين ومجلة مرقس"
#ifndef AppVersion
  #define AppVersion "3.0"
#endif

[Setup]
AppId={{6B0F4D2E-8C1A-4F7B-9E3D-5A2C7F1B9D40}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppTitle} {#AppVersion}
AppPublisher=St Mark
DefaultDirName={autopf}\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
OutputDir=output
OutputBaseFilename=FrMattaBooksLibrarySetup-{#AppVersion}
SetupIconFile=build\icon.ico
UninstallDisplayIcon={app}\FrMattaBooksLibrary.exe
UninstallDisplayName={#AppTitle}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
CloseApplications=yes

[Tasks]
Name: "desktopicon"; Description: "Desktop shortcut / اختصار على سطح المكتب"; GroupDescription: "Shortcuts:"

[Files]
Source: "dist\FrMattaBooksLibrary\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
Source: "data\library.db"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#AppTitle}"; Filename: "{app}\FrMattaBooksLibrary.exe"
Name: "{autodesktop}\{#AppTitle}"; Filename: "{app}\FrMattaBooksLibrary.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\FrMattaBooksLibrary.exe"; Description: "Start the library now / تشغيل البرنامج الآن"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
Type: files; Name: "{app}\config.json"

[Code]
var
  ModePage: TInputOptionWizardPage;
  DataPage: TInputDirWizardPage;

function GuessLibraryData(): String;
begin
  if DirExists(ExpandConstant('{src}\LibraryData')) then
    Result := ExpandConstant('{src}\LibraryData')
  else if DirExists(ExpandConstant('{commonpf32}\FrMattaBooksLib\LibraryData')) then
    Result := ExpandConstant('{commonpf32}\FrMattaBooksLib\LibraryData')
  else if DirExists(ExpandConstant('{commonpf}\FrMattaBooksLib\LibraryData')) then
    Result := ExpandConstant('{commonpf}\FrMattaBooksLib\LibraryData')
  else
    Result := '';
end;

procedure InitializeWizard;
var
  Guess: String;
begin
  Guess := GuessLibraryData();
  ModePage := CreateInputOptionPage(wpSelectDir,
    'Books source / مصدر الكتب',
    'How should the program open the books? / كيف يفتح البرنامج الكتب؟',
    'Search works without internet in both modes. / البحث يعمل بدون إنترنت في الحالتين.',
    True, False);
  ModePage.Add('Offline: use the LibraryData folder on this computer' + #13#10 +
               'بدون إنترنت: استخدام مجلد LibraryData الموجود على الجهاز');
  ModePage.Add('Online: download each book from Google Drive the first time it is opened' + #13#10 +
               'أونلاين: تنزيل الكتاب من جوجل درايف عند فتحه لأول مرة وحفظه على الجهاز');
  if Guess <> '' then
    ModePage.SelectedValueIndex := 0
  else
    ModePage.SelectedValueIndex := 1;

  DataPage := CreateInputDirPage(ModePage.ID,
    'LibraryData folder / مجلد LibraryData',
    'Where is the LibraryData folder? / أين يوجد مجلد LibraryData؟',
    'Choose the LibraryData folder (it contains the "Fr Matta" and "Markos" folders).' + #13#10 +
    'اختر مجلد LibraryData (يحتوي على فولدر Fr Matta وفولدر Markos).',
    False, '');
  DataPage.Add('');
  if Guess <> '' then
    DataPage.Values[0] := Guess
  else
    DataPage.Values[0] := 'C:\LibraryData';
end;

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := (PageID = DataPage.ID) and (ModePage.SelectedValueIndex <> 0);
end;

function NextButtonClick(CurPageID: Integer): Boolean;
begin
  Result := True;
  if (CurPageID = DataPage.ID) and not DirExists(AddBackslash(DataPage.Values[0]) + 'Fr Matta') then
    Result := MsgBox('This folder does not contain a "Fr Matta" folder. Continue anyway?' + #13#10 +
                     'هذا المجلد لا يحتوي على فولدر Fr Matta. هل تريد المتابعة؟',
                     mbConfirmation, MB_YESNO) = IDYES;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  Mode, Path: String;
  Lines: TArrayOfString;
begin
  if CurStep = ssPostInstall then
  begin
    if ModePage.SelectedValueIndex = 0 then
    begin
      Mode := 'offline';
      Path := RemoveBackslashUnlessRoot(DataPage.Values[0]);
    end
    else
    begin
      Mode := 'online';
      Path := '';
    end;
    StringChangeEx(Path, '\', '\\', True);
    StringChangeEx(Path, '"', '\"', True);
    SetArrayLength(Lines, 1);
    Lines[0] := '{"mode": "' + Mode + '", "libraryData": "' + Path + '"}';
    SaveStringsToUTF8File(ExpandConstant('{app}\config.json'), Lines, False);
  end;
end;
