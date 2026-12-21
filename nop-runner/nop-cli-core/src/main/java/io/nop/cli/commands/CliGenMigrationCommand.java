/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.gen.MigrationChangeGenerator;
import io.nop.db.migration.gen.MigrationGenerationResult;
import io.nop.orm.model.OrmModel;
import picocli.CommandLine;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Callable;

/**
 * Generates versioned migration change entries from the old and new versions
 * of an ORM model: column add/alter/drop plus deterministic propId-identity
 * renameColumn entries. Output entries must be reviewed by a human and are
 * executed later by the migration tool; this command never connects to a
 * database.
 */
@CommandLine.Command(
    name = "gen-migration",
    mixinStandardHelpOptions = true,
    description = "Generate migration change entries by diffing two ORM model versions"
)
public class CliGenMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = {"-o", "--old"}, description = "Old ORM model file (orm.xml)", required = true)
    File oldOrmFile;

    @CommandLine.Option(names = {"-n", "--new"}, description = "New ORM model file (orm.xml)", required = true)
    File newOrmFile;

    @CommandLine.Option(names = {"-f", "--out"}, description = "Output migration.xml file (default: print to console)")
    File outputFile;

    @CommandLine.Option(names = {"-v", "--version"}, description = "Migration version for the generated file", defaultValue = "1.0.0")
    String version;

    @Override
    public Integer call() throws Exception {
        if (oldOrmFile == null || !oldOrmFile.isFile()) {
            throw new IllegalArgumentException("old orm model file not found: " + oldOrmFile);
        }
        if (newOrmFile == null || !newOrmFile.isFile()) {
            throw new IllegalArgumentException("new orm model file not found: " + newOrmFile);
        }

        MigrationChangeGenerator generator = new MigrationChangeGenerator();
        OrmModel oldModel = generator.loadOrmModel(oldOrmFile);
        OrmModel newModel = generator.loadOrmModel(newOrmFile);
        MigrationGenerationResult result = generator.generate(oldModel, newModel);

        String xml = generator.toMigrationXml(result, version);

        for (String line : result.getReport()) {
            System.out.println("[gen-migration] " + line);
        }

        if (outputFile == null) {
            System.out.println(xml);
        } else {
            Files.write(outputFile.toPath(), xml.getBytes(StandardCharsets.UTF_8));
            System.out.println("[gen-migration] wrote " + result.getChanges().size()
                + " changes to " + outputFile);
        }
        return 0;
    }
}
