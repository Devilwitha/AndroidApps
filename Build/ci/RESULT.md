# CI-Ergebnis DroidAgent

Commit 13a906d · 2026-12-04 08:43 UTC · Android 14 Emulator (Pixel 6)

**Status: FEHLGESCHLAGEN**

App läuft nach dem Start (kein Absturz).

Standard-Assistent: ja (com.bollshii.droidagent)
Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz.

tests=19 failures=1 errors=0 skipped=2 

- ApiTest.realAgentCreatesFile
- ApiTest.agentLoopReachesApi
- ApiTest.invalidKeyIsRejectedByApi
- ClaudeCodeTermuxTest.claudeCodeRunsInTermux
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

## Fehler
```
    <failure>java.lang.AssertionError: Failed: assertExists.
Reason: Expected exactly '1' node but could not find any node that satisfies: (Text + EditableText contains 'Claude API' (ignoreCase: false))

at androidx.compose.ui.test.SemanticsNodeInteraction.fetchOneOrThrow(SemanticsNodeInteraction.kt:178)
at androidx.compose.ui.test.SemanticsNodeInteraction.fetchOneOrThrow$default(SemanticsNodeInteraction.kt:150)
at androidx.compose.ui.test.SemanticsNodeInteraction.assertExists(SemanticsNodeInteraction.kt:125)
at androidx.compose.ui.test.SemanticsNodeInteraction.assertExists$default(SemanticsNodeInteraction.kt:124)
at com.bollshii.droidagent.UiTest.allTabsRender(DeviceTests.kt:178)
</failure>
  </testcase>
  <testcase name="renderLauncherIcon" classname="com.bollshii.droidagent.UiTest" time="7.8" />
  <testcase name="codeAndMarkdownAreNotReadAloud" classname="com.bollshii.droidagent.VoiceTests" time="0.008" />
  <testcase name="wakeWordIsRecognizedInManySpellings" classname="com.bollshii.droidagent.VoiceTests" time="0.011" />
```
