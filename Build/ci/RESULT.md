# CI-Ergebnis DroidAgent

Commit 493f3a7 · 2026-12-06 11:41 UTC · Android 14 Emulator (Pixel 6)

**Status: FEHLGESCHLAGEN**

App läuft nach dem Start (kein Absturz).

Standard-Assistent: ja (com.bollshii.droidagent)
Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz.

tests=22 failures=1 errors=0 skipped=2 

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

## Fehler
```
    <failure>java.lang.AssertionError: Werkzeuge nicht erreichbar:
at org.junit.Assert.fail(Assert.java:89)
at org.junit.Assert.assertTrue(Assert.java:42)
at com.bollshii.droidagent.RemoteControlTest.serviceServesTools(DeviceTests.kt:249)
</failure>
  </testcase>
  <testcase name="toolSchemasBuildWithSdk" classname="com.bollshii.droidagent.ToolsTest" time="0.58" />
  <testcase name="fileRoundTrip" classname="com.bollshii.droidagent.ToolsTest" time="2.935" />
  <testcase name="shellLogcatDeviceApps" classname="com.bollshii.droidagent.ToolsTest" time="1.86" />
  <testcase name="invalidInputIsReportedAsError" classname="com.bollshii.droidagent.ToolsTest" time="0.001" />
  <testcase name="allTabsRender" classname="com.bollshii.droidagent.UiTest" time="13.973" />
  <testcase name="renderLauncherIcon" classname="com.bollshii.droidagent.UiTest" time="4.22" />
  <testcase name="codeAndMarkdownAreNotReadAloud" classname="com.bollshii.droidagent.VoiceTests" time="0.006" />
```
