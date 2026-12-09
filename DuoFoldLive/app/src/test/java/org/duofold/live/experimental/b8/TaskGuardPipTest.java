package org.duofold.live.experimental.b8;
import org.junit.Test;
import static org.junit.Assert.*;

public class TaskGuardPipTest {
 private static final int[] ROOTS={10,20},DISPLAYS={0,0},TYPES={1,1};
 private static final boolean[] VISIBLE={true,true};
 @Test public void pinnedPictureInPictureRootDoesNotBreakExclusivity(){
  assertTrue(TaskGuard.destinationVisible(10,0,true,ROOTS,DISPLAYS,VISIBLE,TYPES,new int[]{1,2}));
 }
 @Test public void anotherVisibleFullscreenAppStillBreaksExclusivity(){
  assertFalse(TaskGuard.destinationVisible(10,0,true,ROOTS,DISPLAYS,VISIBLE,TYPES,new int[]{1,1}));
  assertFalse(TaskGuard.destinationVisible(10,0,true,ROOTS,DISPLAYS,VISIBLE,TYPES));
 }
 @Test public void selectedRootMustStillBeVisibleAndPresent(){
  assertFalse(TaskGuard.destinationVisible(10,0,false,ROOTS,DISPLAYS,VISIBLE,TYPES,new int[]{1,2}));
  assertFalse(TaskGuard.destinationVisible(30,0,true,ROOTS,DISPLAYS,VISIBLE,TYPES,new int[]{1,2}));
  assertFalse(TaskGuard.destinationVisible(10,0,true,ROOTS,DISPLAYS,VISIBLE,TYPES,new int[]{1}));
 }
}
