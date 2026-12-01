package com.aiproject.aiassitant.module.knowledge.service;

import java.util.List;

/** User preference. Resolved evidence identifiers are always created by the server. */
public record VersionSelection(String mode,List<String> versionIds) {
    public static VersionSelection follow(){return new VersionSelection("FOLLOW_ACTIVE",List.of());}
    public VersionSelection {
        mode=mode==null?"FOLLOW_ACTIVE":mode.toUpperCase(java.util.Locale.ROOT);
        versionIds=versionIds==null?List.of():List.copyOf(versionIds);
    }
    public boolean pinned(){return "PINNED".equals(mode);}
}
