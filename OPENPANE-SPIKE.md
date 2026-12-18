# LibreOffice engine (spike merged to master for v0.5.0, 2026-12-19)
OpenPane v0.1.8 pinned. Fork: https://github.com/zabania064-sudo/OpenPane (parent JackCaow/OpenPane)
OpenPaneMaven.zip SHA256 7f9bea9489f7286818a4b3c4d7459ae655d1034b75ffd97994293298a30b7e16
AARs in libs/ (gitignored): openpane-preview/runtime/ffi-0.1.8.aar + material3-android-1.3.1, material-icons-core-android-1.7.6, material-ripple-android-1.7.0
Licenses: wrapper Apache-2.0, LibreOfficeKit MPL-2.0, notices in libs/openpane-0.1.8/
v0.5: DOCX/XLSX/PPTX auto-launch LibreOffice (:office process, killed on close);
sandboxed WebView engine is fallback. Monitor kept: PSS via
Debug.getMemoryInfo().totalPss + /proc/self/status VmRSS cross-check (the old
ActivityManager.getProcessMemoryInfo poll can be throttled/stale), export to
Downloads/GryShelf via MediaStore + share intent. No INTERNET permission.
Kill criteria: PSS>700MB normal doc / >1.2GB spike, cold open>8s, crash/LMK, memory not reclaiming, network bytes change.
Pass: PSS<=450MB, warm open<=4s, faithful DOCX, PPTX not jumbled.
Device verification pending Director screenshot/log verdict.
