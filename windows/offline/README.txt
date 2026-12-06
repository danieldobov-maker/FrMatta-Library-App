كتابات الأب متى المسكين ومجلة مرقس — النسخة بدون إنترنت
FrMattaBooksLibrary — Offline version
==========================================================

١) التشغيل العادي
   ضع فولدر FrMattaBooksLibrary بجوار فولدر LibraryData، مثلًا:
       D:\Library\LibraryData
       D:\Library\FrMattaBooksLibrary
   (أو ضع فولدر LibraryData داخل فولدر البرنامج)
   ثم شغّل FrMattaBooksLibrary.exe — تفتح المكتبة في المتصفح الافتراضي (Chrome أو Edge).
   زر «إغلاق» يوقف البرنامج، ويتوقف تلقائيًا بعد ٥ دقائق من إغلاق صفحات المتصفح.
   لا يحتاج تثبيتًا ولا إنترنت. الإعدادات تُحفظ في فولدر UserData بجوار البرنامج.

٢) كموقع ويب محلي على IIS (اختياري)
   شغّل Setup-IIS.bat (يطلب صلاحية المسؤول). يقوم بـ:
     - تثبيت IIS إذا لم يكن مثبتًا
     - إنشاء موقع اسمه FrMattaBooksLibrary على المنفذ 8090
     - إعطاء الصلاحيات اللازمة لفولدر البرنامج وفولدر LibraryData
   ثم افتح: http://localhost:8090/
   يحتاج IIS إلى إضافة HttpPlatformHandler المجانية من مايكروسوفت
   (السكربت يفتح صفحة تنزيلها إذا لم تكن مثبتة):
       https://www.iis.net/downloads/microsoft/httpplatformhandler

   خيارات (من PowerShell كمسؤول داخل فولدر البرنامج):
       .\Setup-IIS.ps1 -Port 80          منفذ آخر
       .\Setup-IIS.ps1 -Lan              السماح لأجهزة الشبكة المحلية بفتح الموقع
       .\Setup-IIS.ps1 -Remove           حذف الموقع
   في وضع الموقع: الإعدادات وزر الإغلاق مخفية، والبحث وفتح الكتب يعملان من أي متصفح.

----------------------------------------------------------
1) Normal use: put this folder next to LibraryData and run FrMattaBooksLibrary.exe.
   It opens in your default browser. No install, no internet.
2) IIS web site (optional): run Setup-IIS.bat as administrator, then open
   http://localhost:8090/  (needs the free HttpPlatformHandler IIS module).
