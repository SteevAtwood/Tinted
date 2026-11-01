package dev.tinted.engine.detection;

import java.util.List;

/** Finds candidate secrets. A detector reports matches and never chooses an action. */
public interface Detector {
  String id();

  List<RawMatch> detect(CharSequence text);
}
