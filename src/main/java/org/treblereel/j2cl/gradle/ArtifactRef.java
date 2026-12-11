package org.treblereel.j2cl.gradle;

import java.io.Serializable;

import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;

/** A resolved artifact reduced to what the compile request needs; serializable for the configuration cache. */
public record ArtifactRef(String componentId, String group, String name, String version, String classifier,
                          String file) implements Serializable {

    public static ArtifactRef of(ResolvedArtifactResult artifact) {
        ComponentIdentifier id = artifact.getId().getComponentIdentifier();
        String file = artifact.getFile().getAbsolutePath();
        if (id instanceof ModuleComponentIdentifier module) {
            return new ArtifactRef(id.getDisplayName(), module.getGroup(), module.getModule(), module.getVersion(),
                    classifier(module.getModule(), module.getVersion(), artifact.getFile().getName()), file);
        }
        return new ArtifactRef(id.getDisplayName(), null, null, null, null, file);
    }

    /** {@code name-version-classifier.ext} → {@code classifier}; null when the file has none or another name. */
    static String classifier(String name, String version, String fileName) {
        String prefix = name + "-" + version;
        int dot = fileName.lastIndexOf('.');
        String base = dot < 0 ? fileName : fileName.substring(0, dot);
        if (base.startsWith(prefix + "-") && base.length() > prefix.length() + 1) {
            return base.substring(prefix.length() + 1);
        }
        return null;
    }
}
