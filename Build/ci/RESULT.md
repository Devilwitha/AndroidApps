# CI-Ergebnis DroidAgent

Commit 121cc7f · 2026-12-06 12:54 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

App läuft nach dem Start (kein Absturz).

Standard-Assistent: ja (com.bollshii.droidagent)
Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz.

tests=22 failures=0 errors=0 skipped=2 

- ApiTest.realAgentCreatesFile
- ApiTest.imageRequestReachesApi
- ApiTest.agentLoopReachesApi
- ApiTest.invalidKeyIsRejectedByApi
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
