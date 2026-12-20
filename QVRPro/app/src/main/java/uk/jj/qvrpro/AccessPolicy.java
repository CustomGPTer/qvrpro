// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

/** Decisions shared by the provider, authenticated work and private recording publication. */
final class AccessPolicy {
  private AccessPolicy() {}

  static boolean providerRead(boolean sameApp, boolean shareUri, boolean validShare,
      boolean androidReadGrant, boolean unlocked) {
    if (shareUri) return validShare && (sameApp || androidReadGrant);
    return sameApp && unlocked;
  }

  static boolean currentSession(boolean authorised, long authorisedGeneration, long currentGeneration,
      boolean unlocked) {
    return authorised && unlocked && authorisedGeneration == currentGeneration;
  }

  static boolean privateOutput(boolean capturedPrivate, boolean passwordEnabled, boolean privateSetting) {
    return capturedPrivate || passwordEnabled || privateSetting;
  }
}
