; On uninstall, remove the "start with Windows" entry the app wrote (value name = app id)
!macro customUnInstall
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "com.festivosespana.app"
!macroend
