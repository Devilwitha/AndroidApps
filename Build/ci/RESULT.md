# CI-Ergebnis DroidAgent

Commit 9130f0a · 2026-12-03 10:43 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

App läuft nach dem Start (kein Absturz).

Standard-Assistent: ja (com.bollshii.droidagent)
Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz.

tests=18 failures=0 errors=0 skipped=1 

- ApiTest.realAgentCreatesFile
- ApiTest.agentLoopReachesApi
- ApiTest.invalidKeyIsRejectedByApi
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
