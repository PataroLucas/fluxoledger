package app;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class RunsOptionsTest {
  @Test void defaultsAndValidLimits() {
    assertEquals(20, RunsOptions.parse(new String[]{"runs"}).limit());
    assertEquals(1, RunsOptions.parse(new String[]{"runs", "--limit", "1"}).limit());
    assertEquals(100, RunsOptions.parse(new String[]{"runs", "--limit", "100"}).limit());
  }

  @Test void acceptsBeforeWithOtherFlagsInEitherOrder() {
    var anchor=java.util.UUID.fromString("00000000-0000-0000-0000-000000000001");
    assertEquals(anchor,RunsOptions.parse(new String[]{"runs","--limit","3","--before",anchor.toString()}).before());
    var options=RunsOptions.parse(new String[]{"runs","--before",anchor.toString(),"--limit","7"});
    assertEquals(anchor,options.before());
    assertEquals(7,options.limit());
  }

  @Test void rejectsInvalidFlagsAndLimits() {
    for (String[] args : new String[][]{
        {"runs", "--unknown", "5"}, {"runs", "--limit"}, {"runs", "--limit", "0"},
        {"runs", "--limit", "101"}, {"runs", "--limit", "many"}, {"runs", "--limit", "5", "--limit", "6"},
        {"runs", "--before"}, {"runs", "--before", "nope"},
        {"runs", "--before", "1-1-1-1-1"},
        {"runs", "--before", "00000000-0000-0000-0000-000000000001", "--before", "00000000-0000-0000-0000-000000000002"}
    }) assertThrows(IllegalArgumentException.class, () -> RunsOptions.parse(args));
  }
}
