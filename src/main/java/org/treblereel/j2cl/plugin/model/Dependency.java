package org.treblereel.j2cl.plugin.model;

import java.util.Collection;

public interface Dependency {

    Collection<Dependency> getDependencies();

    boolean isSourceMapped();

    String getHash();

    String key();

    String groupId();

    String artifactId();

    String version();

}
