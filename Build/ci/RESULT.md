# CI-Ergebnis DroidAgent

Commit b8f5be2 · 2026-12-07 18:30 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

App läuft nach dem Start (kein Absturz).

Standard-Assistent: ja (com.bollshii.droidagent)
Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz.

tests=25 failures=0 errors=0 skipped=3 

- ApiTest.realAgentCreatesFile
- ApiTest.imageRequestReachesApi
- ApiTest.agentLoopReachesApi
- ApiTest.invalidKeyIsRejectedByApi
- ChatsTest.realChatContinuesAfterRestart
- ChatsTest.sessionSwitchesChats
- ChatsTest.storeKeepsChats
- ClaudeCodeTermuxTest.claudeCodeRunsInTermux
- ImagesTest.loadScalesAndEncodes
- RemoteControlTest.serviceServesTools
- ToolsTest.toolSchemasBuildWithSdk
- ToolsTest.fileRoundTrip
- ToolsTest.shellLogcatDeviceApps
- ToolsTest.invalidInputIsReportedAsError
- UiTest.allTabsRender
- UiTest.renderLauncherIcon
- VoiceTests.codeAndMarkdownAreNotReadAloud
- VoiceTests.wakeWordIsRecognizedInManySpellings
- VoiceTests.ordinaryTalkDoesNotWakeTheAssistant
- VoiceTests.listNumbersDoNotCutSentences
- VoiceTests.wakeWordServiceStartsAndStops
- VoiceTests.restartIsPlannedDaysAheadAtTheChosenHour
- VoiceTests.autoModeIsTheDefault
- VoiceTests.speakerFinishesSpeaking
- VoiceTests.streamedTextIsSpokenSentenceBySentence
