package com.jaworski.serialprotocol.configuration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Tells the operator at start-up that the standalone profile keeps everything in memory. */
@Component
@Profile("standalone")
public class StandaloneModeNotice {

  private static final Logger LOG = LoggerFactory.getLogger(StandaloneModeNotice.class);

  @EventListener(ApplicationReadyEvent.class)
  public void announce() {
    LOG.warn("Standalone mode: in-memory H2, all data and password changes are lost when the application stops");
  }
}
