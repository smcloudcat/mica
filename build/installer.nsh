; Check the files the old uninstaller must move BEFORE it starts moving them.
; A viewer can share read/write but deny rename. This does not mean Mica is running.
; Use an existing handle only: no writes, no rename/delete, no process termination.
!macro micaCheckFile name
  StrCpy $1 "$0\${name}"
  ; GENERIC_WRITE | DELETE, share read/write/delete, OPEN_EXISTING.
  System::Call 'kernel32::CreateFileW(w r1, i 0x40010000, i 7, p 0, i 3, i 0, p 0) p.r2 ?e'
  Pop $3
  ${If} $2 P= -1
    ${If} $3 != 2 ; ERROR_FILE_NOT_FOUND: fresh install or different runtime
    ${AndIf} $3 != 3 ; ERROR_PATH_NOT_FOUND
      Goto micaBlocked
    ${EndIf}
  ${Else}
    System::Call 'kernel32::CloseHandle(p r2)'
  ${EndIf}
!macroend

!macro customHeader
  LangString micaBusy ${LANG_SIMPCHINESE} "文件正被占用，无法替换：$\r$\n$1$\r$\n$\r$\n请正常退出 Mica，并关闭正在查看该文件的程序。解除占用后点“重试”，或点“取消”保留当前安装。$\r$\nWindows 错误：$3"
  LangString micaBusy ${LANG_ENGLISH} "This file is in use and cannot be replaced:$\r$\n$1$\r$\n$\r$\nExit Mica normally and close any programs viewing this file. Retry when it is free, or cancel to keep the current installation.$\r$\nWindows error: $3"
  LangString micaAccess ${LANG_SIMPCHINESE} "无法访问安装文件：$\r$\n$1$\r$\n$\r$\n请检查文件权限和安装目录后重试。$\r$\nWindows 错误：$3"
  LangString micaAccess ${LANG_ENGLISH} "Cannot access the installation file:$\r$\n$1$\r$\n$\r$\nCheck the file permissions and installation folder before retrying.$\r$\nWindows error: $3"

  !ifdef BUILD_UNINSTALLER
    Function un.micaCheckFiles
  !else
    Function micaCheckFiles
  !endif
    Exch $0
    Push $1
    Push $2
    Push $3
    StrCmp $0 "" micaChecked
    micaRetry:
      !insertmacro micaCheckFile "${APP_EXECUTABLE_FILENAME}"
      !insertmacro micaCheckFile "resources\app.asar"
      !insertmacro micaCheckFile "resources\default_app.asar"
      !insertmacro micaCheckFile "resources\mihomo\mihomo.exe"
      !insertmacro micaCheckFile "resources.pak"
      !insertmacro micaCheckFile "icudtl.dat"
      !insertmacro micaCheckFile "ffmpeg.dll"
      Goto micaChecked
    micaBlocked:
      DetailPrint "Mica preflight: $1 (Win32 $3)"
      IfSilent micaCancel
      ${If} $3 == 32
      ${OrIf} $3 == 33
        MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "$(micaBusy)" /SD IDCANCEL IDRETRY micaRetry
      ${Else}
        MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "$(micaAccess)" /SD IDCANCEL IDRETRY micaRetry
      ${EndIf}
    micaCancel:
      SetErrorLevel $3
      Quit
    micaChecked:
      Pop $3
      Pop $2
      Pop $1
      Pop $0
      ClearErrors
  FunctionEnd
!macroend

; Use electron-builder's supported override instead of its process-name / force-kill loop.
; The actual old folder can differ from the chosen destination (including /D=).
!macro customCheckAppRunning
  !ifdef BUILD_UNINSTALLER
    Push "$INSTDIR"
    Call un.micaCheckFiles
  !else
    Push "$INSTDIR"
    Call micaCheckFiles
    Push $4
    ReadRegStr $4 SHELL_CONTEXT "${INSTALL_REGISTRY_KEY}" InstallLocation
    ${If} $4 != $INSTDIR
      Push $4
      Call micaCheckFiles
    ${EndIf}
    ${If} $installMode == "all"
      ReadRegStr $4 HKCU "${INSTALL_REGISTRY_KEY}" InstallLocation
      Push $4
      Call micaCheckFiles
    ${EndIf}
    Pop $4
    ClearErrors
  !endif
!macroend

; Assisted elevated installs skip the ordinary check in installSection.nsh.
!macro customInit
  ${If} ${UAC_IsInnerInstance}
    !insertmacro customCheckAppRunning
  ${EndIf}
!macroend

; Silent un.onInit runs before initMultiUser. Recheck the resolved directory.
!macro customUnInstall
  ${If} ${Silent}
    Push "$INSTDIR"
    Call un.micaCheckFiles
  ${EndIf}
  ReadRegStr $0 SHELL_CONTEXT "Software\Classes\Mica.Url\shell\open\command" ""
  ${If} $0 == '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\" -- $\"%1$\"'
    DeleteRegValue SHELL_CONTEXT "Software\RegisteredApplications" "Mica"
    DeleteRegKey SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica"
    DeleteRegKey SHELL_CONTEXT "Software\Classes\Mica.Url"
  ${EndIf}
!macroend

!macro customInstall
  DetailPrint "Mica uses isolated Chromium tabs and a local, browser-only proxy."
  ; Advertise only supported web protocols. Windows owns the user's default choice.
  WriteRegStr SHELL_CONTEXT "Software\Classes\Mica.Url" "" "Mica web link"
  WriteRegStr SHELL_CONTEXT "Software\Classes\Mica.Url" "URL Protocol" ""
  WriteRegStr SHELL_CONTEXT "Software\Classes\Mica.Url\DefaultIcon" "" '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\",0'
  WriteRegStr SHELL_CONTEXT "Software\Classes\Mica.Url\shell\open\command" "" '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\" -- $\"%1$\"'
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica" "" "Mica"
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\DefaultIcon" "" '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\",0'
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\shell\open\command" "" '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\"'
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\Capabilities" "ApplicationName" "Mica"
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\Capabilities" "ApplicationDescription" "Mica web browser"
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\Capabilities" "ApplicationIcon" '$\"$INSTDIR\${APP_EXECUTABLE_FILENAME}$\",0'
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\Capabilities\URLAssociations" "http" "Mica.Url"
  WriteRegStr SHELL_CONTEXT "Software\Clients\StartMenuInternet\Mica\Capabilities\URLAssociations" "https" "Mica.Url"
  WriteRegStr SHELL_CONTEXT "Software\RegisteredApplications" "Mica" "Software\Clients\StartMenuInternet\Mica\Capabilities"
!macroend
