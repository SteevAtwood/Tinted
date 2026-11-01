package dev.tinted.engine.model;

/** Where the text came from. The engine carries this value and never branches on it. */
public enum Source {
  CLIPBOARD,
  CLI,
  PROXY
}
