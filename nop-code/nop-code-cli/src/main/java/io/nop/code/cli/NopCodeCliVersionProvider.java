package io.nop.code.cli;

import picocli.CommandLine;

/**
 * Version comes from the jar manifest ({@code Implementation-Version}); running from classes
 * (no manifest) reports {@code dev}. No version literal is kept in the source.
 */
public class NopCodeCliVersionProvider implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
        String version = NopCodeCliMain.class.getPackage().getImplementationVersion();
        if (version == null || version.isEmpty()) {
            version = "dev";
        }
        return new String[]{"nop-code " + version};
    }
}
