Unicode true
Name "Mica preflight fixture"
OutFile "${PREFLIGHT_EXE}"
RequestExecutionLevel user
SilentInstall silent

!include LogicLib.nsh
!include FileFunc.nsh
!include MUI2.nsh
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "SimpChinese"

!define APP_EXECUTABLE_FILENAME "Mica.exe"
!include "${MICA_INSTALLER_INCLUDE}"
!insertmacro customHeader

Section
  ${GetParameters} $R0
  ${GetOptions} $R0 "/fixture=" $R1
  IfErrors missingFixture
  StrCmp $R1 "" missingFixture
  Push $R1
  Call micaCheckFiles
  SetErrorLevel 0
  Goto done
  missingFixture:
    SetErrorLevel 87
  done:
SectionEnd
